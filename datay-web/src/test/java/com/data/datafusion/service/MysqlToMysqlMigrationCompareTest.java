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
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * MySQL → MySQL 数据迁移 + 数据比对端到端验证。
 *
 * <p>覆盖大部分 MySQL 字段类型、NOT NULL / 默认值 / 注释，以及 NULL、空串、中文、
 * 二进制、小数秒时间等数据形态；迁移完成后使用数据比对任务逐字段校验源表与目标表。</p>
 *
 * <p>依赖本机 MySQL(3306)，不可用时自动跳过。</p>
 */
class MysqlToMysqlMigrationCompareTest {

    private static final String SERVER_URL = "jdbc:mysql://127.0.0.1:3306/?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String SRC_URL = "jdbc:mysql://127.0.0.1:3306/m2m_src?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String DST_URL = "jdbc:mysql://127.0.0.1:3306/m2m_dst?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String USER = "root";
    private static final String PASSWORD = "1234qwer";
    private static final String SRC_SCHEMA = "m2m_src";
    private static final String DST_SCHEMA = "m2m_dst";
    private static final String SRC_TABLE = "m2m_types_src";
    private static final String DST_TABLE = "m2m_types_tgt";

    /** 除主键外参与比对的全部字段。 */
    private static final List<String> COMPARE_COLUMNS = List.of(
        "c_tinyint",
        "c_smallint",
        "c_mediumint",
        "c_int",
        "c_bigint",
        "c_utinyint",
        "c_usmallint",
        "c_umediumint",
        "c_uint",
        "c_ubigint",
        "c_decimal",
        "c_float",
        "c_double",
        "c_bit",
        "c_bool",
        "c_char",
        "c_varchar",
        "c_text",
        "c_mediumtext",
        "c_binary",
        "c_varbinary",
        "c_blob",
        "c_date",
        "c_time",
        "c_datetime",
        "c_timestamp",
        "c_year",
        "c_enum",
        "c_set",
        "c_json"
    );

    @BeforeEach
    void checkMysql() {
        assumeTrue(canConnect(SERVER_URL), "本地 MySQL 不可用，跳过 MySQL→MySQL 迁移比对");
    }

    @AfterEach
    void tearDown() {
        try {
            execute(SERVER_URL, "DROP TABLE IF EXISTS " + SRC_SCHEMA + "." + SRC_TABLE);
            execute(SERVER_URL, "DROP TABLE IF EXISTS " + DST_SCHEMA + "." + DST_TABLE);
        } catch (Exception ignored) {
            // ignore
        }
    }

    @Test
    @Timeout(300)
    void migratesBroadTypesAndComparesAllFields(@TempDir Path tempDir) throws Exception {
        prepareSource();

        runMigration();

        // 结构差异：类型、NOT NULL、默认值、自增、ON UPDATE、索引键都要与源表一致
        Map<String, List<String>> schemaDiff = diffSchema();
        if (!schemaDiff.isEmpty()) {
            System.out.println("MySQL→MySQL 结构差异（列 -> 源值 / 目标值）：");
            schemaDiff.forEach((column, values) -> System.out.println("  " + column + " -> " + values));
        }
        assertThat(schemaDiff).as("源表与目标表结构应完全一致").isEmpty();

        CompareResult result = runDataCompare(tempDir);
        System.out.println("MySQL→MySQL 数据比对结果: " + result);

        assertThat(result.leftRows()).as("源表行数").isEqualTo(4);
        assertThat(result.rightRows()).as("目标表行数").isEqualTo(4);
        assertThat(result.diffRows()).as("差异行数（含缺失/值差异）").isZero();
        assertThat(result.sameRows()).as("完全一致行数").isEqualTo(4);
        assertThat(result.valueDiffRows()).as("字段值差异行数").isZero();
        assertThat(result.onlyLeftRows()).as("仅源表存在行数").isZero();
        assertThat(result.onlyRightRows()).as("仅目标表存在行数").isZero();
    }

