package com.data.datafusion.web.rest;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.io.file.FileReader;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.service.JobInstanceService;
import com.data.datafusion.service.TaskManagementService;
import com.data.datafusion.service.WorkerLogForwardService;
import com.data.job.TaskLogger;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import tech.jhipster.web.util.HeaderUtil;

@RestController
@RequestMapping("/api/worker")
public class WorkerResource {

    private static final Logger LOG = LoggerFactory.getLogger(WorkerResource.class);

    // 每次最大读取大小（10MB）
    private static final long MAX_READ_SIZE = 10 * 1024 * 1024;

    /** 读取失败日志时，单个文件只读取末尾 128KB。 */
    private static final long MAX_FAILURE_LOG_READ_BYTES = 128 * 1024L;

    /** 告警内容中错误日志的最大字符数。 */
    private static final int MAX_FAILURE_LOG_CHARS = 8000;

    /** 读取失败日志时最多检查的文件数，避免 DAG 子任务过多时读取过量文件。 */
    private static final int MAX_FAILURE_LOG_FILES = 100;

    /** 实时任务日志首次加载时最多返回的行数。 */
    private static final int MAX_TAIL_LOG_LINES = 5000;

    /** 实时任务日志首次加载时最多从文件末尾读取的字节数。 */
    private static final long MAX_TAIL_LOG_BYTES = 8 * 1024 * 1024L;

    // 存储每个任务的最后读取位置
    private static Map<String, Long> lastReadPositions = new HashMap<>();

    private final TaskManagementService taskManagementService;

    private final JobInstanceService jobInstanceService;

    private final WorkerLogForwardService workerLogForwardService;

    @Value("${jhipster.clientApp.name}")
    private String applicationName;

    public WorkerResource(
        TaskManagementService taskManagementService,
        JobInstanceService jobInstanceService,
        WorkerLogForwardService workerLogForwardService
    ) {
        this.taskManagementService = taskManagementService;
        this.jobInstanceService = jobInstanceService;
        this.workerLogForwardService = workerLogForwardService;
    }

    /**
     * {@code POST  /worker/{instanceCode}/stop} : Stop a running job instance.
     *
     * <p>终止是幂等操作：实例不存在、已结束或未在本节点运行时返回 {@code 409 (Conflict)} 和明确的提示信息，
     * 不再使用 {@code 404}，避免前端把「实例已结束」误显示为「页面不存在」。</p>
     *
     * @param instanceCode the instance code of the job instance to stop.
     * @param headers request headers, used to forward the request to the execution node in cluster mode.
     * @return {@code 200 (OK)} with a result body if the job was stopped, otherwise a conflict/error result.
     */
    @PostMapping("/{instanceCode}/stop")
    public ResponseEntity<Map<String, Object>> stopJobInstance(
        @PathVariable String instanceCode,
        @RequestHeader HttpHeaders headers
    ) {
        LOG.debug("REST request to stop JobInstance : {}", instanceCode);

        if (!StringUtils.hasText(instanceCode)) {
            return ResponseEntity.badRequest().body(stopResult(false, "任务实例编码不能为空"));
        }

        try {
            boolean forwardedRequest = isForwardedRequest(headers);
            JobInstance instance = forwardedRequest ? null : jobInstanceService.findOneJobInstanceByInstanceCode(instanceCode);

            if (!forwardedRequest && instance == null) {
                LOG.warn("Job instance not found: {}", instanceCode);
                return ResponseEntity.status(HttpStatus.CONFLICT).body(stopResult(false, "任务实例不存在或已被删除"));
            }

            // Master/worker 分离部署时，真正运行任务的是 worker 节点，必须把停止请求转发到执行节点。
            if (!forwardedRequest && workerLogForwardService.shouldForward(instance, false)) {
                WorkerLogForwardService.ForwardResult forwarded = workerLogForwardService.forwardPost(
                    instance.getExecNode(),
                    "/api/worker/" + instanceCode + "/stop",
                    getAuthorization(headers)
                );
                if (forwarded.body().isEmpty()) {
                    boolean success = forwarded.statusCode() >= 200 && forwarded.statusCode() < 300;
                    return ResponseEntity.status(forwarded.statusCode())
                        .body(stopResult(success, success ? "任务已终止" : "执行节点未返回终止结果"));
                }
                return ResponseEntity.status(forwarded.statusCode()).body(forwarded.body());
            }

            if (instance != null && !isStoppableStatus(instance.getStatus())) {
                LOG.warn("Job instance is not running: instanceCode={}, status={}", instanceCode, instance.getStatus());
                return ResponseEntity.status(HttpStatus.CONFLICT).body(stopResult(false, "任务实例已结束，无需终止"));
            }

            boolean stopped = taskManagementService.stopTask(instanceCode);

            if (stopped) {
                LOG.info("Job instance stopped successfully: {}", instanceCode);
                return ResponseEntity.ok()
                    .headers(HeaderUtil.createAlert(applicationName, "任务已终止", instanceCode))
                    .body(stopResult(true, "任务已终止"));
            }

            LOG.warn("Job instance not stopped: {}", instanceCode);
            return ResponseEntity.status(HttpStatus.CONFLICT).body(stopResult(false, "任务已结束或无法终止"));
        } catch (Exception e) {
            LOG.error("Error stopping job instance: {}", instanceCode, e);
            return ResponseEntity.internalServerError().body(stopResult(false, "终止任务失败: " + e.getMessage()));
        }
    }

