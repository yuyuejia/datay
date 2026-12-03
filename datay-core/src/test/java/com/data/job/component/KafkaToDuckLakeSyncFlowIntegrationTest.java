package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.ETLFlowTask;
import com.data.job.DatasourceInfo;
import com.data.job.ExecutionContext;
import com.data.metadata.util.DBUtils;
import com.data.status.LocalFileStatusStorageStrategy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Collections;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * 按实际同步链路验证：KafkaConsumer → DataTransform → StreamJdbcOutput（DuckLake）。
 *
 * <p>覆盖两个回归点：</p>
 * <ol>
 *   <li>目标字段 NOT NULL 写入失败时，任务必须失败，不能落数据，也不能保存检查点；</li>
 *   <li>检查点文件无法替换时，任务必须失败，不能被当作成功继续运行。</li>
 * </ol>
 */
@EnabledIfEnvironmentVariable(named = "KAFKA_IT_BROKERS", matches = ".+")
class KafkaToDuckLakeSyncFlowIntegrationTest {

    private final String brokers = System.getenv("KAFKA_IT_BROKERS");

    @Test
    @Timeout(180000)
    void notNullFailureStopsTaskAndDoesNotSaveCheckpoint(@TempDir Path statusDir) throws Exception {
        String suffix = UUID.randomUUID().toString();
        String topic = "datay-actual-notnull-" + suffix;
        String jobCode = "datay-actual-notnull-job-" + suffix;
        createTopic(topic);

        Path lakeBase = Files.createTempDirectory("ducklake-actual-notnull-");
        DatasourceInfo datasource = duckLakeDatasource(lakeBase);
        createLakeTable(lakeBase, "not_null_target", "id BIGINT, name VARCHAR NOT NULL");

        try {
            String job = jobJson(topic, "datay-actual-notnull-group-" + suffix, datasource, "not_null_target");

            Throwable error = runUntilFinished(
                job,
                jobCode,
                new LocalFileStatusStorageStrategy(statusDir.toString()),
                topic,
                "{\"id\":1,\"name\":null}"
            );

            assertNotNull(error, "NOT NULL 写入失败必须让任务失败");
            assertTrue(
                messageChainContains(error, "NOT NULL constraint failed"),
                "任务失败原因应包含 DuckDB NOT NULL 约束异常，实际：" + describe(error)
            );
            assertEquals(0, countRows(datasource, "not_null_target"), "写入失败时目标表不应新增数据");
            assertFalse(
                Files.exists(statusDir.resolve("status_" + jobCode + ".json")),
                "写入失败时不能保存 Kafka 检查点"
            );
        } finally {
            deleteTopic(topic);
        }
    }

    @Test
    @Timeout(180000)
    void checkpointReplaceFailureStopsTaskAndKeepsOldCheckpoint(@TempDir Path statusDir) throws Exception {
        String suffix = UUID.randomUUID().toString();
        String topic = "datay-actual-status-" + suffix;
        String jobCode = "datay-actual-status-job-" + suffix;
        createTopic(topic);

        Path lakeBase = Files.createTempDirectory("ducklake-actual-status-");
        DatasourceInfo datasource = duckLakeDatasource(lakeBase);
        createLakeTable(lakeBase, "status_target", "id BIGINT, name VARCHAR");

        Path statusPath = statusDir.resolve("status_" + jobCode + ".json");
        Files.writeString(statusPath, "{}");
        Set<PosixFilePermission> originalPermissions = Files.getPosixFilePermissions(statusDir);
        Files.setPosixFilePermissions(statusDir, PosixFilePermissions.fromString("r-xr-xr-x"));

        try {
            String job = jobJson(topic, "datay-actual-status-group-" + suffix, datasource, "status_target");

            Throwable error = runUntilFinished(
                job,
                jobCode,
                new LocalFileStatusStorageStrategy(statusDir.toString()),
                topic,
                "{\"id\":1,\"name\":\"alice\"}"
            );

            assertNotNull(error, "检查点保存失败必须让任务失败");
            assertTrue(
                messageChainContains(error, "检查点状态保存失败"),
                "任务失败原因应包含检查点保存失败，实际：" + describe(error)
            );
            assertEquals(1, countRows(datasource, "status_target"), "写入本身应成功，用于证明已到达检查点保存阶段");
            assertEquals("{}", Files.readString(statusPath), "检查点保存失败后旧状态文件不能被替换");
        } finally {
            Files.setPosixFilePermissions(statusDir, originalPermissions);
            deleteTopic(topic);
        }
    }

