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
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Oracle → Oracle 数据迁移 + 数据比对端到端验证。
 *
 * <p>覆盖 NUMBER 各精度、BINARY_DOUBLE、CHAR/VARCHAR2/CLOB、RAW/BLOB、DATE/TIMESTAMP/
 * TIMESTAMP WITH TIME ZONE，以及 NULL、中文、负数和大字段；迁移完成后通过数据比对任务
 * 逐字段校验源表与目标表。</p>
 *
 * <p>依赖本机 Oracle(1521/FREEPDB1)，不可用时自动跳过。</p>
 */
class OracleToOracleMigrationCompareTest {

    private static final String ORACLE_URL = "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1";
    private static final String USER = "datay";
    private static final String PASSWORD = "datay123";
    private static final String SCHEMA = "DATAY";
    private static final String SRC_TABLE = "O2O_TYPES_SRC";
    private static final String DST_TABLE = "O2O_TYPES_TGT";

    /** 除主键外参与比对的全部字段。 */
    private static final List<String> COMPARE_COLUMNS = List.of(
        "c_smallint",
        "c_int",
        "c_bigint",
        "c_number",
        "c_binary_double",
        "c_char",
        "c_varchar",
        "c_clob",
        "c_blob",
        "c_raw",
        "c_date",
        "c_timestamp",
        "c_timestamp_tz"
    );

    private static final Set<String> TEMPORAL_COLUMNS = Set.of("c_date", "c_timestamp", "c_timestamp_tz");

    private static final byte[] SMALL_PAYLOAD = new byte[] { 0, 1, 2, 3, 127, -1, -128 };
    private static final byte[] LARGE_PAYLOAD = largePayload();
    private static final String LONG_CLOB = "长文本-中文".repeat(800);

    @BeforeEach
    void checkOracle() {
        assumeTrue(canConnect(), "本地 Oracle 不可用，跳过 Oracle→Oracle 迁移比对");
    }

    @AfterEach
    void tearDown() {
        dropTable(SRC_TABLE);
        dropTable(DST_TABLE);
        com.data.metadata.util.DBUtils.closePool(ORACLE_URL, USER);
    }

    @Test
    @Timeout(420)
    void migratesBroadTypesAndComparesAllFields(@TempDir Path tempDir) throws Exception {
        prepareSource();

        runMigration();

        assertThat(readTargetColumnCount()).as("目标表字段数量").isEqualTo(14);

        CompareResult result = runDataCompare(tempDir);
        System.out.println("Oracle→Oracle 数据比对结果: " + result);

        assertThat(result.leftRows()).as("源表行数").isEqualTo(4);
        assertThat(result.rightRows()).as("目标表行数").isEqualTo(4);
        assertThat(result.diffRows()).as("差异行数（含缺失/值差异）").isZero();
        assertThat(result.sameRows()).as("完全一致行数").isEqualTo(4);
        assertThat(result.valueDiffRows()).as("字段值差异行数").isZero();
        assertThat(result.onlyLeftRows()).as("仅源表存在行数").isZero();
        assertThat(result.onlyRightRows()).as("仅目标表存在行数").isZero();
    }

