package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.DatasourceInfo;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import com.data.metadata.util.DBUtils;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 验证 DDL 执行失败时日志会带出实际执行的 SQL，以及默认失败退出、开启 ignoreError 后忽略失败的行为。
 */
class StreamJdbcOutputDdlFailureTest {

    @Test
    void logsFailedDdlSqlWhenExecutionFails() throws Exception {
        String jobCode = "ddl-failure-test-" + UUID.randomUUID();
        String instanceCode = "instance";
        Path dbFile = Files.createTempFile("stream-jdbc-output-ddl-", ".db");
        String url = "jdbc:sqlite:" + dbFile;
        Path logFile = Path.of(System.getProperty("user.dir"), "log", jobCode, instanceCode + TaskLogger.LOG_FILE_SUFFIX);
        TaskLogger taskLogger = new TaskLogger(jobCode, instanceCode);

        String failedSql = "ALTER TABLE missing_table ADD COLUMN extra INTEGER";
        try (Connection conn = DriverManager.getConnection(url)) {
            DatasourceInfo datasource = new DatasourceInfo();
            datasource.setType("sqlite");
            datasource.setUrl(url);
            datasource.setDriver("org.sqlite.JDBC");
            datasource.setDbschema("main");

            StreamJdbcOutput output = new StreamJdbcOutput();
            output.setId("sink");
            output.setName("StreamJdbcOutput");
            output.setTaskLogger(taskLogger);
            output.setDatasource(datasource);
            output.setSchema("main");

            FlowFile flowFile = new FlowFile();
            flowFile.setAttribute(FlowFile.ATTRIBUTE_QUERY, failedSql);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, "main");

            Method method = StreamJdbcOutput.class.getDeclaredMethod("executeDDLSQL", Connection.class, FlowFile.class);
            method.setAccessible(true);

            InvocationTargetException exception = assertThrows(
                InvocationTargetException.class,
                () -> method.invoke(output, conn, flowFile),
                "DDL 执行失败应抛出异常"
            );
            assertInstanceOf(SQLException.class, exception.getCause());
            taskLogger.flush();

            String content = Files.readString(logFile);
            assertTrue(content.contains("执行DDL失败"), "日志应包含 DDL 失败标记：" + content);
            assertTrue(content.contains(failedSql), "日志应包含执行失败的 DDL SQL：" + content);
            assertTrue(content.contains("原因:"), "日志应包含失败原因：" + content);
        } finally {
            try {
                taskLogger.closeLogFile();
            } catch (Exception ignored) {
            }
            Files.deleteIfExists(logFile);
            try {
                Files.deleteIfExists(logFile.getParent());
            } catch (Exception ignored) {
            }
            Files.deleteIfExists(dbFile);
        }
    }

    @Test
    void failsByDefaultAndIgnoresWhenIgnoreErrorEnabled() throws Exception {
        String jobCode = "ddl-ignore-test-" + UUID.randomUUID();
        String instanceCode = "instance";
        Path dbFile = Files.createTempFile("stream-jdbc-output-ddl-ignore-", ".db");
        String url = "jdbc:sqlite:" + dbFile;
        Path logFile = Path.of(System.getProperty("user.dir"), "log", jobCode, instanceCode + TaskLogger.LOG_FILE_SUFFIX);
        TaskLogger taskLogger = new TaskLogger(jobCode, instanceCode);
        String failedSql = "ALTER TABLE missing_table ADD COLUMN extra INTEGER";

        try {
            DatasourceInfo datasource = new DatasourceInfo();
            datasource.setType("sqlite");
            datasource.setUrl(url);
            datasource.setDriver("org.sqlite.JDBC");
            datasource.setDbschema("main");

            StreamJdbcOutput output = new StreamJdbcOutput();
            output.setId("sink");
            output.setName("StreamJdbcOutput");
            output.setTaskLogger(taskLogger);
            output.setDatasource(datasource);
            output.setSchema("main");
            output.setModel("auto");

            FlowFile flowFile = new FlowFile();
            flowFile.setTextData(failedSql);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE, "QUERY");
            flowFile.setAttribute(FlowFile.ATTRIBUTE_QUERY, failedSql);
            flowFile.setAttribute(FlowFile.ATTRIBUTE_DATABASE, "main");

            // 默认 ignoreError=false，DDL 失败应抛出异常
            RuntimeException exception = assertThrows(RuntimeException.class, () -> output.execute(flowFile));
            assertInstanceOf(SQLException.class, exception.getCause(), "默认应保留底层 SQL 异常");

            // 开启 ignoreError 后，任何操作失败都忽略，任务继续运行
            output.setIgnoreError(true);
            output.execute(flowFile);
            taskLogger.flush();

            String content = Files.readString(logFile);
            assertTrue(content.contains("已忽略并继续运行"), "开启 ignoreError 后日志应明确标记: " + content);
            assertTrue(content.contains("执行DDL失败"), "日志应包含 DDL 失败标记: " + content);
        } finally {
            try {
                taskLogger.closeLogFile();
            } catch (Exception ignored) {
            }
            DBUtils.closePool(url, null);
            Files.deleteIfExists(logFile);
            try {
                Files.deleteIfExists(logFile.getParent());
            } catch (Exception ignored) {
            }
            Files.deleteIfExists(dbFile);
        }
    }
}
