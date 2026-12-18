package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.data.job.DatasourceInfo;
import com.data.job.TaskLogger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;

class AbstractJdbcInputTableCacheTest {

    @Test
    void schemaTableDiscoveryRunsOnlyOnceAcrossWorkers() throws Exception {
        Path dbFile = Files.createTempFile("datay-input-cache-", ".db");
        String url = "jdbc:sqlite:" + dbFile;
        try (Connection conn = DriverManager.getConnection(url); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE table_b (id INTEGER)");
            st.execute("CREATE TABLE table_a (id INTEGER)");
        }

        String jobCode = "input-cache-test-" + System.nanoTime();
        String instanceCode = "instance";
        Path logFile = Path.of(System.getProperty("user.dir"), "log", jobCode, instanceCode + TaskLogger.LOG_FILE_SUFFIX);
        TaskLogger taskLogger = new TaskLogger(jobCode, instanceCode);
        try {
            StreamJdbcInput input = new StreamJdbcInput();
            input.setId("cache");
            input.setName("StreamJdbcInput");
            input.setTaskLogger(taskLogger);
            DatasourceInfo datasource = new DatasourceInfo();
            datasource.setType("sqlite");
            datasource.setUrl(url);
            datasource.setDriver("org.sqlite.JDBC");
            datasource.setDbschema("main");
            input.setDatasource(datasource);
            input.setSchema("main");
            input.setTable("");

            List<String> first = input.parseTables();
            List<String> second = input.parseTables();

            assertEquals(List.of("table_a", "table_b"), first);
            assertEquals(first, second);
            taskLogger.flush();

            String content = Files.readString(logFile);
            int occurrences = countOccurrences(content, "获取schema main 下的所有表");
            assertEquals(1, occurrences, "并发线程共享缓存，schema 表发现只应执行一次：" + content);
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

    private static int countOccurrences(String content, String token) {
        int count = 0;
        int from = 0;
        while ((from = content.indexOf(token, from)) >= 0) {
            count++;
            from += token.length();
        }
        return count;
    }
}
