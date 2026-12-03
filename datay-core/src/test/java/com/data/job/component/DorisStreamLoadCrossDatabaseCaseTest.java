package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * DorisStreamLoad 跨库同步验证：MySQL / Oracle / PostgreSQL → Doris。
 *
 * <p>重点覆盖表名、字段名大小写：</p>
 * <ul>
 *   <li>MySQL 小写字段、MySQL 带引号大写字段；</li>
 *   <li>Oracle 未加引号的大写表名/字段名；</li>
 *   <li>PostgreSQL 小写字段、带引号的大写字段；</li>
 *   <li>目标表自动创建与目标表已存在（Doris 目标是大小写敏感对象名）；</li>
 *   <li>配置的目标表名为大写时，自动建表后仍能正确回读元数据并写入。</li>
 * </ul>
 *
 * <p>本地环境不可用时自动跳过。</p>
 */
public class DorisStreamLoadCrossDatabaseCaseTest {

    private static final String MYSQL_URL = System.getProperty(
        "mysql.url",
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
    );
    private static final String MYSQL_USER = System.getProperty("mysql.user", "root");
    private static final String MYSQL_PASSWORD = System.getProperty("mysql.password", "1234qwer");
    private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";
    private static final String MYSQL_SCHEMA = "test";

    private static final String PG_URL = System.getProperty("pg.url", "jdbc:postgresql://127.0.0.1:5432/testdb");
    private static final String PG_USER = System.getProperty("pg.user", "admin");
    private static final String PG_PASSWORD = System.getProperty("pg.password", "123456");
    private static final String PG_DRIVER = "org.postgresql.Driver";
    private static final String PG_SCHEMA = "public";

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String ORACLE_DRIVER = "oracle.jdbc.OracleDriver";
    private static final String ORACLE_SCHEMA = "DATAY";

    private static final String DORIS_HOST = System.getProperty("doris.host", "127.0.0.1");
    private static final String DORIS_PORT = System.getProperty("doris.port", "9030");
    private static final String DORIS_USER = System.getProperty("doris.user", "root");
    private static final String DORIS_PASSWORD = System.getProperty("doris.password", "");
    private static final String DORIS_DRIVER = "com.mysql.cj.jdbc.Driver";
    private static final String DORIS_SCHEMA = System.getProperty("doris.schema", "datay_doris_sld_case");
    private static final String DORIS_FE_ENDPOINT = System.getProperty("doris.feEndpoint", "http://127.0.0.1:8030");
    private static final String DORIS_QUERY =
        "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8";
    private static final String DORIS_ADMIN_URL =
        "jdbc:mysql://" + DORIS_HOST + ":" + DORIS_PORT + "/" + DORIS_QUERY;
    private static final String DORIS_URL =
        "jdbc:mysql://" + DORIS_HOST + ":" + DORIS_PORT + "/" + DORIS_SCHEMA + DORIS_QUERY;

    private static final String MYSQL_SOURCE = "dsc_mysql_src";
    private static final String MYSQL_UPPER_COLUMN_SOURCE = "dsc_mysql_upper_src";
    private static final String MYSQL_MIXED_SOURCE = "DscMysqlMixed";
    private static final String ORACLE_SOURCE = "DSC_ORACLE_SRC";
    private static final String ORACLE_MIXED_SOURCE = "DscOracleMixed";
    private static final String PG_SOURCE = "dsc_pg_src";
    private static final String PG_UPPER_COLUMN_SOURCE = "dsc_pg_upper_src";
    private static final String PG_MIXED_SOURCE = "DscPgMixed";

