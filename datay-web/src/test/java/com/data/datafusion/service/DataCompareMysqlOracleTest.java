package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.datafusion.domain.DataCompareTask;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.service.FileStorageConfigService.FileStorageConfig;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.job.ETLFlowTask;
import com.data.job.TaskInstance;
import com.data.job.TaskLogger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * 真实 MySQL ↔ Oracle 数据比对验证。
 *
 * <p>左侧 MySQL（test 库），右侧 Oracle（DATAY schema），覆盖一致、值差异、
 * 仅左存在、仅右存在，以及大小写/首尾空格归一化。</p>
 */
class DataCompareMysqlOracleTest {

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "1234qwer";
    private static final String MYSQL_SCHEMA = "test";

    private static final String ORACLE_URL = "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1";
    private static final String ORACLE_USER = "datay";
    private static final String ORACLE_PASSWORD = "datay123";
    private static final String ORACLE_SCHEMA = "DATAY";

    private static final String TABLE = "dc_m2o_cmp";
    private static final String NORMALIZE_TABLE = "dc_m2o_cmp_norm";
    private static final String LOB_TABLE = "dc_m2o_cmp_lob";
    private static final String LONG_LOB = "中A".repeat(3000);
    private static final byte[] SMALL_PAYLOAD = new byte[] { 0, 1, 2, 3, 127, -1, -128 };
    private static final byte[] LARGE_PAYLOAD = largePayload();

    @BeforeEach
    void checkDatabases() {
        assumeTrue(canConnect(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD), "本地 MySQL 不可用，跳过 MySQL↔Oracle 比对");
        assumeTrue(canConnect(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD), "本地 Oracle 不可用，跳过 MySQL↔Oracle 比对");
    }

    @AfterEach
    void tearDown() {
        try {
            executeMysql("DROP TABLE IF EXISTS " + MYSQL_SCHEMA + "." + TABLE);
            executeMysql("DROP TABLE IF EXISTS " + MYSQL_SCHEMA + "." + NORMALIZE_TABLE);
            executeMysql("DROP TABLE IF EXISTS " + MYSQL_SCHEMA + "." + LOB_TABLE);
        } catch (Exception ignored) {}
        dropOracle(TABLE);
        dropOracle(NORMALIZE_TABLE);
        dropOracle(LOB_TABLE);
    }

    @Test
    @Timeout(240)
    void comparesMysqlAndOracleDetail(@TempDir Path tempDir) throws Exception {
        prepareCompareTables();

        assertPair(
            tempDir,
            "mysql-oracle",
            dataSource("MYSQL", MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, MYSQL_SCHEMA),
            MYSQL_SCHEMA,
            dataSource("ORACLE", ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, ORACLE_SCHEMA),
            ORACLE_SCHEMA,
            TABLE,
            5,
            5,
            List.of("name", "amount", "memo", "updated_at", "birth_date"),
            Set.of("updated_at", "birth_date"),
            new Expected(3, 1, 1, 1, 3),
            false,
            false
        );
    }

    @Test
    @Timeout(240)
    void supportsIgnoreCaseAndTrimWhitespaceForMysqlOracle(@TempDir Path tempDir) throws Exception {
        prepareNormalizeTables();

        assertPair(
            tempDir,
            "mysql-oracle-normalized",
            dataSource("MYSQL", MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, MYSQL_SCHEMA),
            MYSQL_SCHEMA,
            dataSource("ORACLE", ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, ORACLE_SCHEMA),
            ORACLE_SCHEMA,
            NORMALIZE_TABLE,
            2,
            2,
            new Expected(2, 0, 0, 0, 0),
            true,
            true
        );
    }

    @Test
    @Timeout(240)
    void comparesClobAndBlobColumns(@TempDir Path tempDir) throws Exception {
        prepareLobTables();

        assertPair(
            tempDir,
            "mysql-oracle-lob",
            dataSource("MYSQL", MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, MYSQL_SCHEMA),
            MYSQL_SCHEMA,
            dataSource("ORACLE", ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, ORACLE_SCHEMA),
            ORACLE_SCHEMA,
            LOB_TABLE,
            3,
            3,
            List.of("name", "content", "payload"),
            Set.of(),
            new Expected(3, 0, 0, 0, 0),
            false,
            false
        );
    }