    private void prepareSource() throws Exception {
        execute(SERVER_URL, "CREATE DATABASE IF NOT EXISTS " + SRC_SCHEMA + " DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        execute(SERVER_URL, "CREATE DATABASE IF NOT EXISTS " + DST_SCHEMA + " DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        execute(SERVER_URL, "DROP TABLE IF EXISTS " + SRC_SCHEMA + "." + SRC_TABLE);
        execute(SERVER_URL, "DROP TABLE IF EXISTS " + DST_SCHEMA + "." + DST_TABLE);
        execute(
            SERVER_URL,
            "CREATE TABLE " + SRC_SCHEMA + "." + SRC_TABLE + " ("
                + "id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键', "
                + "c_tinyint TINYINT NOT NULL DEFAULT 1 COMMENT 'tiny', "
                + "c_smallint SMALLINT DEFAULT -2, "
                + "c_mediumint MEDIUMINT DEFAULT 3, "
                + "c_int INT NOT NULL DEFAULT 4, "
                + "c_bigint BIGINT DEFAULT 5000000000, "
                + "c_utinyint TINYINT UNSIGNED DEFAULT 200, "
                + "c_usmallint SMALLINT UNSIGNED DEFAULT 60000, "
                + "c_umediumint MEDIUMINT UNSIGNED DEFAULT 16000000, "
                + "c_uint INT UNSIGNED DEFAULT 4000000000, "
                + "c_ubigint BIGINT UNSIGNED DEFAULT 18000000000000000000, "
                + "c_decimal DECIMAL(18,6) DEFAULT 12345.678901, "
                + "c_float FLOAT DEFAULT 1.5, "
                + "c_double DOUBLE DEFAULT 3.1415926535, "
                + "c_bit BIT(8) DEFAULT b'10101010', "
                + "c_bool TINYINT(1) NOT NULL DEFAULT 1, "
                + "c_char CHAR(10) DEFAULT 'abc', "
                + "c_varchar VARCHAR(100) NOT NULL DEFAULT 'hello世界', "
                + "c_text TEXT, "
                + "c_mediumtext MEDIUMTEXT, "
                + "c_binary BINARY(8) DEFAULT 0xDEADBEEF00000000, "
                + "c_varbinary VARBINARY(64) DEFAULT 0xCAFEBABE, "
                + "c_blob BLOB, "
                + "c_date DATE DEFAULT '2024-01-02', "
                + "c_time TIME(3) DEFAULT '12:34:56.789', "
                + "c_datetime DATETIME(3) DEFAULT '2024-03-15 12:34:56.789', "
                + "c_timestamp TIMESTAMP(6) NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6), "
                + "c_year YEAR DEFAULT 2024, "
                + "c_enum ENUM('a','b','c') DEFAULT 'b', "
                + "c_set SET('x','y','z') DEFAULT 'x,z', "
                + "c_json JSON DEFAULT (JSON_OBJECT('a', 1, 'b', '中文')), "
                + "PRIMARY KEY (id), "
                + "UNIQUE KEY uk_varchar (c_varchar), "
                + "KEY idx_int (c_int)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='类型覆盖表'"
        );

        try (
            Connection conn = DriverManager.getConnection(SRC_URL, USER, PASSWORD);
            PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO " + SRC_TABLE + " ("
                    + "id,c_tinyint,c_smallint,c_mediumint,c_int,c_bigint,c_utinyint,c_usmallint,"
                    + "c_umediumint,c_uint,c_ubigint,c_decimal,c_float,c_double,c_bit,c_bool,c_char,c_varchar,"
                    + "c_text,c_mediumtext,c_binary,c_varbinary,c_blob,c_date,c_time,c_datetime,c_timestamp,"
                    + "c_year,c_enum,c_set,c_json"
                    + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
            )
        ) {
            insertRow(
                ps,
                1L,
                -5, 1234, 8388607, 123456, 9000000000L,
                200, 60000, 16000000, 4000000000L, new java.math.BigInteger("18000000000000000000"),
                new java.math.BigDecimal("12345.678901"), 1.5f, 3.1415926535d,
                new byte[] { (byte) 0xAA }, true,
                "abc", "hello世界", "text-value", "medium-中文",
                new byte[] { (byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF, 0, 0, 0, 0 },
                new byte[] { (byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE, 0x12, 0x34 },
                new byte[] { (byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE, 0, (byte) 0xFF },
                java.sql.Date.valueOf("2024-03-15"), "12:34:56.789",
                Timestamp.valueOf("2024-03-15 12:34:56.789"),
                Timestamp.valueOf("2024-03-15 12:34:56.789"),
                2024, "b", "x,z", "{\"a\":1,\"b\":\"中文\"}"
            );
            insertRow(
                ps,
                2L,
                0, 0, 0, 0, 0L,
                0, 0, 0, 0L, java.math.BigInteger.ZERO,
                java.math.BigDecimal.ZERO, 0f, 0d,
                new byte[] { 0 }, false,
                "", "row2", "", "",
                new byte[8], new byte[] { 0 }, new byte[0],
                java.sql.Date.valueOf("1970-01-02"), "00:00:00.000",
                Timestamp.valueOf("1970-01-01 00:00:00"),
                Timestamp.valueOf("1970-01-02 00:00:01"),
                1901, "a", "y", "{}"
            );
            insertRow(
                ps,
                3L,
                127, 32767, 8388607, 2147483647, Long.MAX_VALUE,
                255, 65535, 16777215, 4294967295L, new java.math.BigInteger("18446744073709551615"),
                new java.math.BigDecimal("999999999999.999999"), 123.456f, 1.7976931348623157d,
                new byte[] { (byte) 0xFF }, true,
                "MAX", "row3-max", "x", "y",
                hex("FFFFFFFFFFFFFFFF"), hex("FFFFFFFFFFFFFFFF"), hex("FFFFFFFF"),
                java.sql.Date.valueOf("9999-12-31"), "23:59:59.999",
                Timestamp.valueOf("9999-12-31 23:59:59.999"),
                Timestamp.valueOf("2038-01-19 03:14:07.999"),
                2155, "c", "x,y,z", "{\"nested\":{\"k\":[1,2,3]},\"flag\":true}"
            );
            insertRow(
                ps,
                4L,
                -128, -32768, -8388608, Integer.MIN_VALUE, Long.MIN_VALUE,
                1, 1, 1, 1L, java.math.BigInteger.ONE,
                new java.math.BigDecimal("-12345.678901"), -1.5f, -3.1415926535d,
                new byte[] { 1 }, false,
                "空", "row4-null", null, null,
                null, null, null,
                null, null, null, null,
                null, "a", "x", null
            );
        }
    }

    private void insertRow(
        PreparedStatement ps,
        long id,
        int tiny,
        int small,
        int medium,
        int intVal,
        long big,
        int utiny,
        int usmall,
        int umedium,
        long uint,
        java.math.BigInteger ubig,
        java.math.BigDecimal decimal,
        float floatVal,
        double doubleVal,
        byte[] bit,
        boolean bool,
        String charVal,
        String varchar,
        String text,
        String mediumText,
        byte[] binary,
        byte[] varbinary,
        byte[] blob,
        java.sql.Date date,
        String time,
        Timestamp datetime,
        Timestamp timestamp,
        Integer year,
        String enumVal,
        String setVal,
        String json
    ) throws Exception {
        ps.setLong(1, id);
        ps.setInt(2, tiny);
        ps.setInt(3, small);
        ps.setInt(4, medium);
        ps.setInt(5, intVal);
        ps.setLong(6, big);
        ps.setInt(7, utiny);
        ps.setInt(8, usmall);
        ps.setInt(9, umedium);
        ps.setLong(10, uint);
        ps.setBigDecimal(11, new java.math.BigDecimal(ubig));
        ps.setBigDecimal(12, decimal);
        ps.setFloat(13, floatVal);
        ps.setDouble(14, doubleVal);
        ps.setBytes(15, bit);
        ps.setBoolean(16, bool);
        ps.setString(17, charVal);
        ps.setString(18, varchar);
        ps.setString(19, text);
        ps.setString(20, mediumText);
        ps.setBytes(21, binary);
        ps.setBytes(22, varbinary);
        ps.setBytes(23, blob);
        ps.setDate(24, date);
        ps.setString(25, time);
        ps.setTimestamp(26, datetime);
        ps.setTimestamp(27, timestamp);
        if (year == null) {
            ps.setNull(28, java.sql.Types.INTEGER);
        } else {
            ps.setInt(28, year);
        }
        ps.setString(29, enumVal);
        ps.setString(30, setVal);
        ps.setString(31, json);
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
                    "type": "mysql",
                    "url": "%s",
                    "driver": "com.mysql.cj.jdbc.Driver",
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
                    "type": "mysql",
                    "url": "%s",
                    "driver": "com.mysql.cj.jdbc.Driver",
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
            SRC_URL, USER, PASSWORD, SRC_SCHEMA, SRC_SCHEMA, SRC_TABLE,
            DST_URL, USER, PASSWORD, DST_SCHEMA, DST_SCHEMA, DST_TABLE
        );
        new ETLFlowTask().runJob(job);
    }

    private CompareResult runDataCompare(Path tempDir) throws Exception {
        String instanceCode = "m2m-compare-" + System.currentTimeMillis();
        String runDir = "data-compare/m2m";
        String resultPath = runDir + "/diff_result_" + instanceCode + ".csv";
        String summaryPath = runDir + "/summary_" + instanceCode + ".csv";
        Files.createDirectories(tempDir.resolve("tenants/test/" + runDir));

        DataCompareTask task = new DataCompareTask();
        task.setTaskName("verify-m2m");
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
            Set.of("c_date", "c_datetime", "c_timestamp")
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

        DataSourceDTO source = dataSource("MYSQL", SRC_URL, SRC_SCHEMA);
        DataSourceDTO target = dataSource("MYSQL", DST_URL, DST_SCHEMA);
        DataCompareService service = new DataCompareService(null, null, null, null, null, null, null, null, null);
        String jobJson = service.buildJobJson(task, source, target, SRC_SCHEMA, DST_SCHEMA, compareSql, exportSql);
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

    private Map<String, List<String>> diffSchema() throws Exception {
        Map<String, List<String>> source = readColumns(SRC_SCHEMA, SRC_TABLE);
        Map<String, List<String>> target = readColumns(DST_SCHEMA, DST_TABLE);
        Map<String, List<String>> diff = new LinkedHashMap<>();
        for (String column : source.keySet()) {
            List<String> sourceValues = source.get(column);
            List<String> targetValues = target.get(column);
            if (targetValues == null || !sourceValues.equals(targetValues)) {
                diff.put(column, List.of(String.valueOf(sourceValues), String.valueOf(targetValues)));
            }
        }
        return diff;
    }

    private Map<String, List<String>> readColumns(String schema, String table) throws Exception {
        Map<String, List<String>> columns = new LinkedHashMap<>();
        try (
            Connection conn = DriverManager.getConnection(SERVER_URL, USER, PASSWORD);
            PreparedStatement ps = conn.prepareStatement(
                "SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, EXTRA, COLUMN_KEY, "
                    + "CHARACTER_SET_NAME, COLLATION_NAME, COLUMN_COMMENT "
                    + "FROM information_schema.columns WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? "
                    + "ORDER BY ORDINAL_POSITION"
            )
        ) {
            ps.setString(1, schema);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<String> values = new ArrayList<>();
                    for (int i = 1; i <= 9; i++) {
                        values.add(rs.getString(i));
                    }
                    columns.put(rs.getString(1).toLowerCase(), values);
                }
            }
        }
        return columns;
    }

    private void runEtl(String jobJson, String instanceCode) throws Exception {
        TaskInstance taskInstance = new TaskInstance();
        taskInstance.setJobCode("m2m-verify");
        taskInstance.setInstanceCode(instanceCode);
        taskInstance.setJobContext(jobJson);
        taskInstance.setType(TaskConstants.TASK_TYPE_ETL);

        TaskLogger logger = new TaskLogger("m2m-verify", instanceCode);
        try {
            new ETLFlowTask(taskInstance, logger).runJob(jobJson);
        } finally {
            logger.closeLogFile();
        }
    }

    private static DataSourceDTO dataSource(String type, String url, String schema) {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setType(type);
        dto.setUrl(url);
        dto.setUsername(USER);
        dto.setPassword(PASSWORD);
        dto.setSchemaName(schema);
        dto.setHostname("127.0.0.1");
        return dto;
    }

    private static byte[] hex(String value) {
        int length = value.length();
        byte[] bytes = new byte[length / 2];
        for (int i = 0; i < length; i += 2) {
            bytes[i / 2] = (byte) Integer.parseInt(value.substring(i, i + 2), 16);
        }
        return bytes;
    }

    private static boolean canConnect(String url) {
        try (Connection ignored = DriverManager.getConnection(url, USER, PASSWORD)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void execute(String url, String sql) throws Exception {
        try (Connection conn = DriverManager.getConnection(url, USER, PASSWORD); Statement st = conn.createStatement()) {
            st.execute(sql);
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