    private void prepareSource() throws Exception {
        dropTable(SRC_TABLE);
        dropTable(DST_TABLE);
        execute(
            "CREATE TABLE " + SCHEMA + "." + SRC_TABLE + " ("
                + "ID NUMBER(19) NOT NULL, "
                + "C_SMALLINT NUMBER(5), "
                + "C_INT NUMBER(10), "
                + "C_BIGINT NUMBER(19), "
                + "C_NUMBER NUMBER(20,6), "
                + "C_BINARY_DOUBLE BINARY_DOUBLE, "
                + "C_CHAR CHAR(10), "
                + "C_VARCHAR VARCHAR2(100), "
                + "C_CLOB CLOB, "
                + "C_BLOB BLOB, "
                + "C_RAW RAW(16), "
                + "C_DATE DATE, "
                + "C_TIMESTAMP TIMESTAMP(6), "
                + "C_TIMESTAMP_TZ TIMESTAMP(6) WITH TIME ZONE, "
                + "CONSTRAINT PK_" + SRC_TABLE + " PRIMARY KEY (ID)"
                + ")"
        );

        try (
            Connection conn = DriverManager.getConnection(ORACLE_URL, USER, PASSWORD);
            PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO " + SCHEMA + "." + SRC_TABLE + " ("
                    + "ID,C_SMALLINT,C_INT,C_BIGINT,C_NUMBER,C_BINARY_DOUBLE,C_CHAR,C_VARCHAR,"
                    + "C_CLOB,C_BLOB,C_RAW,C_DATE,C_TIMESTAMP,C_TIMESTAMP_TZ"
                    + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
            )
        ) {
            insertRow(
                ps,
                1L,
                1234,
                123456,
                9000000000L,
                new BigDecimal("12345.678901"),
                3.1415926535d,
                "abc",
                "hello世界",
                "CLOB-中文内容\n第二行",
                SMALL_PAYLOAD,
                hex("DEADBEEF00112233445566778899AABB"),
                Timestamp.valueOf("2024-03-15 12:34:56"),
                Timestamp.valueOf("2024-03-15 12:34:56.789123"),
                OffsetDateTime.of(2024, 3, 15, 12, 34, 56, 789_123_000, ZoneOffset.ofHours(8))
            );
            insertRow(
                ps,
                2L,
                0,
                0,
                0L,
                BigDecimal.ZERO,
                0d,
                "",
                "row2",
                "",
                new byte[0],
                hex("00000000000000000000000000000000"),
                Timestamp.valueOf("1970-01-02 00:00:00"),
                Timestamp.valueOf("1970-01-01 00:00:00"),
                OffsetDateTime.of(1970, 1, 2, 0, 0, 1, 0, ZoneOffset.UTC)
            );
            insertRow(
                ps,
                3L,
                32767,
                2147483647,
                Long.MAX_VALUE,
                new BigDecimal("99999999999999.999999"),
                1.7976931348623157d,
                "MAX",
                "row3-max",
                LONG_CLOB,
                LARGE_PAYLOAD,
                hex("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF"),
                Timestamp.valueOf("9999-12-31 23:59:59"),
                Timestamp.valueOf("9999-12-31 23:59:59.999999"),
                OffsetDateTime.of(2038, 1, 19, 3, 14, 7, 999_000_000, ZoneOffset.ofHours(-5))
            );
            insertRow(
                ps,
                4L,
                -32768,
                Integer.MIN_VALUE,
                Long.MIN_VALUE,
                new BigDecimal("-12345.678901"),
                -3.1415926535d,
                "空",
                "row4-null",
                null,
                null,
                null,
                null,
                null,
                null
            );
        }
    }

    private void insertRow(
        PreparedStatement ps,
        long id,
        int small,
        int intVal,
        long big,
        BigDecimal number,
        double binaryDouble,
        String charVal,
        String varchar,
        String clob,
        byte[] blob,
        byte[] raw,
        Timestamp date,
        Timestamp timestamp,
        OffsetDateTime timestampTz
    ) throws Exception {
        ps.setLong(1, id);
        ps.setInt(2, small);
        ps.setInt(3, intVal);
        ps.setLong(4, big);
        ps.setBigDecimal(5, number);
        ps.setDouble(6, binaryDouble);
        ps.setString(7, charVal);
        ps.setString(8, varchar);
        if (clob == null) {
            ps.setNull(9, Types.CLOB);
        } else {
            ps.setCharacterStream(9, new StringReader(clob));
        }
        if (blob == null) {
            ps.setNull(10, Types.BLOB);
        } else {
            ps.setBytes(10, blob);
        }
        if (raw == null) {
            ps.setNull(11, Types.VARBINARY);
        } else {
            ps.setBytes(11, raw);
        }
        ps.setTimestamp(12, date);
        ps.setTimestamp(13, timestamp);
        if (timestampTz == null) {
            ps.setNull(14, Types.TIMESTAMP_WITH_TIMEZONE);
        } else {
            ps.setObject(14, timestampTz);
        }
        ps.executeUpdate();
    }

