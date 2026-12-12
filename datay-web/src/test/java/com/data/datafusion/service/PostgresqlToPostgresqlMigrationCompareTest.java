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
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * PostgreSQL → PostgreSQL 数据迁移 + 数据比对端到端验证。
 *
 * <p>覆盖数值、字符、布尔、二进制、日期时间、时区时间、UUID、JSONB 等类型，
 * 以及 NULL、空串、中文、负数和高精度小数；迁移完成后通过数据比对任务逐字段校验。</p>
 *
 * <p>依赖本机 PostgreSQL(5432)，不可用时自动跳过。</p>
 */
class PostgresqlToPostgresqlMigrationCompareTest {

    private static final String PG_URL = "jdbc:postgresql://127.0.0.1:5432/testdb";
    private static final String USER = "admin";
    private static final String PASSWORD = "123456";
    private static final String SCHEMA = "public";
    private static final String SRC_TABLE = "p2p_types_src";
    private static final String DST_TABLE = "p2p_types_tgt";

    /** 除主键外参与比对的全部字段。 */
    private static final List<String> COMPARE_COLUMNS = List.of(
        "c_smallint",
        "c_int",
        "c_bigint",
        "c_numeric",
        "c_real",
        "c_double",
        "c_bool",
        "c_char",
        "c_varchar",
        "c_text",
        "c_bytea",
        "c_date",
        "c_time",
        "c_timestamp",
        "c_timestamptz",
        "c_uuid",
        "c_jsonb"
    );

    private static final Set<String> TEMPORAL_COLUMNS = Set.of(
        "c_date",
        "c_timestamp",
        "c_timestamptz"
    );

    private static final byte[] PAYLOAD = new byte[] { 0, 1, 2, 3, 127, -1, -128, 10, 13 };
    private static final byte[] LARGE_PAYLOAD = largePayload();
    private static final String LONG_TEXT = "长文本-中文".repeat(800);

    @BeforeEach
    void checkPostgresql() {
        assumeTrue(canConnect(), "本地 PostgreSQL 不可用，跳过 PostgreSQL→PostgreSQL 迁移比对");
    }

    @AfterEach
    void tearDown() {
        dropTable(SRC_TABLE);
        dropTable(DST_TABLE);
        com.data.metadata.util.DBUtils.closePool(PG_URL, USER);
    }

    @Test
    @Timeout(300)
    void migratesBroadTypesAndComparesAllFields(@TempDir Path tempDir) throws Exception {
        prepareSource();

        runMigration();

        CompareResult result = runDataCompare(tempDir);
        System.out.println("PostgreSQL→PostgreSQL 数据比对结果: " + result);

        assertThat(result.leftRows()).as("源表行数").isEqualTo(4);
        assertThat(result.rightRows()).as("目标表行数").isEqualTo(4);
        assertThat(result.diffRows()).as("差异行数（含缺失/值差异）").isZero();
        assertThat(result.sameRows()).as("完全一致行数").isEqualTo(4);
        assertThat(result.valueDiffRows()).as("字段值差异行数").isZero();
        assertThat(result.onlyLeftRows()).as("仅源表存在行数").isZero();
        assertThat(result.onlyRightRows()).as("仅目标表存在行数").isZero();
    }