    private void assertPair(
        Path tempDir,
        String pairName,
        DataSourceDTO left,
        String leftSchema,
        DataSourceDTO right,
        String rightSchema,
        String table,
        long expectedLeftRows,
        long expectedRightRows,
        Expected expected
    ) throws Exception {
        assertPair(
            tempDir,
            pairName,
            left,
            leftSchema,
            right,
            rightSchema,
            table,
            expectedLeftRows,
            expectedRightRows,
            expected,
            false,
            false
        );
    }

    private void assertPair(
        Path tempDir,
        String pairName,
        DataSourceDTO left,
        String leftSchema,
        DataSourceDTO right,
        String rightSchema,
        String table,
        long expectedLeftRows,
        long expectedRightRows,
        Expected expected,
        boolean ignoreCase,
        boolean trimWhitespace
    ) throws Exception {
        assertPair(
            tempDir,
            pairName,
            left,
            leftSchema,
            right,
            rightSchema,
            table,
            expectedLeftRows,
            expectedRightRows,
            List.of("name", "amount", "memo"),
            Set.of(),
            expected,
            ignoreCase,
            trimWhitespace
        );
    }

    private void assertPair(
        Path tempDir,
        String pairName,
        DataSourceDTO left,
        String leftSchema,
        DataSourceDTO right,
        String rightSchema,
        String table,
        long expectedLeftRows,
        long expectedRightRows,
        List<String> compareColumns,
        Set<String> temporalColumns,
        Expected expected,
        boolean ignoreCase,
        boolean trimWhitespace
    ) throws Exception {
        String instanceCode = "dc-m2o-" + pairName + "-" + System.currentTimeMillis();
        String runDir = "data-compare/" + pairName;
        String resultPath = runDir + "/diff_result_" + instanceCode + ".csv";
        String summaryPath = runDir + "/summary_" + instanceCode + ".csv";
        Files.createDirectories(tempDir.resolve("tenants/test/" + runDir));

        DataCompareTask task = new DataCompareTask();
        task.setTaskName("verify-" + pairName);
        task.setLeftTable(table);
        task.setRightTable(table);
        task.setLeftWhere("");
        task.setRightWhere("");

        DataCompareSqlBuilder builder = new DataCompareSqlBuilder();
        String compareSql = builder.buildCompareSql(
            "0",
            List.of("id"),
            compareColumns,
            ignoreCase,
            trimWhitespace,
            temporalColumns
        );
        FileStorageConfig storage = new FileStorageConfig();
        storage.type = "local";
        storage.localBasePath = tempDir.toString();
        String exportSql = builder.buildExportSql(
            storage,
            "tenants/test",
            resultPath,
            summaryPath,
            "CSV",
            DataCompareSqlBuilder.tableName(DataCompareSqlBuilder.RESULT_TABLE, "0"),
            DataCompareSqlBuilder.tableName(DataCompareSqlBuilder.SUMMARY_TABLE, "0")
        );

        DataCompareService service = new DataCompareService(null, null, null, null, null, null, null, null, null);
        String jobJson = service.buildJobJson(task, left, right, leftSchema, rightSchema, compareSql, exportSql);
        runEtl(jobJson, instanceCode);

        Path summaryFile = tempDir.resolve("tenants/test/" + summaryPath);
        Path resultFile = tempDir.resolve("tenants/test/" + resultPath);
        assertThat(summaryFile).exists();
        assertThat(resultFile).exists();

        List<String> summaryValues = DataCompareResultService.parseCsvLine(Files.readAllLines(summaryFile).get(1));
        long leftRows = Long.parseLong(summaryValues.get(0));
        long rightRows = Long.parseLong(summaryValues.get(1));
        long sameRows = Long.parseLong(summaryValues.get(2));
        long valueDiffRows = Long.parseLong(summaryValues.get(3));
        long onlyLeftRows = Long.parseLong(summaryValues.get(4));
        long onlyRightRows = Long.parseLong(summaryValues.get(5));
        long diffRows = Long.parseLong(summaryValues.get(6));

        assertThat(leftRows).as(pairName + " left rows").isEqualTo(expectedLeftRows);
        assertThat(rightRows).as(pairName + " right rows").isEqualTo(expectedRightRows);
        assertThat(sameRows).as(pairName + " same rows").isEqualTo(expected.same);
        assertThat(valueDiffRows).as(pairName + " value diff rows").isEqualTo(expected.valueDiff);
        assertThat(onlyLeftRows).as(pairName + " only left rows").isEqualTo(expected.onlyLeft);
        assertThat(onlyRightRows).as(pairName + " only right rows").isEqualTo(expected.onlyRight);
        assertThat(diffRows).as(pairName + " diff rows").isEqualTo(expected.diff);

        List<String> resultLines = Files.readAllLines(resultFile);
        assertThat(resultLines).as(pairName + " result file").hasSize((int) expected.diff + 1);
        List<String> diffTypes = resultLines
            .stream()
            .skip(1)
            .map(line -> DataCompareResultService.parseCsvLine(line).get(0))
            .toList();
        if (expected.valueDiff > 0) {
            assertThat(diffTypes).contains("VALUE_DIFF");
        }
        if (expected.onlyLeft > 0) {
            assertThat(diffTypes).contains("ONLY_LEFT");
        }
        if (expected.onlyRight > 0) {
            assertThat(diffTypes).contains("ONLY_RIGHT");
        }
    }