    private void runMigration() throws Exception {
        String job = """
            {
              "units": [
                {
                  ".id": "StreamJdbcInput",
                  ".name": "StreamJdbcInput",
                  "sourceId": {
                    "type": "oracle",
                    "url": "%s",
                    "driver": "oracle.jdbc.OracleDriver",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  },
                  "schema": "%s",
                  "table": "%s"
                },
                {
                  ".id": "StreamJdbcOutput",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {
                    "type": "oracle",
                    "url": "%s",
                    "driver": "oracle.jdbc.OracleDriver",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  },
                  "schema": "%s",
                  "table": "%s",
                  "model": "overwrite",
                  "dropIfTableExists": true
                }
              ],
              "connections": [
                { "sourceId": "StreamJdbcInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            ORACLE_URL, USER, PASSWORD, SCHEMA, SCHEMA, SRC_TABLE,
            ORACLE_URL, USER, PASSWORD, SCHEMA, SCHEMA, DST_TABLE
        );
        new ETLFlowTask().runJob(job);
    }

    private CompareResult runDataCompare(Path tempDir) throws Exception {
        String instanceCode = "o2o-compare-" + System.currentTimeMillis();
        String runDir = "data-compare/o2o";
        String resultPath = runDir + "/diff_result_" + instanceCode + ".csv";
        String summaryPath = runDir + "/summary_" + instanceCode + ".csv";
        Files.createDirectories(tempDir.resolve("tenants/test/" + runDir));

        DataCompareTask task = new DataCompareTask();
        task.setTaskName("verify-o2o");
        task.setLeftTable(SRC_TABLE);
        task.setRightTable(DST_TABLE);
        task.setLeftWhere("");
        task.setRightWhere("");

        DataCompareSqlBuilder builder = new DataCompareSqlBuilder();
        String compareSql = builder.buildCompareSql(
            "0",
            List.of("id"),
            COMPARE_COLUMNS,
            false,
            false,
            TEMPORAL_COLUMNS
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

        DataSourceDTO source = dataSource(SCHEMA);
        DataSourceDTO target = dataSource(SCHEMA);
        DataCompareService service = new DataCompareService(null, null, null, null, null, null, null, null, null);
        String jobJson = service.buildJobJson(task, source, target, SCHEMA, SCHEMA, compareSql, exportSql);
        runEtl(jobJson, instanceCode);

        Path summaryFile = tempDir.resolve("tenants/test/" + summaryPath);
        Path resultFile = tempDir.resolve("tenants/test/" + resultPath);
        assertThat(summaryFile).exists();
        assertThat(resultFile).exists();

        List<String> values = DataCompareResultService.parseCsvLine(Files.readAllLines(summaryFile).get(1));
        List<String> resultLines = Files.readAllLines(resultFile);
        if (resultLines.size() > 1) {
            System.out.println("数据比对差异明细：");
            resultLines.forEach(System.out::println);
        }
        return new CompareResult(
            Long.parseLong(values.get(0)),
            Long.parseLong(values.get(1)),
            Long.parseLong(values.get(2)),
            Long.parseLong(values.get(3)),
            Long.parseLong(values.get(4)),
            Long.parseLong(values.get(5)),
            Long.parseLong(values.get(6))
        );
    }

    private int readTargetColumnCount() throws Exception {
        try (
            Connection conn = DriverManager.getConnection(ORACLE_URL, USER, PASSWORD);
            PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM ALL_TAB_COLUMNS WHERE OWNER = ? AND TABLE_NAME = ?"
            )
        ) {
            ps.setString(1, SCHEMA);
            ps.setString(2, DST_TABLE);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private void runEtl(String jobJson, String instanceCode) throws Exception {
        TaskInstance taskInstance = new TaskInstance();
        taskInstance.setJobCode("o2o-verify");
        taskInstance.setInstanceCode(instanceCode);
        taskInstance.setJobContext(jobJson);
        taskInstance.setType(TaskConstants.TASK_TYPE_ETL);

        TaskLogger logger = new TaskLogger("o2o-verify", instanceCode);
        try {
            new ETLFlowTask(taskInstance, logger).runJob(jobJson);
        } finally {
            logger.closeLogFile();
        }
    }

    private static DataSourceDTO dataSource(String schema) {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setType("ORACLE");
        dto.setUrl(ORACLE_URL);
        dto.setUsername(USER);
        dto.setPassword(PASSWORD);
        dto.setSchemaName(schema);
        dto.setHostname("127.0.0.1");
        return dto;
    }

    private static byte[] largePayload() {
        byte[] bytes = new byte[2000];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i % 251);
        }
        return bytes;
    }

    private static byte[] hex(String value) {
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < value.length(); i += 2) {
            bytes[i / 2] = (byte) Integer.parseInt(value.substring(i, i + 2), 16);
        }
        return bytes;
    }

    private static boolean canConnect() {
        try (Connection ignored = DriverManager.getConnection(ORACLE_URL, USER, PASSWORD)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void execute(String sql) throws Exception {
        try (Connection conn = DriverManager.getConnection(ORACLE_URL, USER, PASSWORD); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private static void dropTable(String table) {
        try {
            execute("DROP TABLE " + SCHEMA + "." + table + " PURGE");
        } catch (Exception ignored) {
            // ignore
        }
    }

    private record CompareResult(
        long leftRows,
        long rightRows,
        long sameRows,
        long valueDiffRows,
        long onlyLeftRows,
        long onlyRightRows,
        long diffRows
    ) {}
}