    private static final String MYSQL_AUTO_TARGET = "dsc_mysql_auto_tgt";
    private static final String MYSQL_EXIST_TARGET = "DSC_MYSQL_EXIST_TGT";
    private static final String MYSQL_UPPER_COLUMN_TARGET = "dsc_mysql_upper_cols_tgt";
    private static final String MYSQL_MIXED_AUTO_TARGET = "DscMysqlMixedTgt";
    private static final String MYSQL_MIXED_EXIST_TARGET = "DscMysqlExistTgt";
    private static final String ORACLE_AUTO_TARGET = "dsc_oracle_auto_tgt";
    private static final String ORACLE_UPPER_CONFIG_TARGET = "DSC_ORACLE_UPPER_CFG_TGT";
    private static final String ORACLE_EXIST_TARGET = "DSC_ORACLE_EXIST_TGT";
    private static final String ORACLE_MIXED_AUTO_TARGET = "DscOracleMixedTgt";
    private static final String ORACLE_MIXED_EXIST_TARGET = "DscOracleExistTgt";
    private static final String PG_AUTO_TARGET = "dsc_pg_auto_tgt";
    private static final String PG_UPPER_CONFIG_TARGET = "DSC_PG_UPPER_CFG_TGT";
    private static final String PG_EXIST_TARGET = "DSC_PG_EXIST_TGT";
    private static final String PG_UPPER_COLUMN_TARGET = "dsc_pg_upper_cols_tgt";
    private static final String PG_MIXED_AUTO_TARGET = "DscPgMixedTgt";
    private static final String PG_MIXED_EXIST_TARGET = "DscPgExistTgt";
    private static final String PG_CASE_MISMATCH_TARGET = "DscPgCaseTgt";
    private static final String PG_CASE_MISMATCH_ACTUAL = "DSCPGCASETGT";

    @BeforeEach
    public void checkDatabases() throws SQLException {
        assumeTrue(canConnect(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD), "本地 MySQL 不可用，跳过");
        assumeTrue(canConnect(PG_URL, PG_USER, PG_PASSWORD), "本地 PostgreSQL 不可用，跳过");
        assumeTrue(canConnect(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD), "本地 Oracle 不可用，跳过");
        assumeTrue(canConnect(DORIS_ADMIN_URL, DORIS_USER, DORIS_PASSWORD), "本地 Doris 不可用，跳过");

        execute(DORIS_ADMIN_URL, DORIS_USER, DORIS_PASSWORD, "CREATE DATABASE IF NOT EXISTS " + DORIS_SCHEMA);
        dropDorisTables();
    }

    @AfterEach
    public void tearDown() {
        try {
            dropMysqlTables();
        } catch (Exception ignored) {
            // 清理失败不影响验证结果
        }
        try {
            dropPgTables();
        } catch (Exception ignored) {
            // 清理失败不影响验证结果
        }
        try {
            dropOracleTable(ORACLE_SOURCE);
        } catch (Exception ignored) {
            // 表可能不存在
        }
        try {
            dropOracleTableQuoted(ORACLE_MIXED_SOURCE);
        } catch (Exception ignored) {
            // 表可能不存在
        }
        try {
            dropDorisTables();
        } catch (Exception ignored) {
            // 清理失败不影响验证结果
        }
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        DBUtils.closePool(PG_URL, PG_USER);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
        DBUtils.closePool(DORIS_ADMIN_URL, DORIS_USER);
        DBUtils.closePool(DORIS_URL, DORIS_USER);
    }

    @Test
    @Timeout(180000)
    public void mysqlToDorisAutoCreateAndExistingUppercaseTable() throws Exception {
        prepareMysqlSource(MYSQL_SOURCE, false);

        // 自动建表：目标表名配置为小写
        runJob(dorisJob(
            mysqlSource(MYSQL_SOURCE),
            MYSQL_AUTO_TARGET
        ));
        verifyDorisRows(MYSQL_AUTO_TARGET);
        verifyDorisIdentifiersLowerCase(MYSQL_AUTO_TARGET);

        // 已存在表：Doris 中显式创建大写表名+大写字段，配置同名大写表名
        execute(
            DORIS_URL,
            DORIS_USER,
            DORIS_PASSWORD,
            "CREATE TABLE " + DORIS_SCHEMA + "." + MYSQL_EXIST_TARGET
                + " (`ID` BIGINT, `USER_NAME` VARCHAR(50), `AMOUNT` DECIMAL(10,2))"
                + " UNIQUE KEY(`ID`) DISTRIBUTED BY HASH(`ID`) BUCKETS 1 PROPERTIES('replication_num'='1')"
        );
        runJob(dorisJob(mysqlSource(MYSQL_SOURCE), MYSQL_EXIST_TARGET));
        verifyDorisRows(MYSQL_EXIST_TARGET);
    }