    private void prepareCompareTables() throws Exception {
        executeMysql("DROP TABLE IF EXISTS " + MYSQL_SCHEMA + "." + TABLE);
        executeMysql(
            "CREATE TABLE " + MYSQL_SCHEMA + "." + TABLE
                + " (id BIGINT PRIMARY KEY, name VARCHAR(64), amount DECIMAL(10,2), memo VARCHAR(200),"
                + " updated_at DATETIME, birth_date DATE)"
        );
        executeMysql(
            "INSERT INTO " + MYSQL_SCHEMA + "." + TABLE + " VALUES "
                + "(1,'Alice',10.00,'m1','2025-01-02 03:04:05','1990-01-01'),"
                + "(2,'张三',21.00,'中文备注','2025-02-03 04:05:06','1991-02-02'),"
                + "(3,'Carol',30.00,'x','2025-03-04 05:06:07','1992-03-03'),"
                + "(4,'Dave',40.00,'d','2025-04-05 06:07:08','1993-04-04'),"
                + "(5,'李四',55.00,'only-left','2025-05-06 07:08:09','1994-05-05')"
        );

        dropOracle(TABLE);
        executeOracle(
            "CREATE TABLE " + ORACLE_SCHEMA + "." + TABLE
                + " (ID NUMBER(19) PRIMARY KEY, NAME VARCHAR2(64), AMOUNT NUMBER(10,2), MEMO VARCHAR2(200),"
                + " UPDATED_AT DATE, BIRTH_DATE DATE)"
        );
        executeOracle(
            "INSERT INTO " + ORACLE_SCHEMA + "." + TABLE + " VALUES "
                + "(1,'Alice',10.00,'m1',TO_DATE('2025-01-02 03:04:05','YYYY-MM-DD HH24:MI:SS'),DATE '1990-01-01'),"
                + "(2,'张三',21.00,'中文备注',TO_DATE('2025-02-03 04:05:06','YYYY-MM-DD HH24:MI:SS'),DATE '1991-02-02'),"
                + "(3,'Carol',31.00,'x',TO_DATE('2025-03-04 05:06:07','YYYY-MM-DD HH24:MI:SS'),DATE '1992-03-03'),"
                + "(4,'Dave',40.00,'d',TO_DATE('2025-04-05 06:07:08','YYYY-MM-DD HH24:MI:SS'),DATE '1993-04-04'),"
                + "(6,'王五',60.00,'only-right',TO_DATE('2025-06-07 08:09:10','YYYY-MM-DD HH24:MI:SS'),DATE '1995-06-06')"
        );
    }

    private void prepareNormalizeTables() throws Exception {
        executeMysql("DROP TABLE IF EXISTS " + MYSQL_SCHEMA + "." + NORMALIZE_TABLE);
        executeMysql(
            "CREATE TABLE " + MYSQL_SCHEMA + "." + NORMALIZE_TABLE
                + " (id BIGINT PRIMARY KEY, name VARCHAR(64), amount DECIMAL(10,2), memo VARCHAR(200))"
        );
        executeMysql(
            "INSERT INTO " + MYSQL_SCHEMA + "." + NORMALIZE_TABLE + " VALUES "
                + "(1,' Alice ',10.00,' note '),"
                + "(2,'BOB',20.00,'X')"
        );

        dropOracle(NORMALIZE_TABLE);
        executeOracle(
            "CREATE TABLE " + ORACLE_SCHEMA + "." + NORMALIZE_TABLE
                + " (ID NUMBER(19) PRIMARY KEY, NAME VARCHAR2(64), AMOUNT NUMBER(10,2), MEMO VARCHAR2(200))"
        );
        executeOracle(
            "INSERT INTO " + ORACLE_SCHEMA + "." + NORMALIZE_TABLE + " VALUES "
                + "(1,'alice',10.00,'note'),"
                + "(2,'bob ',20.00,'x ')"
        );
    }