    private Map<String, Object> stopResult(boolean success, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", success);
        result.put("message", message);
        return result;
    }

    /** 可终止的实例状态：运行中、启动中，以及尚未真正开始执行的排队/等待状态。 */
    private boolean isStoppableStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return false;
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "RUNNING", "STARTING", "APPENDING", "WAITING" -> true;
            default -> false;
        };
    }

    /**
     * {@code GET  /worker/{instanceCode}/running} : 查询实例是否仍在本节点执行。
     *
     * <p>集群模式下 master 启动对账时按任务实例的 {@code execNode} 调用该接口，
     * 判断实时任务是否真的还在运行，避免仅凭数据库状态做出错误恢复。</p>
     *
     * @param instanceCode the instance code of the job instance to check.
     * @return {@code 200 (OK)} with the running flag.
     */
    @GetMapping("/{instanceCode}/running")
    public ResponseEntity<Map<String, Object>> isJobInstanceRunning(@PathVariable String instanceCode) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (!StringUtils.hasText(instanceCode)) {
            result.put("success", false);
            result.put("running", false);
            result.put("message", "任务实例编码不能为空");
            return ResponseEntity.badRequest().body(result);
        }
        boolean running = taskManagementService.isTaskRunning(instanceCode);
        result.put("success", true);
        result.put("instanceCode", instanceCode);
        result.put("running", running);
        return ResponseEntity.ok(result);
    }

    //根据任务实例信息，获取对应的任务执行日志，支持增量获取日志文件内容
    @RequestMapping("/log")
    public ResponseEntity<Map<String, Object>> getTaskLog(
        @RequestParam String jobCode,
        @RequestParam String jobInstanceCode,
        @RequestParam(required = false, defaultValue = "0") long offset,
        @RequestParam(required = false, defaultValue = "10485760") long maxSize,
        @RequestParam(required = false, defaultValue = "0") int tailLines,
        @RequestParam(required = false) String parentInstanceCode,
        @RequestHeader HttpHeaders headers
    ) {
        Map<String, Object> result = new HashMap<>();

        try {
            // 限制最大读取大小，避免内存溢出
            long actualMaxSize = Math.min(maxSize, MAX_READ_SIZE);
            if (actualMaxSize <= 0) {
                actualMaxSize = MAX_READ_SIZE;
            }

            // DAG任务实例日志由该次编排运行产生的多个子任务日志文件组成，
            // 这些子任务日志均以编排实例代码作为文件名，分目录存放在./log/下，
            // 因此按文件名收集并聚合，即可得到整个DAG运行的完整日志。
            // 子任务实例(如DAG中的SQL/Shell节点)的日志写在以父实例代码命名的文件中，
            // 需要根据父实例代码定位其日志文件。
            JobInstance jobInstance = isForwardedRequest(headers)
                ? null
                : jobInstanceService.findOneJobInstanceByInstanceCode(jobInstanceCode);
            String resolvedParentInstanceCode = resolveParentInstanceCode(jobInstance, parentInstanceCode);

            if (workerLogForwardService.shouldForward(jobInstance, isForwardedRequest(headers))) {
                Map<String, String> params = new LinkedHashMap<>();
                params.put("jobCode", jobCode);
                params.put("jobInstanceCode", jobInstanceCode);
                if (StringUtils.hasText(resolvedParentInstanceCode)) {
                    params.put("parentInstanceCode", resolvedParentInstanceCode);
                }
                params.put("offset", String.valueOf(offset));
                params.put("maxSize", String.valueOf(actualMaxSize));
                params.put("tailLines", String.valueOf(tailLines));
                return ResponseEntity.ok(
                    workerLogForwardService.forwardGet(
                        jobInstance.getExecNode(),
                        "/api/worker/log",
                        params,
                        getAuthorization(headers)
                    )
                );
            }

            List<File> logFiles = resolveLogFiles(jobCode, jobInstanceCode, resolvedParentInstanceCode);

            if (logFiles.isEmpty()) {
                result.put("success", false);
                result.put("message", "日志文件不存在");
                result.put("content", "");
                result.put("newOffset", 0);
                result.put("readSize", 0);
                return ResponseEntity.ok(result);
            }

            if (logFiles.size() == 1) {
                // 普通任务：只有一个日志文件，按原有逻辑增量读取
                File logFile = logFiles.get(0);

                // 获取文件大小
                long fileSize = logFile.length();

                // 首次加载实时任务日志时只返回文件末尾的若干行，避免长日志一次性读入
                if (tailLines > 0 && offset <= 0) {
                    int effectiveTailLines = Math.min(tailLines, MAX_TAIL_LOG_LINES);
                    String tailContent = readTailLines(
                        logFile,
                        effectiveTailLines,
                        Math.min(fileSize, Math.min(actualMaxSize, MAX_TAIL_LOG_BYTES))
                    );
                    result.put("success", true);
                    result.put("message", "获取日志成功");
                    result.put("content", tailContent);
                    result.put("newOffset", fileSize);
                    result.put("fileSize", fileSize);
                    result.put("readSize", fileSize);
                    result.put("maxSize", actualMaxSize);
                    result.put("hasMore", false);
                    result.put("tailLines", effectiveTailLines);
                    return ResponseEntity.ok(result);
                }

                // 如果offset为0，表示从头开始读取
                // 如果offset大于文件大小，说明文件被截断或重新创建，从头开始读取
                if (offset > fileSize) {
                    offset = 0;
                }

                // 计算实际读取大小
                long availableSize = fileSize - offset;
                long readSize = Math.min(availableSize, actualMaxSize);

                // 读取增量内容
                String incrementalContent = readIncrementalContent(logFile, offset, readSize);

                long newOffset = offset + readSize;

                result.put("success", true);
                result.put("message", "获取日志成功");
                result.put("content", incrementalContent);
                result.put("newOffset", newOffset);
                result.put("fileSize", fileSize);
                result.put("readSize", readSize);
                result.put("maxSize", actualMaxSize);
                result.put("hasMore", newOffset < fileSize);
            } else {
                // DAG任务：聚合所有子任务日志文件内容
                List<File> contentFiles = new ArrayList<>();
                for (File logFile : logFiles) {
                    if (logFile.length() > 0) {
                        contentFiles.add(logFile);
                    }
                }

                long[] meta = new long[3];
                String aggregatedContent = readAggregatedLog(contentFiles, offset, actualMaxSize, meta);
                long newOffset = meta[1] + meta[2];

                result.put("success", true);
                result.put("message", "获取日志成功");
                result.put("content", aggregatedContent);
                result.put("newOffset", newOffset);
                result.put("fileSize", meta[0]);
                result.put("readSize", meta[2]);
                result.put("maxSize", actualMaxSize);
                result.put("hasMore", newOffset < meta[0]);
            }
        } catch (Exception e) {
            result.put("success", false);
            result.put("message", "获取日志失败: " + e.getMessage());
            result.put("content", "");
            result.put("newOffset", offset);
            result.put("readSize", 0);
            result.put("hasMore", false);
        }

        return ResponseEntity.ok(result);
    }

    /**
     * 读取任务失败日志，供任务执行节点在失败状态事件中携带到告警中心使用。
     *
     * <p>日志文件只在执行节点本地读取；集群模式下由状态事件把日志带到 master，
     * 避免 master 直接读取 worker 节点上的日志文件。</p>
     */
    public String readFailureLog(JobInstance jobInstance) {
        if (jobInstance == null) {
            return "";
        }
        try {
            List<File> logFiles = resolveLogFiles(
                jobInstance.getJobCode(),
                jobInstance.getInstanceCode(),
                jobInstance.getParentInstanceCode()
            );
            if (logFiles.isEmpty()) {
                return "";
            }
            if (logFiles.size() > MAX_FAILURE_LOG_FILES) {
                logFiles = new ArrayList<>(logFiles.subList(logFiles.size() - MAX_FAILURE_LOG_FILES, logFiles.size()));
            }

            StringBuilder errorLines = new StringBuilder();
            for (File logFile : logFiles) {
                String tail = readLastContent(logFile, MAX_FAILURE_LOG_READ_BYTES);
                appendWithLimit(errorLines, extractErrorLines(tail));
            }

            String content = errorLines.toString().trim();
            if (content.isEmpty()) {
                // 没有匹配到 ERROR/异常关键字时，退化为展示最后一个日志文件的末尾内容。
                content = readLastContent(logFiles.get(logFiles.size() - 1), MAX_FAILURE_LOG_READ_BYTES).trim();
            }
            return truncateFailureLog(content);
        } catch (Exception e) {
            LOG.warn("读取任务失败日志失败: jobCode={}, instanceCode={}", jobInstance.getJobCode(), jobInstance.getInstanceCode(), e);
            return "";
        }
    }

    /**
     * 定位任务实例对应的日志文件。子任务日志以父实例代码命名；DAG 编排则按编排实例代码聚合。
     */
    private List<File> resolveLogFiles(String jobCode, String jobInstanceCode, String parentInstanceCode) {
        if (parentInstanceCode != null && !parentInstanceCode.isBlank()) {
            File subJobLogFile = new File(getLogFileName(jobCode, parentInstanceCode));
            return subJobLogFile.exists() ? List.of(subJobLogFile) : List.of();
        }
        List<File> logFiles = collectLogFiles(jobInstanceCode);
        logFiles.sort(Comparator.comparingLong(File::lastModified).thenComparing(File::getAbsolutePath));
        return logFiles;
    }

    /**
     * 提取错误相关行，优先保留异常、失败原因和堆栈信息。
     */
    private String extractErrorLines(String content) {
        List<String> matched = new ArrayList<>();
        for (String line : content.split("\\R")) {
            if (!isErrorLine(line)) {
                continue;
            }
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && (matched.isEmpty() || !trimmed.equals(matched.get(matched.size() - 1)))) {
                matched.add(trimmed);
            }
        }
        return String.join("\n", matched);
    }

    private boolean isErrorLine(String line) {
        if (line == null || line.isBlank()) {
            return false;
        }
        String upper = line.toUpperCase(Locale.ROOT);
        return (
            upper.contains("ERROR") ||
            upper.contains("EXCEPTION") ||
            upper.contains("CAUSED BY") ||
            upper.contains("FATAL") ||
            line.contains("失败") ||
            line.contains("异常") ||
            line.contains("错误")
        );
    }

    private void appendWithLimit(StringBuilder target, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (target.length() > 0) {
            target.append('\n');
        }
        target.append(text);
        int maxBufferedChars = MAX_FAILURE_LOG_CHARS * 2;
        if (target.length() > maxBufferedChars) {
            target.delete(0, target.length() - maxBufferedChars);
        }
    }

    private String truncateFailureLog(String content) {
        if (content.length() <= MAX_FAILURE_LOG_CHARS) {
            return content;
        }
        String tail = content.substring(content.length() - MAX_FAILURE_LOG_CHARS);
        int firstNewline = tail.indexOf('\n');
        if (firstNewline >= 0 && firstNewline + 1 < tail.length()) {
            tail = tail.substring(firstNewline + 1);
        }
        return "（日志过长，仅展示末尾内容）\n" + tail;
    }

    /**
     * 递归收集./log/目录下所有指定文件名（即实例代码+.log）的日志文件
     */
    private List<File> collectLogFiles(String jobInstanceCode) {
        String logFileName = jobInstanceCode + TaskLogger.LOG_FILE_SUFFIX;
        List<File> result = new ArrayList<>();
        File logDir = new File(System.getProperty("user.dir") + "/log");
        collectLogFiles(logDir, logFileName, result);
        return result;
    }

    private void collectLogFiles(File dir, String logFileName, List<File> result) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                collectLogFiles(child, logFileName, result);
            } else if (child.getName().equals(logFileName)) {
                result.add(child);
            }
        }
    }

    /**
     * 生成聚合日志中每个子任务日志文件的分隔头
     */
    private byte[] buildLogHeader(File logFile) {
        String jobCode = logFile.getParentFile() == null ? "" : logFile.getParentFile().getName();
        String header = "\n---------- jobCode: " + jobCode + " ----------\n";
        return header.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 增量读取聚合日志：将各子任务日志文件(含分隔头)视为一段连续的字节流，从offset处开始读取。
     * meta[0]返回聚合内容总字节数，meta[1]返回实际使用的起始偏移(offset大于总大小时重置为0)，
     * meta[2]返回本次实际读取的字节数。
     */
    private String readAggregatedLog(List<File> contentFiles, long offset, long maxRead, long[] meta) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        List<byte[]> headers = new ArrayList<>();
        List<Long> lengths = new ArrayList<>();
        long totalSize = 0;
        for (File file : contentFiles) {
            byte[] header = buildLogHeader(file);
            long length = file.length();
            headers.add(header);
            lengths.add(length);
            totalSize += header.length + length;
        }

        long effectiveOffset = offset;
        if (effectiveOffset > totalSize) {
            effectiveOffset = 0;
        }

        long remaining = maxRead;
        long toSkip = effectiveOffset;
        for (int i = 0; i < contentFiles.size(); i++) {
            if (remaining <= 0) {
                break;
            }
            byte[] header = headers.get(i);
            long segmentLength = header.length + lengths.get(i);
            if (toSkip >= segmentLength) {
                toSkip -= segmentLength;
                continue;
            }
            long start = toSkip;
            toSkip = 0;
            long readLength = Math.min(segmentLength - start, remaining);
            writeSegmentBytes(contentFiles.get(i), header, lengths.get(i), start, readLength, buffer);
            remaining -= readLength;
        }

        meta[0] = totalSize;
        meta[1] = effectiveOffset;
        meta[2] = maxRead - remaining;
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * 从一个文件段（分隔头+文件内容）的start位置开始，写入readLength字节到输出流
     */
    private void writeSegmentBytes(File file, byte[] header, long fileLength, long start, long readLength, OutputStream out)
        throws IOException {
        long written = 0;
        if (start < header.length) {
            int len = (int) Math.min(readLength, header.length - start);
            out.write(header, (int) start, len);
            written += len;
            start += len;
        }
        if (written < readLength) {
            long contentStart = start - header.length;
            long need = Math.min(readLength - written, fileLength - contentStart);
            if (need > 0) {
                try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                    raf.seek(contentStart);
                    byte[] buffer = new byte[(int) Math.min(need, 8192)];
                    int bytesRead;
                    while (need > 0 && (bytesRead = raf.read(buffer, 0, (int) Math.min(need, buffer.length))) > 0) {
                        out.write(buffer, 0, bytesRead);
                        need -= bytesRead;
                        written += bytesRead;
                    }
                }
            }
        }
    }

    /**
     * 读取增量日志内容，使用RandomAccessFile提高性能
     */
    private String readIncrementalContent(File logFile, long offset, long readSize) throws IOException {
        if (readSize <= 0) {
            return "";
        }

        try (RandomAccessFile raf = new RandomAccessFile(logFile, "r")) {
            raf.seek(offset);

            byte[] buffer = new byte[(int) readSize];
            int bytesRead = raf.read(buffer);

            if (bytesRead > 0) {
                return new String(buffer, 0, bytesRead, StandardCharsets.UTF_8);
            }

            return "";
        }
    }

    /**
     * 获取完整的日志内容（用于一次性获取所有日志，但有大小限制）
     */
    @RequestMapping("/log/full")
    public Map<String, Object> getFullTaskLog(
        @RequestParam String jobCode,
        @RequestParam String jobInstanceCode,
        @RequestParam(required = false, defaultValue = "10485760") long maxSize,
        @RequestParam(required = false) String parentInstanceCode,
        @RequestHeader HttpHeaders headers
    ) {
        Map<String, Object> result = new HashMap<>();

        try {
            JobInstance jobInstance = isForwardedRequest(headers)
                ? null
                : jobInstanceService.findOneJobInstanceByInstanceCode(jobInstanceCode);
            String resolvedParentInstanceCode = resolveParentInstanceCode(jobInstance, parentInstanceCode);
            if (workerLogForwardService.shouldForward(jobInstance, isForwardedRequest(headers))) {
                Map<String, String> params = new LinkedHashMap<>();
                params.put("jobCode", jobCode);
                params.put("jobInstanceCode", jobInstanceCode);
                if (StringUtils.hasText(resolvedParentInstanceCode)) {
                    params.put("parentInstanceCode", resolvedParentInstanceCode);
                }
                params.put("maxSize", String.valueOf(maxSize));
                return workerLogForwardService.forwardGet(
                    jobInstance.getExecNode(),
                    "/api/worker/log/full",
                    params,
                    getAuthorization(headers)
                );
            }

            String logFileName = getLogFileName(
                jobCode,
                StringUtils.hasText(resolvedParentInstanceCode) ? resolvedParentInstanceCode : jobInstanceCode
            );
            File logFile = new File(logFileName);

            if (!logFile.exists()) {
                result.put("success", false);
                result.put("message", "日志文件不存在");
                result.put("content", "");
                result.put("fileSize", 0);
                return result;
            }

            long fileSize = logFile.length();
            long actualMaxSize = Math.min(maxSize, MAX_READ_SIZE);

            String content;
            if (fileSize <= actualMaxSize) {
                // 文件大小在限制范围内，读取全部内容
                FileReader fileReader = new FileReader(logFile, StandardCharsets.UTF_8);
                content = fileReader.readString();
            } else {
                // 文件过大，只读取最后的部分内容
                content = readLastContent(logFile, actualMaxSize);
                result.put("warning", "文件过大，只显示最后 " + actualMaxSize + " 字节内容");
            }

            result.put("success", true);
            result.put("message", "获取日志成功");
            result.put("content", content);
            result.put("fileSize", fileSize);
            result.put("readSize", Math.min(fileSize, actualMaxSize));
            result.put("truncated", fileSize > actualMaxSize);
        } catch (Exception e) {
            result.put("success", false);
            result.put("message", "获取完整日志失败: " + e.getMessage());
            result.put("content", "");
            result.put("fileSize", 0);
            result.put("readSize", 0);
        }

        return result;
    }

    /**
     * 读取文件最后的部分内容
     */
    private String readLastContent(File logFile, long maxSize) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(logFile, "r")) {
            long fileSize = raf.length();
            long startPos = Math.max(0, fileSize - maxSize);

            raf.seek(startPos);
            long readSize = fileSize - startPos;

            byte[] buffer = new byte[(int) readSize];
            int bytesRead = raf.read(buffer);

            if (bytesRead > 0) {
                String content = new String(buffer, 0, bytesRead, StandardCharsets.UTF_8);
                if (startPos > 0) {
                    // 从文件中间开始读取时，首行可能不完整，直接丢弃。
                    int firstNewline = content.indexOf('\n');
                    if (firstNewline >= 0 && firstNewline + 1 < content.length()) {
                        content = content.substring(firstNewline + 1);
                    }
                }
                return content;
            }

            return "";
        }
    }

    /**
     * 读取日志文件末尾的指定行数，最多读取 {@code maxBytes} 字节。
     *
     * <p>从文件末尾向前读取，避免长日志一次性载入内存；返回内容最多包含 {@code maxLines} 行。</p>
     */
    private String readTailLines(File logFile, int maxLines, long maxBytes) throws IOException {
        if (maxLines <= 0 || maxBytes <= 0 || logFile.length() <= 0) {
            return "";
        }
        String tailContent = readLastContent(logFile, maxBytes);
        if (tailContent.isEmpty()) {
            return "";
        }
        String[] lines = tailContent.split("\\R");
        int start = Math.max(0, lines.length - maxLines);
        StringBuilder content = new StringBuilder();
        for (int i = start; i < lines.length; i++) {
            if (content.length() > 0) {
                content.append('\n');
            }
            content.append(lines[i]);
        }
        return content.toString();
    }

    /**
     * 获取日志文件信息（文件大小、是否存在等）
     */
    @RequestMapping("/log/info")
    public Map<String, Object> getLogInfo(
        @RequestParam String jobCode,
        @RequestParam String jobInstanceCode,
        @RequestParam(required = false) String parentInstanceCode,
        @RequestHeader HttpHeaders headers
    ) {
        Map<String, Object> result = new HashMap<>();

        try {
            JobInstance jobInstance = isForwardedRequest(headers)
                ? null
                : jobInstanceService.findOneJobInstanceByInstanceCode(jobInstanceCode);
            String resolvedParentInstanceCode = resolveParentInstanceCode(jobInstance, parentInstanceCode);
            if (workerLogForwardService.shouldForward(jobInstance, isForwardedRequest(headers))) {
                Map<String, String> params = new LinkedHashMap<>();
                params.put("jobCode", jobCode);
                params.put("jobInstanceCode", jobInstanceCode);
                if (StringUtils.hasText(resolvedParentInstanceCode)) {
                    params.put("parentInstanceCode", resolvedParentInstanceCode);
                }
                return workerLogForwardService.forwardGet(
                    jobInstance.getExecNode(),
                    "/api/worker/log/info",
                    params,
                    getAuthorization(headers)
                );
            }

            String logFileName = getLogFileName(
                jobCode,
                StringUtils.hasText(resolvedParentInstanceCode) ? resolvedParentInstanceCode : jobInstanceCode
            );
            File logFile = new File(logFileName);

            result.put("success", true);
            result.put("exists", logFile.exists());
            result.put("fileSize", logFile.exists() ? logFile.length() : 0);
            result.put("filePath", logFileName);
            result.put("lastModified", logFile.exists() ? logFile.lastModified() : 0);
            result.put("maxReadSize", MAX_READ_SIZE);
        } catch (Exception e) {
            result.put("success", false);
            result.put("message", "获取日志信息失败: " + e.getMessage());
        }

        return result;
    }

    /**
     * 重置读取位置（用于重新开始读取）
     */
    @RequestMapping("/log/reset")
    public Map<String, Object> resetLogPosition(
        @RequestParam String jobCode,
        @RequestParam String jobInstanceCode,
        @RequestHeader HttpHeaders headers
    ) {
        Map<String, Object> result = new HashMap<>();

        try {
            JobInstance jobInstance = isForwardedRequest(headers)
                ? null
                : jobInstanceService.findOneJobInstanceByInstanceCode(jobInstanceCode);
            if (workerLogForwardService.shouldForward(jobInstance, isForwardedRequest(headers))) {
                Map<String, String> params = new LinkedHashMap<>();
                params.put("jobCode", jobCode);
                params.put("jobInstanceCode", jobInstanceCode);
                return workerLogForwardService.forwardGet(
                    jobInstance.getExecNode(),
                    "/api/worker/log/reset",
                    params,
                    getAuthorization(headers)
                );
            }

            String key = jobCode + "_" + jobInstanceCode;
            lastReadPositions.remove(key);

            result.put("success", true);
            result.put("message", "重置读取位置成功");
            result.put("newOffset", 0);
        } catch (Exception e) {
            result.put("success", false);
            result.put("message", "重置读取位置失败: " + e.getMessage());
        }

        return result;
    }

    private String resolveParentInstanceCode(JobInstance jobInstance, String parentInstanceCode) {
        if (StringUtils.hasText(parentInstanceCode)) {
            if (isSafeLogPathSegment(parentInstanceCode)) {
                return parentInstanceCode;
            }
            LOG.warn("忽略非法的父实例代码: {}", parentInstanceCode);
        }
        String instanceParent = jobInstance == null ? null : jobInstance.getParentInstanceCode();
        return isSafeLogPathSegment(instanceParent) ? instanceParent : null;
    }

    private boolean isSafeLogPathSegment(String value) {
        return (
            StringUtils.hasText(value) &&
            value.equals(value.trim()) &&
            !value.contains("/") &&
            !value.contains("\\") &&
            !value.contains("..")
        );
    }

    private boolean isForwardedRequest(HttpHeaders headers) {
        return headers != null && headers.containsKey(WorkerLogForwardService.FORWARDED_HEADER);
    }

    private String getAuthorization(HttpHeaders headers) {
        return headers == null ? null : headers.getFirst(HttpHeaders.AUTHORIZATION);
    }

    private String getLogFileName(String jobCode, String jobInstanceCode) {
        if (!isSafeLogPathSegment(jobCode) || !isSafeLogPathSegment(jobInstanceCode)) {
            throw new IllegalArgumentException("非法的日志路径参数");
        }
        // 获取当前工作目录的绝对路径
        String currentDir = System.getProperty("user.dir");
        // 构建绝对路径的日志文件路径
        return currentDir + "/log/" + jobCode + "/" + jobInstanceCode + TaskLogger.LOG_FILE_SUFFIX;
    }
}