    @Test
    @Timeout(180000)
    public void mysqlUppercaseColumnsToDorisAutoCreate() throws Exception {
        prepareMysqlSource(MYSQL_UPPER_COLUMN_SOURCE, true);

        runJob(dorisJob(mysqlSource(MYSQL_UPPER_COLUMN_SOURCE), MYSQL_UPPER_COLUMN_TARGET));

        verifyDorisRows(MYSQL_UPPER_COLUMN_TARGET);
        verifyDorisIdentifiersLowerCase(MYSQL_UPPER_COLUMN_TARGET);

        // 目标表已存在（小写字段）时再次执行，仍应按字段名忽略大小写写入
        runJob(dorisJob(mysqlSource(MYSQL_UPPER_COLUMN_SOURCE), MYSQL_UPPER_COLUMN_TARGET));
        verifyDorisRows(MYSQL_UPPER_COLUMN_TARGET);
    }

    @Test
    @Timeout(180000)
    public void oracleToDorisAutoCreateAndExistingUppercaseTable() throws Exception {
        prepareOracleSource();

        // 自动建表：目标表名配置为小写
        runJob(dorisJob(oracleSource(ORACLE_SOURCE), ORACLE_AUTO_TARGET));
        verifyDorisRows(ORACLE_AUTO_TARGET);
        verifyDorisIdentifiersLowerCase(ORACLE_AUTO_TARGET);

        // 自动建表：目标表名配置为大写，Doris 默认 DDL 会落为小写，写入仍应成功
        runJob(dorisJob(oracleSource(ORACLE_SOURCE), ORACLE_UPPER_CONFIG_TARGET));
        verifyDorisRows(ORACLE_UPPER_CONFIG_TARGET.toLowerCase(Locale.ROOT));
        verifyDorisIdentifiersLowerCase(ORACLE_UPPER_CONFIG_TARGET.toLowerCase(Locale.ROOT));

        // 再次执行：已存在的小写表必须被复用，不能再次按大写名误建/报 unknown table
        runJob(dorisJob(oracleSource(ORACLE_SOURCE), ORACLE_UPPER_CONFIG_TARGET));
        verifyDorisRows(ORACLE_UPPER_CONFIG_TARGET.toLowerCase(Locale.ROOT));

        // 已存在表：Doris 中显式创建大写表名+大写字段，配置同名大写表名
        execute(
            DORIS_URL,
            DORIS_USER,
            DORIS_PASSWORD,
            "CREATE TABLE " + DORIS_SCHEMA + "." + ORACLE_EXIST_TARGET
                + " (`ID` BIGINT, `USER_NAME` VARCHAR(50), `AMOUNT` DECIMAL(10,2))"
                + " UNIQUE KEY(`ID`) DISTRIBUTED BY HASH(`ID`) BUCKETS 1 PROPERTIES('replication_num'='1')"
        );
        runJob(dorisJob(oracleSource(ORACLE_SOURCE), ORACLE_EXIST_TARGET));
        verifyDorisRows(ORACLE_EXIST_TARGET);
    }

    @Test
    @Timeout(180000)
    public void oracleUppercaseSourceTableNameFromFlowFileIsNormalized() throws Exception {
        prepareOracleSource();

        // 不配置目标表名，DorisStreamLoad 使用上游 FlowFile 的表名（Oracle 为大写）
        runJob(dorisJob(oracleSource(ORACLE_SOURCE), null));

        String target = ORACLE_SOURCE.toLowerCase(Locale.ROOT);
        verifyDorisRows(target);
        verifyDorisIdentifiersLowerCase(target);
    }

    @Test
    @Timeout(180000)
    public void postgresToDorisAutoCreateAndExistingUppercaseTable() throws Exception {
        preparePostgresSource(PG_SOURCE, false);

        // 自动建表：目标表名配置为小写
        runJob(dorisJob(pgSource(PG_SOURCE), PG_AUTO_TARGET));
        verifyDorisRows(PG_AUTO_TARGET);
        verifyDorisIdentifiersLowerCase(PG_AUTO_TARGET);

        // 自动建表：目标表名配置为大写，Doris 默认 DDL 会落为小写，写入仍应成功
        runJob(dorisJob(pgSource(PG_SOURCE), PG_UPPER_CONFIG_TARGET));
        verifyDorisRows(PG_UPPER_CONFIG_TARGET.toLowerCase(Locale.ROOT));
        verifyDorisIdentifiersLowerCase(PG_UPPER_CONFIG_TARGET.toLowerCase(Locale.ROOT));

        // 已存在表：Doris 中显式创建大写表名+大写字段，配置同名大写表名
        execute(
            DORIS_URL,
            DORIS_USER,
            DORIS_PASSWORD,
            "CREATE TABLE " + DORIS_SCHEMA + "." + PG_EXIST_TARGET
                + " (`ID` BIGINT, `USER_NAME` VARCHAR(50), `AMOUNT` DECIMAL(10,2))"
                + " UNIQUE KEY(`ID`) DISTRIBUTED BY HASH(`ID`) BUCKETS 1 PROPERTIES('replication_num'='1')"
        );
        runJob(dorisJob(pgSource(PG_SOURCE), PG_EXIST_TARGET));
        verifyDorisRows(PG_EXIST_TARGET);
    }