    private void prepareLobTables() throws Exception {
        executeMysql("DROP TABLE IF EXISTS " + MYSQL_SCHEMA + "." + LOB_TABLE);
        executeMysql(
            "CREATE TABLE " + MYSQL_SCHEMA + "." + LOB_TABLE
                + " (id BIGINT PRIMARY KEY, name VARCHAR(64), content MEDIUMTEXT, payload MEDIUMBLOB)"
        );
        try (
            Connection connection = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO " + MYSQL_SCHEMA + "." + LOB_TABLE + " (id, name, content, payload) VALUES (?, ?, ?, ?)"
            )
        ) {
            ps.setLong(1, 1L);
            ps.setString(2, "lob-1");
            ps.setString(3, "中文CLOB内容");
            ps.setBytes(4, SMALL_PAYLOAD);
            ps.executeUpdate();

            ps.setLong(1, 2L);
            ps.setString(2, "lob-2");
            ps.setString(3, LONG_LOB);
            ps.setBytes(4, LARGE_PAYLOAD);
            ps.executeUpdate();

            ps.setLong(1, 3L);
            ps.setString(2, "lob-null");
            ps.setObject(3, null);
            ps.setObject(4, null);
            ps.executeUpdate();
        }

        dropOracle(LOB_TABLE);
        executeOracle(
            "CREATE TABLE " + ORACLE_SCHEMA + "." + LOB_TABLE
                + " (ID NUMBER(19) PRIMARY KEY, NAME VARCHAR2(64), CONTENT CLOB, PAYLOAD BLOB)"
        );
        try (
            Connection connection = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO " + ORACLE_SCHEMA + "." + LOB_TABLE + " (ID, NAME, CONTENT, PAYLOAD) VALUES (?, ?, ?, ?)"
            )
        ) {
            ps.setLong(1, 1L);
            ps.setString(2, "lob-1");
            ps.setString(3, "中文CLOB内容");
            ps.setBytes(4, SMALL_PAYLOAD);
            ps.executeUpdate();

            ps.setLong(1, 2L);
            ps.setString(2, "lob-2");
            ps.setString(3, LONG_LOB);
            ps.setBytes(4, LARGE_PAYLOAD);
            ps.executeUpdate();

            ps.setLong(1, 3L);
            ps.setString(2, "lob-null");
            ps.setObject(3, null);
            ps.setObject(4, null);
            ps.executeUpdate();
        }
    }

    private void runEtl(String jobJson, String instanceCode) throws Exception {
        TaskInstance taskInstance = new TaskInstance();
        taskInstance.setJobCode("dc-m2o-verify");
        taskInstance.setInstanceCode(instanceCode);
        taskInstance.setJobContext(jobJson);
        taskInstance.setType(TaskConstants.TASK_TYPE_ETL);

        TaskLogger logger = new TaskLogger("dc-m2o-verify", instanceCode);
        try {
            ETLFlowTask flowTask = new ETLFlowTask(taskInstance, logger);
            flowTask.runJob(jobJson);
        } finally {
            logger.closeLogFile();
        }
    }

    private static DataSourceDTO dataSource(String type, String url, String username, String password, String schema) {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setType(type);
        dto.setUrl(url);
        dto.setUsername(username);
        dto.setPassword(password);
        dto.setSchemaName(schema);
        dto.setHostname("127.0.0.1");
        return dto;
    }

    private static boolean canConnect(String url, String username, String password) {
        try (Connection ignored = DriverManager.getConnection(url, username, password)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void executeMysql(String sql) throws Exception {
        try (Connection connection = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private void executeOracle(String sql) throws Exception {
        try (Connection connection = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
            Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private void dropOracle(String table) {
        try {
            executeOracle("DROP TABLE " + ORACLE_SCHEMA + "." + table);
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }

    private static byte[] largePayload() {
        byte[] bytes = new byte[3000];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i % 251);
        }
        return bytes;
    }

    private record Expected(long same, long valueDiff, long onlyLeft, long onlyRight, long diff) {}
}