    private Throwable runUntilFinished(
        String job,
        String jobCode,
        LocalFileStatusStorageStrategy statusStorage,
        String topic,
        String payload
    ) throws Exception {
        ExecutionContext context = new ExecutionContext();
        context.setJobCode(jobCode);
        context.setJobInstanceCode(jobCode + "-" + UUID.randomUUID());

        ETLFlowTask task = new ETLFlowTask();
        task.setContext(context);
        task.setStatusStorageStrategy(statusStorage);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicReference<Throwable> error = new AtomicReference<>();
        Future<?> future = executor.submit(() -> {
            try {
                task.runJob(job);
            } catch (Throwable e) {
                error.set(e);
            }
        });
        try {
            publish(topic, payload);
            future.get(90, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            task.cancel();
            throw new AssertionError("实际同步链路未在超时时间内结束", e);
        } finally {
            if (!future.isDone()) {
                task.cancel();
                try {
                    future.get(10, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // 取消阶段异常不影响断言
                }
            }
            executor.shutdownNow();
        }
        return error.get();
    }

    private String jobJson(String topic, String groupId, DatasourceInfo datasource, String table) {
        String datasourceJson = "{\"type\":\"DUCKLAKE\",\"url\":\"" + jsonEscape(datasource.getUrl())
            + "\",\"username\":\"\",\"password\":\"\",\"dbschema\":\"main\",\"extraParams\":{\"s3.data_path\":\""
            + jsonEscape(datasource.getExtraParams().get("s3.data_path")) + "\"}}";
        return "{\n" +
            "  \"units\": [\n" +
            "    {\".id\":\"kafka\",\".name\":\"KafkaConsumer\",\"bootstrapServers\":\"" + brokers + "\","
            + "\"topic\":\"" + topic + "\",\"groupId\":\"" + groupId + "\","
            + "\"autoOffsetReset\":\"earliest\",\"enableAutoCommit\":false,"
            + "\"batchSize\":10,\"consumerTimeoutMs\":1000,\"connectionTimeoutMs\":5000},\n" +
            "    {\".id\":\"transform\",\".name\":\"DataTransform\",\"outputTable\":\"" + table + "\"},\n" +
            "    {\".id\":\"sink\",\".name\":\"StreamJdbcOutput\",\"schema\":\"main\",\"table\":\"" + table
            + "\",\"model\":\"append\",\"ignoreError\":false,\"sourceId\":" + datasourceJson + "}\n" +
            "  ],\n" +
            "  \"connections\": [\n" +
            "    {\"sourceId\":\"kafka\",\"targetId\":\"transform\",\"sourcePort\":0},\n" +
            "    {\"sourceId\":\"transform\",\"targetId\":\"sink\",\"sourcePort\":0}\n" +
            "  ],\n" +
            "  \"version\": \"1.0.0\"\n" +
            "}";
    }

    private DatasourceInfo duckLakeDatasource(Path base) {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("DUCKLAKE");
        datasource.setUrl("ducklake:" + base.resolve("meta.ducklake"));
        datasource.setDbschema("main");
        datasource.setExtraParams(Map.of("s3.data_path", base.resolve("data").toString()));
        return datasource;
    }

    private void createLakeTable(Path base, String table, String columns) {
        Path meta = base.resolve("meta.ducklake");
        Path data = base.resolve("data");
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:")) {
            try (Statement statement = conn.createStatement()) {
                try {
                    statement.execute("LOAD ducklake");
                } catch (Exception e) {
                    statement.execute("INSTALL ducklake");
                    statement.execute("LOAD ducklake");
                }
                statement.execute("ATTACH 'ducklake:" + escapeSql(meta.toString()) + "' AS ducklake (data_path '"
                    + escapeSql(data.toString()) + "')");
                statement.execute("CREATE TABLE ducklake.main." + table + " (" + columns + ")");
            }
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "DuckLake 扩展不可用，跳过测试: " + e.getMessage());
        }
    }

    private long countRows(DatasourceInfo datasource, String table) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(datasource);
            Statement statement = conn.createStatement();
            ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM ducklake.main." + table)
        ) {
            return resultSet.next() ? resultSet.getLong(1) : -1;
        }
    }

    private void createTopic(String topic) throws Exception {
        try (AdminClient admin = AdminClient.create(adminProperties())) {
            admin.createTopics(Collections.singletonList(new NewTopic(topic, 1, (short) 1)))
                .all()
                .get(15, TimeUnit.SECONDS);
        }
    }

    private void deleteTopic(String topic) {
        try (AdminClient admin = AdminClient.create(adminProperties())) {
            admin.deleteTopics(Collections.singletonList(topic)).all().get(15, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // 清理失败不影响验证结论
        }
    }

    private Properties adminProperties() {
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, brokers);
        properties.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 10000);
        return properties;
    }

    private void publish(String topic, String payload) throws Exception {
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers);
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.ACKS_CONFIG, "all");
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(properties)) {
            producer.send(new ProducerRecord<>(topic, payload)).get(15, TimeUnit.SECONDS);
            producer.flush();
        }
    }

    private boolean messageChainContains(Throwable throwable, String text) {
        while (throwable != null) {
            String message = throwable.getMessage();
            if (message != null && message.contains(text)) {
                return true;
            }
            throwable = throwable.getCause();
        }
        return false;
    }

    private String describe(Throwable throwable) {
        StringBuilder builder = new StringBuilder();
        while (throwable != null) {
            if (builder.length() > 0) {
                builder.append(" <- ");
            }
            builder.append(throwable.getClass().getSimpleName()).append(": ").append(throwable.getMessage());
            throwable = throwable.getCause();
        }
        return builder.toString();
    }

    private String escapeSql(String value) {
        return value.replace("'", "''");
    }

    private String jsonEscape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