    private void prepareSource() throws Exception {
        execute("DROP TABLE IF EXISTS " + SCHEMA + "." + SRC_TABLE);
        execute("DROP TABLE IF EXISTS " + SCHEMA + "." + DST_TABLE);
        execute(
            "CREATE TABLE " + SCHEMA + "." + SRC_TABLE + " ("
                + "id BIGINT NOT NULL, "
                + "c_smallint SMALLINT NOT NULL DEFAULT 1, "
                + "c_int INTEGER DEFAULT -2, "
                + "c_bigint BIGINT DEFAULT 5000000000, "
                + "c_numeric NUMERIC(20,6) DEFAULT 12345.678901, "
                + "c_real REAL DEFAULT 1.5, "
                + "c_double DOUBLE PRECISION DEFAULT 3.1415926535, "
                + "c_bool BOOLEAN NOT NULL DEFAULT TRUE, "
                + "c_char CHAR(10) DEFAULT 'abc', "
                + "c_varchar VARCHAR(100) NOT NULL DEFAULT 'hello世界', "
                + "c_text TEXT, "
                + "c_bytea BYTEA, "
                + "c_date DATE DEFAULT '2024-01-02', "
                + "c_time TIME(3) DEFAULT '12:34:56.789', "
                + "c_timestamp TIMESTAMP(3) DEFAULT '2024-03-15 12:34:56.789', "
                + "c_timestamptz TIMESTAMP(3) WITH TIME ZONE DEFAULT '2024-03-15 12:34:56.789+08', "
                + "c_uuid UUID DEFAULT '11111111-2222-3333-4444-555555555555', "
                + "c_jsonb JSONB DEFAULT '{\"a\":1,\"b\":\"中文\"}'::jsonb, "
                + "PRIMARY KEY (id)"
                + ")"
        );

        try (
            Connection conn = DriverManager.getConnection(PG_URL, USER, PASSWORD);
            PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO " + SCHEMA + "." + SRC_TABLE + " ("
                    + "id,c_smallint,c_int,c_bigint,c_numeric,c_real,c_double,c_bool,c_char,c_varchar,"
                    + "c_text,c_bytea,c_date,c_time,c_timestamp,c_timestamptz,c_uuid,c_jsonb"
                    + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
            )
        ) {
            insertRow(
                ps,
                1L,
                (short) 1234,
                123456,
                9000000000L,
                new BigDecimal("12345.678901"),
                1.5f,
                3.1415926535d,
                true,
                "abc",
                "hello世界",
                "text-value",
                PAYLOAD,
                java.sql.Date.valueOf("2024-03-15"),
                java.sql.Time.valueOf("12:34:56"),
                Timestamp.valueOf("2024-03-15 12:34:56.789"),
                Timestamp.valueOf("2024-03-15 12:34:56.789"),
                UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
                "{\"a\":1,\"b\":\"中文\",\"arr\":[1,2,3]}"
            );
            insertRow(
                ps,
                2L,
                (short) 0,
                0,
                0L,
                BigDecimal.ZERO,
                0f,
                0d,
                false,
                "",
                "row2",
                "",
                new byte[0],
                java.sql.Date.valueOf("1970-01-02"),
                java.sql.Time.valueOf("00:00:00"),
                Timestamp.valueOf("1970-01-01 00:00:00"),
                Timestamp.valueOf("1970-01-02 00:00:01"),
                UUID.fromString("00000000-0000-0000-0000-000000000000"),
                "{}"
            );
            insertRow(
                ps,
                3L,
                Short.MAX_VALUE,
                Integer.MAX_VALUE,
                Long.MAX_VALUE,
                new BigDecimal("99999999999999.999999"),
                123.456f,
                1.7976931348623157d,
                true,
                "MAX",
                "row3-max",
                LONG_TEXT,
                LARGE_PAYLOAD,
                java.sql.Date.valueOf("9999-12-31"),
                java.sql.Time.valueOf("23:59:59"),
                Timestamp.valueOf("9999-12-31 23:59:59.999"),
                Timestamp.valueOf("2038-01-19 03:14:07.999"),
                UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff"),
                "{\"nested\":{\"k\":[1,2,3]},\"flag\":true}"
            );
            insertRow(
                ps,
                4L,
                Short.MIN_VALUE,
                Integer.MIN_VALUE,
                Long.MIN_VALUE,
                new BigDecimal("-12345.678901"),
                -1.5f,
                -3.1415926535d,
                false,
                "空",
                "row4-null",
                null,
                null,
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
        short small,
        int intVal,
        long big,
        BigDecimal numeric,
        float real,
        double doubleVal,
        boolean bool,
        String charVal,
        String varchar,
        String text,
        byte[] bytea,
        java.sql.Date date,
        java.sql.Time time,
        Timestamp timestamp,
        Timestamp timestamptz,
        UUID uuid,
        String jsonb
    ) throws Exception {
        ps.setLong(1, id);
        ps.setShort(2, small);
        ps.setInt(3, intVal);
        ps.setLong(4, big);
        ps.setBigDecimal(5, numeric);
        ps.setFloat(6, real);
        ps.setDouble(7, doubleVal);
        ps.setBoolean(8, bool);
        ps.setString(9, charVal);
        ps.setString(10, varchar);
        ps.setString(11, text);
        ps.setBytes(12, bytea);
        ps.setDate(13, date);
        ps.setTime(14, time);
        ps.setTimestamp(15, timestamp);
        ps.setTimestamp(16, timestamptz);
        ps.setObject(17, uuid);
        if (jsonb == null) {
            ps.setNull(18, java.sql.Types.OTHER);
        } else {
            ps.setObject(18, jsonb, java.sql.Types.OTHER);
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
                    "type": "postgresql",
                    "url": "%s",
                    "driver": "org.postgresql.Driver",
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
                    "type": "postgresql",
                    "url": "%s",
                    "driver": "org.postgresql.Driver",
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
            PG_URL, USER, PASSWORD, SCHEMA, SCHEMA, SRC_TABLE,
            PG_URL, USER, PASSWORD, SCHEMA, SCHEMA, DST_TABLE
        );
        new ETLFlowTask().runJob(job);
    }

    private CompareResult runDataCompare(Path tempDir) throws Exception {
        String instanceCode = "p2p-compare-" + System.currentTimeMillis();
        String runDir = "data-compare/p2p";
        String resultPath = runDir + "/diff_result_" + instanceCode + ".csv";
        String summaryPath = runDir + "/summary_" + instanceCode + ".csv";
        Files.createDirectories(tempDir.resolve("tenants/test/" + runDir));

        DataCompareTask task = new DataCompareTask();
        task.setTaskName("verify-p2p");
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

    private void runEtl(String jobJson, String instanceCode) throws Exception {
        TaskInstance taskInstance = new TaskInstance();
        taskInstance.setJobCode("p2p-verify");
        taskInstance.setInstanceCode(instanceCode);
        taskInstance.setJobContext(jobJson);
        taskInstance.setType(TaskConstants.TASK_TYPE_ETL);

        TaskLogger logger = new TaskLogger("p2p-verify", instanceCode);
        try {
            new ETLFlowTask(taskInstance, logger).runJob(jobJson);
        } finally {
            logger.closeLogFile();
        }
    }

    private static DataSourceDTO dataSource(String schema) {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setType("POSTGRESQL");
        dto.setUrl(PG_URL);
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

    private static boolean canConnect() {
        try (Connection ignored = DriverManager.getConnection(PG_URL, USER, PASSWORD)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void execute(String sql) throws Exception {
        try (Connection conn = DriverManager.getConnection(PG_URL, USER, PASSWORD); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private static void dropTable(String table) {
        try {
            execute("DROP TABLE IF EXISTS " + SCHEMA + "." + table);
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