    @Test
    @Timeout(180000)
    public void postgresUppercaseColumnsToDorisAutoCreate() throws Exception {
        preparePostgresSource(PG_UPPER_COLUMN_SOURCE, true);

        runJob(dorisJob(pgSource(PG_UPPER_COLUMN_SOURCE), PG_UPPER_COLUMN_TARGET));

        verifyDorisRows(PG_UPPER_COLUMN_TARGET);
        verifyDorisIdentifiersLowerCase(PG_UPPER_COLUMN_TARGET);

        // 目标表已存在（小写字段）时再次执行，仍应按字段名忽略大小写写入
        runJob(dorisJob(pgSource(PG_UPPER_COLUMN_SOURCE), PG_UPPER_COLUMN_TARGET));
        verifyDorisRows(PG_UPPER_COLUMN_TARGET);
    }

    @Test
    @Timeout(180000)
    public void mysqlMixedCaseToDorisAutoCreateAndExistingMixedCaseTable() throws Exception {
        prepareMysqlMixedSource();

        // 自动建表：配置混合大小写表名，Doris 默认落为小写
        runJob(dorisJob(mysqlSource(MYSQL_MIXED_SOURCE), MYSQL_MIXED_AUTO_TARGET));
        String autoTarget = MYSQL_MIXED_AUTO_TARGET.toLowerCase(Locale.ROOT);
        verifyDorisRowsPositional(autoTarget);
        verifyDorisIdentifiersLowerCase(autoTarget);

        // 已存在表：Doris 中显式创建混合大小写表名/字段，配置同名混合大小写
        createDorisMixedCaseTable(MYSQL_MIXED_EXIST_TARGET);
        runJob(dorisJob(mysqlSource(MYSQL_MIXED_SOURCE), MYSQL_MIXED_EXIST_TARGET));
        verifyDorisRowsPositional(MYSQL_MIXED_EXIST_TARGET);
        verifyDorisIdentifiersExactly(MYSQL_MIXED_EXIST_TARGET, "Id", "UserName", "Amount");
    }

    @Test
    @Timeout(180000)
    public void oracleMixedCaseToDorisAutoCreateAndExistingMixedCaseTable() throws Exception {
        prepareOracleMixedSource();

        // 自动建表：Oracle 引号混合大小写表/字段 -> Doris 小写
        runJob(dorisJob(oracleSource(ORACLE_MIXED_SOURCE), ORACLE_MIXED_AUTO_TARGET));
        String autoTarget = ORACLE_MIXED_AUTO_TARGET.toLowerCase(Locale.ROOT);
        verifyDorisRowsPositional(autoTarget);
        verifyDorisIdentifiersLowerCase(autoTarget);

        // 已存在表：混合大小写表名/字段
        createDorisMixedCaseTable(ORACLE_MIXED_EXIST_TARGET);
        runJob(dorisJob(oracleSource(ORACLE_MIXED_SOURCE), ORACLE_MIXED_EXIST_TARGET));
        verifyDorisRowsPositional(ORACLE_MIXED_EXIST_TARGET);
        verifyDorisIdentifiersExactly(ORACLE_MIXED_EXIST_TARGET, "Id", "UserName", "Amount");
    }

