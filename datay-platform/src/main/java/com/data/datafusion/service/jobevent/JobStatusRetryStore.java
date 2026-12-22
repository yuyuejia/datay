package com.data.datafusion.service.jobevent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 仅存储尚未回写的状态快照，独立于平台元数据库。 */
public interface JobStatusRetryStore {

    Map<String, List<PendingEvent>> load();

    void save(String instanceCode, List<PendingEvent> events);

    void quarantine(InvalidEvent event);

    record PendingEvent(JobStatusSnapshot snapshot, int retryCount, long retryAt, String lastError) {
        public PendingEvent {
            if (snapshot == null || retryCount < 0 || retryAt < 0) {
                throw new IllegalArgumentException("无效待恢复状态事件");
            }
        }
    }

    record InvalidEvent(
        String eventId, String instanceCode, String status, JobStatusSnapshot snapshot, String reason, long isolatedAt
    ) {}

    record Batch(String instanceCode, List<PendingEvent> events) {
        public Batch {
            if (instanceCode == null || instanceCode.isBlank() || events == null) {
                throw new IllegalArgumentException("无效状态恢复记录");
            }
            events = List.copyOf(events);
            if (events.stream().anyMatch(event -> !instanceCode.equals(event.snapshot().instanceCode()))) {
                throw new IllegalArgumentException("状态恢复记录的实例编码不匹配");
            }
        }
    }

    static JobStatusRetryStore local(Path directory) {
        return new FileStore(directory);
    }

    static JobStatusRetryStore redis(RedissonClient client) {
        return new RedisStore(
            client.getMap("datay:job-status-retry:pending", StringCodec.INSTANCE),
            client.getMap("datay:job-status-retry:invalid", StringCodec.INSTANCE)
        );
    }

    final class FileStore implements JobStatusRetryStore {

        private static final Logger LOG = LoggerFactory.getLogger(FileStore.class);
        private final Path directory;
        private final ObjectMapper mapper = new ObjectMapper();

        FileStore(Path directory) {
            this.directory = directory;
        }

        @Override
        public Map<String, List<PendingEvent>> load() {
            Map<String, List<PendingEvent>> result = new LinkedHashMap<>();
            try {
                Files.createDirectories(directory);
                try (var files = Files.list(directory)) {
                    for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".pending.json")).toList()) {
                        try {
                            Batch batch = mapper.readValue(file.toFile(), Batch.class);
                            if (batch == null) {
                                throw new IllegalArgumentException("无效状态恢复记录");
                            }
                            if (!batch.events().isEmpty()) {
                                result.put(batch.instanceCode(), List.copyOf(batch.events()));
                            }
                        } catch (JsonProcessingException | IllegalArgumentException e) {
                            // 损坏记录也保留，避免阻塞其他实例的恢复。
                            Files.move(file, file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".invalid"), StandardCopyOption.ATOMIC_MOVE);
                            LOG.error("隔离无法解析的状态恢复文件 {}", file.getFileName(), e);
                        }
                    }
                }
                return result;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void save(String instanceCode, List<PendingEvent> events) {
            Path file = directory.resolve(fileKey(instanceCode) + ".pending.json");
            try {
                if (events.isEmpty()) {
                    Files.deleteIfExists(file);
                } else {
                    write(file, mapper.writeValueAsString(new Batch(instanceCode, events)));
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void quarantine(InvalidEvent event) {
            try {
                write(directory.resolve(fileKey(event.eventId()) + ".invalid.json"), mapper.writeValueAsString(event));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private void write(Path file, String json) throws IOException {
            Files.createDirectories(directory);
            Path temporary = Files.createTempFile(directory, "status-", ".tmp");
            try {
                Files.writeString(temporary, json, StandardCharsets.UTF_8);
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }

        private String fileKey(String key) {
            return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
        }
    }

    final class RedisStore implements JobStatusRetryStore {

        private static final Logger LOG = LoggerFactory.getLogger(RedisStore.class);
        private final RMap<String, String> pending;
        private final RMap<String, String> invalid;
        private final ObjectMapper mapper = new ObjectMapper();

        RedisStore(RMap<String, String> pending, RMap<String, String> invalid) {
            this.pending = pending;
            this.invalid = invalid;
        }

        @Override
        public Map<String, List<PendingEvent>> load() {
            Map<String, List<PendingEvent>> result = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : pending.readAllMap().entrySet()) {
                try {
                    Batch batch = mapper.readValue(entry.getValue(), Batch.class);
                    if (batch == null || !entry.getKey().equals(batch.instanceCode())) {
                        throw new IllegalArgumentException("无效状态恢复记录");
                    }
                    if (!batch.events().isEmpty()) {
                        result.put(entry.getKey(), List.copyOf(batch.events()));
                    }
                } catch (JsonProcessingException | IllegalArgumentException e) {
                    invalid.put("corrupt:" + entry.getKey(), entry.getValue());
                    pending.remove(entry.getKey());
                    LOG.error("隔离无法解析的 Redis 状态恢复记录: instanceCode={}", entry.getKey(), e);
                }
            }
            return result;
        }

        @Override
        public void save(String instanceCode, List<PendingEvent> events) {
            if (events.isEmpty()) {
                pending.remove(instanceCode);
            } else {
                pending.put(instanceCode, encode(new Batch(instanceCode, events)));
            }
        }

        @Override
        public void quarantine(InvalidEvent event) {
            invalid.put(event.eventId(), encode(event));
        }

        private String encode(Object value) {
            try {
                return mapper.writeValueAsString(value);
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("无法序列化状态恢复记录", e);
            }
        }
    }
}