    @Test
    @Timeout(180000)
    public void postgresMixedCaseToDorisAutoCreateAndExistingMixedCaseTable() throws Exception {
        preparePostgresMixedSource();

        // 自动建表：PostgreSQL 引号混合大小写表/字段 -> Doris 小写
        runJob(dorisJob(pgSource(PG_MIXED_SOURCE), PG_MIXED_AUTO_TARGET));
        String autoTarget = PG_MIXED_AUTO_TARGET.toLowerCase(Locale.ROOT);
        verifyDorisRowsPositional(autoTarget);
        verifyDorisIdentifiersLowerCase(autoTarget);

        // 已存在表：混合大小写表名/字段
        createDorisMixedCaseTable(PG_MIXED_EXIST_TARGET);
        runJob(dorisJob(pgSource(PG_MIXED_SOURCE), PG_MIXED_EXIST_TARGET));
        verifyDorisRowsPositional(PG_MIXED_EXIST_TARGET);
        verifyDorisIdentifiersExactly(PG_MIXED_EXIST_TARGET, "Id", "UserName", "Amount");
    }

    @Test
    @Timeout(180000)
    public void mixedCaseConfigReusesExistingTableWithDifferentCase() throws Exception {
        preparePostgresMixedSource();

        // 已存在表使用全大写，配置使用混合大小写：应按忽略大小写复用真实表，不能重复建表
        execute(
            DORIS_URL,
            DORIS_USER,
            DORIS_PASSWORD,
            "CREATE TABLE " + DORIS_SCHEMA + ".`" + PG_CASE_MISMATCH_ACTUAL + "`"
                + " (`ID` BIGINT, `USERNAME` VARCHAR(50), `AMOUNT` DECIMAL(10,2))"
                + " UNIQUE KEY(`ID`) DISTRIBUTED BY HASH(`ID`) BUCKETS 1 PROPERTIES('replication_num'='1')"
        );
        runJob(dorisJob(pgSource(PG_MIXED_SOURCE), PG_CASE_MISMATCH_TARGET));
        verifyDorisRowsPositional(PG_CASE_MISMATCH_ACTUAL);

        // 不应额外创建一张小写表
        try (
            Connection conn = DriverManager.getConnection(DORIS_ADMIN_URL, DORIS_USER, DORIS_PASSWORD);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "select count(*) from information_schema.tables where TABLE_SCHEMA = '" + DORIS_SCHEMA
                    + "' and TABLE_NAME = '" + PG_CASE_MISMATCH_ACTUAL.toLowerCase(Locale.ROOT) + "'"
            )
        ) {
            assertTrue(rs.next());
            assertEquals(0, rs.getInt(1), "不应额外创建小写重复表");
        }
    }

    private void prepareMysqlSource(String table, boolean uppercaseColumns) throws SQLException {
        String id = uppercaseColumns ? "`ID`" : "`id`";
        String userName = uppercaseColumns ? "`USER_NAME`" : "`user_name`";
        String amount = uppercaseColumns ? "`AMOUNT`" : "`amount`";
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + table);
        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "CREATE TABLE test." + table + " (" + id + " BIGINT PRIMARY KEY, " + userName
                + " VARCHAR(50), " + amount + " DECIMAL(10,2))"
        );
        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "INSERT INTO test." + table + " (" + id + ", " + userName + ", " + amount + ") VALUES "
                + "(1, 'alice', 12.34), (2, 'bob', 56.78)"
        );
    }

    private void prepareOracleSource() throws SQLException {
        dropOracleTable(ORACLE_SOURCE);
        execute(
            ORACLE_URL,
            ORACLE_USER,
            ORACLE_PASSWORD,
            "CREATE TABLE " + ORACLE_SCHEMA + "." + ORACLE_SOURCE
                + " (ID NUMBER(19) PRIMARY KEY, USER_NAME VARCHAR2(50), AMOUNT NUMBER(10,2))"
        );
        execute(
            ORACLE_URL,
            ORACLE_USER,
            ORACLE_PASSWORD,
            "INSERT INTO " + ORACLE_SCHEMA + "." + ORACLE_SOURCE + " (ID, USER_NAME, AMOUNT) VALUES "
                + "(1, 'alice', 12.34)"
        );
        execute(
            ORACLE_URL,
            ORACLE_USER,
            ORACLE_PASSWORD,
            "INSERT INTO " + ORACLE_SCHEMA + "." + ORACLE_SOURCE + " (ID, USER_NAME, AMOUNT) VALUES "
                + "(2, 'bob', 56.78)"
        );
    }

    private void preparePostgresSource(String table, boolean uppercaseColumns) throws SQLException {
        String id = uppercaseColumns ? "\"ID\"" : "id";
        String userName = uppercaseColumns ? "\"USER_NAME\"" : "user_name";
        String amount = uppercaseColumns ? "\"AMOUNT\"" : "amount";
        execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS public." + table);
        execute(
            PG_URL,
            PG_USER,
            PG_PASSWORD,
            "CREATE TABLE public." + table + " (" + id + " BIGINT PRIMARY KEY, " + userName
                + " VARCHAR(50), " + amount + " NUMERIC(10,2))"
        );
        execute(
            PG_URL,
            PG_USER,
            PG_PASSWORD,
            "INSERT INTO public." + table + " (" + id + ", " + userName + ", " + amount + ") VALUES "
                + "(1, 'alice', 12.34), (2, 'bob', 56.78)"
        );
    }

    private void prepareMysqlMixedSource() throws SQLException {
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test.`" + MYSQL_MIXED_SOURCE + "`");
        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "CREATE TABLE test.`" + MYSQL_MIXED_SOURCE + "`"
                + " (`Id` BIGINT PRIMARY KEY, `UserName` VARCHAR(50), `Amount` DECIMAL(10,2))"
        );
        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "INSERT INTO test.`" + MYSQL_MIXED_SOURCE + "` (`Id`, `UserName`, `Amount`) VALUES "
                + "(1, 'alice', 12.34), (2, 'bob', 56.78)"
        );
    }

    private void prepareOracleMixedSource() throws SQLException {
        dropOracleTableQuoted(ORACLE_MIXED_SOURCE);
        execute(
            ORACLE_URL,
            ORACLE_USER,
            ORACLE_PASSWORD,
            "CREATE TABLE " + ORACLE_SCHEMA + ".\"" + ORACLE_MIXED_SOURCE + "\""
                + " (\"Id\" NUMBER(19) PRIMARY KEY, \"UserName\" VARCHAR2(50), \"Amount\" NUMBER(10,2))"
        );
        execute(
            ORACLE_URL,
            ORACLE_USER,
            ORACLE_PASSWORD,
            "INSERT INTO " + ORACLE_SCHEMA + ".\"" + ORACLE_MIXED_SOURCE
                + "\" (\"Id\", \"UserName\", \"Amount\") VALUES (1, 'alice', 12.34)"
        );
        execute(
            ORACLE_URL,
            ORACLE_USER,
            ORACLE_PASSWORD,
            "INSERT INTO " + ORACLE_SCHEMA + ".\"" + ORACLE_MIXED_SOURCE
                + "\" (\"Id\", \"UserName\", \"Amount\") VALUES (2, 'bob', 56.78)"
        );
    }

    private void preparePostgresMixedSource() throws SQLException {
        execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS public.\"" + PG_MIXED_SOURCE + "\"");
        execute(
            PG_URL,
            PG_USER,
            PG_PASSWORD,
            "CREATE TABLE public.\"" + PG_MIXED_SOURCE + "\""
                + " (\"Id\" BIGINT PRIMARY KEY, \"UserName\" VARCHAR(50), \"Amount\" NUMERIC(10,2))"
        );
        execute(
            PG_URL,
            PG_USER,
            PG_PASSWORD,
            "INSERT INTO public.\"" + PG_MIXED_SOURCE + "\" (\"Id\", \"UserName\", \"Amount\") VALUES "
                + "(1, 'alice', 12.34), (2, 'bob', 56.78)"
        );
    }

    private void createDorisMixedCaseTable(String table) throws SQLException {
        execute(
            DORIS_URL,
            DORIS_USER,
            DORIS_PASSWORD,
            "CREATE TABLE " + DORIS_SCHEMA + ".`" + table + "`"
                + " (`Id` BIGINT, `UserName` VARCHAR(50), `Amount` DECIMAL(10,2))"
                + " UNIQUE KEY(`Id`) DISTRIBUTED BY HASH(`Id`) BUCKETS 1 PROPERTIES('replication_num'='1')"
        );
    }

    private void verifyDorisRows(String table) throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(DORIS_URL, DORIS_USER, DORIS_PASSWORD);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT id, user_name, amount FROM " + DORIS_SCHEMA + "." + table + " ORDER BY id"
            )
        ) {
            assertTrue(rs.next(), "Doris 目标表应有数据: " + table);
            assertEquals(1L, rs.getLong(1));
            assertEquals("alice", rs.getString(2));
            assertEquals(0, new BigDecimal("12.34").compareTo(rs.getBigDecimal(3)));
            assertTrue(rs.next(), "Doris 目标表应有第二行数据: " + table);
            assertEquals(2L, rs.getLong(1));
            assertEquals("bob", rs.getString(2));
            assertEquals(0, new BigDecimal("56.78").compareTo(rs.getBigDecimal(3)));
            assertFalse(rs.next(), "Doris 目标表应只有两行数据: " + table);
        }
    }

    private void verifyDorisRowsPositional(String table) throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(DORIS_URL, DORIS_USER, DORIS_PASSWORD);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT * FROM " + DORIS_SCHEMA + ".`" + table + "` ORDER BY 1"
            )
        ) {
            assertTrue(rs.next(), "Doris 目标表应有数据: " + table);
            assertEquals(1L, rs.getLong(1));
            assertEquals("alice", rs.getString(2));
            assertEquals(0, new BigDecimal("12.34").compareTo(rs.getBigDecimal(3)));
            assertTrue(rs.next(), "Doris 目标表应有第二行数据: " + table);
            assertEquals(2L, rs.getLong(1));
            assertEquals("bob", rs.getString(2));
            assertEquals(0, new BigDecimal("56.78").compareTo(rs.getBigDecimal(3)));
            assertFalse(rs.next(), "Doris 目标表应只有两行数据: " + table);
        }
    }

    private void verifyDorisIdentifiersExactly(String table, String... expectedColumns) throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(DORIS_ADMIN_URL, DORIS_USER, DORIS_PASSWORD);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "select COLUMN_NAME from information_schema.columns where TABLE_SCHEMA = '" + DORIS_SCHEMA
                    + "' and TABLE_NAME = '" + table + "' order by ORDINAL_POSITION"
            )
        ) {
            for (String expected : expectedColumns) {
                assertTrue(rs.next(), "Doris 目标表缺少字段: " + table + "." + expected);
                assertEquals(expected, rs.getString(1), "Doris 字段名大小写应与实际建表一致: " + table);
            }
            assertFalse(rs.next(), "Doris 目标表字段数量与预期不一致: " + table);
        }
    }

    private void verifyDorisIdentifiersLowerCase(String table) throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(DORIS_ADMIN_URL, DORIS_USER, DORIS_PASSWORD);
            Statement statement = conn.createStatement()
        ) {
            try (ResultSet rs = statement.executeQuery(
                "select count(*) from information_schema.tables where TABLE_SCHEMA = '" + DORIS_SCHEMA
                    + "' and TABLE_NAME = '" + table + "'"
            )) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1), "Doris 目标表应存在且使用小写表名: " + table);
            }

            try (ResultSet rs = statement.executeQuery(
                "select COLUMN_NAME from information_schema.columns where TABLE_SCHEMA = '" + DORIS_SCHEMA
                    + "' and TABLE_NAME = '" + table + "' order by ORDINAL_POSITION"
            )) {
                assertTrue(rs.next(), "Doris 目标表应有字段: " + table);
                int count = 0;
                do {
                    String columnName = rs.getString(1);
                    assertEquals(
                        columnName.toLowerCase(Locale.ROOT),
                        columnName,
                        "Doris 自动建表字段名应为小写: " + columnName
                    );
                    count++;
                } while (rs.next());
                assertEquals(3, count, "Doris 目标表字段数量应为 3");
            }
        }
    }

    private void runJob(String job) throws Exception {
        new ETLFlowTask().runJob(job);
    }

    private String mysqlSource(String table) {
        return source("mysql", MYSQL_URL, MYSQL_DRIVER, MYSQL_USER, MYSQL_PASSWORD, MYSQL_SCHEMA, table);
    }

    private String oracleSource(String table) {
        return source("oracle", ORACLE_URL, ORACLE_DRIVER, ORACLE_USER, ORACLE_PASSWORD, ORACLE_SCHEMA, table);
    }

    private String pgSource(String table) {
        return source("postgresql", PG_URL, PG_DRIVER, PG_USER, PG_PASSWORD, PG_SCHEMA, table);
    }

    /**
     * 源端配置片段。为了便于测试模板拼接，返回 JSON 中的 sourceId/schema/table 三行。
     */
    private String source(String type, String url, String driver, String user, String password,
                          String schema, String table) {
        return """
                  "sourceId": {
                    "type": "%s",
                    "url": "%s",
                    "driver": "%s",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s"
                  },
                  "schema": "%s",
                  "table": "%s"
            """.formatted(type, url, driver, user, password, schema, schema, table);
    }

    private String dorisJob(String sourceConfig, String targetTable) {
        String tableLine = targetTable == null ? "" : "                  \"table\": \"" + targetTable + "\",\n";
        return """
            {
              "units": [
                {
                  ".id": "StreamJdbcInput",
                  ".name": "StreamJdbcInput",
                  %s
                },
                {
                  ".id": "DorisStreamLoad",
                  ".name": "DorisStreamLoad",
                  "sourceId": {
                    "type": "doris",
                    "url": "%s",
                    "driver": "%s",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s",
                    "hostname": "%s",
                    "port": "%s",
                    "extraParams": { "fe_endpoint": "%s" }
                  },
                  "schema": "%s",
            %s                  "model": "insert"
                }
              ],
              "connections": [
                { "sourceId": "StreamJdbcInput", "targetId": "DorisStreamLoad", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            sourceConfig,
            DORIS_URL,
            DORIS_DRIVER,
            DORIS_USER,
            DORIS_PASSWORD,
            DORIS_SCHEMA,
            DORIS_HOST,
            DORIS_PORT,
            DORIS_FE_ENDPOINT,
            DORIS_SCHEMA,
            tableLine
        );
    }

    private boolean canConnect(String url, String user, String password) {
        try (Connection ignored = DriverManager.getConnection(url, user, password)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void dropMysqlTables() throws SQLException {
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + MYSQL_SOURCE);
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + MYSQL_UPPER_COLUMN_SOURCE);
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test.`" + MYSQL_MIXED_SOURCE + "`");
    }

    private void dropPgTables() throws SQLException {
        execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS public." + PG_SOURCE);
        execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS public." + PG_UPPER_COLUMN_SOURCE);
        execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS public.\"" + PG_MIXED_SOURCE + "\"");
    }

    private void dropOracleTable(String table) {
        try {
            execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, "DROP TABLE " + ORACLE_SCHEMA + "." + table);
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }

    private void dropOracleTableQuoted(String table) {
        try {
            execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, "DROP TABLE " + ORACLE_SCHEMA + ".\"" + table + "\"");
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }

    private void dropDorisTables() {
        String[] tables = {
            MYSQL_AUTO_TARGET,
            MYSQL_EXIST_TARGET,
            MYSQL_UPPER_COLUMN_TARGET,
            MYSQL_MIXED_AUTO_TARGET,
            MYSQL_MIXED_AUTO_TARGET.toLowerCase(Locale.ROOT),
            MYSQL_MIXED_EXIST_TARGET,
            ORACLE_AUTO_TARGET,
            ORACLE_UPPER_CONFIG_TARGET,
            ORACLE_UPPER_CONFIG_TARGET.toLowerCase(Locale.ROOT),
            ORACLE_EXIST_TARGET,
            ORACLE_MIXED_AUTO_TARGET,
            ORACLE_MIXED_AUTO_TARGET.toLowerCase(Locale.ROOT),
            ORACLE_MIXED_EXIST_TARGET,
            ORACLE_SOURCE.toLowerCase(Locale.ROOT),
            PG_AUTO_TARGET,
            PG_UPPER_CONFIG_TARGET,
            PG_UPPER_CONFIG_TARGET.toLowerCase(Locale.ROOT),
            PG_EXIST_TARGET,
            PG_UPPER_COLUMN_TARGET,
            PG_MIXED_AUTO_TARGET,
            PG_MIXED_AUTO_TARGET.toLowerCase(Locale.ROOT),
            PG_MIXED_EXIST_TARGET,
            PG_CASE_MISMATCH_TARGET,
            PG_CASE_MISMATCH_ACTUAL,
        };
        for (String table : tables) {
            try {
                execute(
                    DORIS_URL,
                    DORIS_USER,
                    DORIS_PASSWORD,
                    "DROP TABLE IF EXISTS " + DORIS_SCHEMA + ".`" + table + "`"
                );
            } catch (Exception ignored) {
                // ignore
            }
        }
    }

    private void execute(String url, String user, String password, String sql) throws SQLException {
        try (Connection conn = DriverManager.getConnection(url, user, password); Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }
}
