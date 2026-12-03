package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.job.ETLFlowTask;
import com.data.metadata.IdentifierCaseStrategy;
import com.data.metadata.util.DBUtils;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 数据迁移任务命名策略（SOURCE/UPPER/LOWER）真实跨库验证。
 *
 * <p>跨库覆盖 MySQL→Oracle、MySQL→PostgreSQL、MySQL→Doris、MySQL→DuckLake、
 * Oracle→MySQL、Oracle→Doris、Oracle→DuckLake、PostgreSQL→DM；
 * 同类型覆盖 MySQL→MySQL、PostgreSQL→PostgreSQL、Oracle→Oracle、DM→DM、SQL Server→SQL Server。
 * 每个组合都使用混合大小写的表名/字段名，并分别验证自动建表后的实际标识符、
 * 数据内容以及重复执行时的幂等性。</p>
 *
 * <p>测试依赖本地真实数据库，可通过 {@code -Dtest=...} 单独执行。</p>
 */
public class DataSyncNamingStrategyIntegrationTest {

    private static final Db MYSQL = new Db(
        "mysql",
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
        "com.mysql.cj.jdbc.Driver",
        "root",
        "1234qwer",
        "test"
    );
    private static final Db POSTGRESQL = new Db(
        "postgresql",
        "jdbc:postgresql://127.0.0.1:5432/testdb",
        "org.postgresql.Driver",
        "admin",
        "123456",
        "public"
    );
    private static final Db ORACLE = new Db(
        "oracle",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1",
        "oracle.jdbc.OracleDriver",
        "datay",
        "datay123",
        "DATAY"
    );
    /** 仅用于同表名验证：在 Oracle 中创建独立目标 schema，避免源/目标同 schema 同名冲突。 */
    private static final Db ORACLE_SYSTEM = new Db(
        "oracle",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1",
        "oracle.jdbc.OracleDriver",
        "system",
        "oracle",
        "SYSTEM"
    );
    private static final String ORACLE_SAME_NAME_TARGET_USER = "NS_SAME_TARGET";
    private static final String ORACLE_SAME_NAME_TARGET_PASSWORD = "NsSameTarget123";
    private static final Db DM = new Db(
        "dm",
        "jdbc:dm://127.0.0.1:5236",
        "dm.jdbc.driver.DmDriver",
        "DATAY",
        "Datay123456",
        "DATAY"
    );
    /** 仅用于同表名验证：在达梦中创建独立目标用户/schema，避免源/目标同 schema 同名冲突。 */
    private static final String DM_SAME_NAME_TARGET_USER = "NS_SAME_TARGET_DM";
    private static final String DM_SAME_NAME_TARGET_PASSWORD = "NsSameTarget123";
    private static final Db SQLSERVER = new Db(
        "sqlserver",
        "jdbc:sqlserver://127.0.0.1:14333;databaseName=datay_cdc;encrypt=false;trustServerCertificate=true",
        "com.microsoft.sqlserver.jdbc.SQLServerDriver",
        "datay",
        "Datay123456!",
        "ns_src"
    );
    private static final Db SQLSERVER_TARGET = new Db(
        SQLSERVER.type(),
        SQLSERVER.url(),
        SQLSERVER.driver(),
        SQLSERVER.user(),
        SQLSERVER.password(),
        "ns_target"
    );
    private static final Db DORIS = new Db(
        "doris",
        "jdbc:mysql://127.0.0.1:9030/?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8",
        "com.mysql.cj.jdbc.Driver",
        "root",
        "",
        "ns_target"
    );

    private static final Db MYSQL_TARGET = new Db(
        MYSQL.type(),
        MYSQL.url(),
        MYSQL.driver(),
        MYSQL.user(),
        MYSQL.password(),
        "ns_target"
    );
    private static final Db POSTGRESQL_TARGET = new Db(
        POSTGRESQL.type(),
        POSTGRESQL.url(),
        POSTGRESQL.driver(),
        POSTGRESQL.user(),
        POSTGRESQL.password(),
        "ns_target"
    );

    private static final List<String> SOURCE_COLUMNS = List.of("Id", "UserName", "Amount");

    private final List<Db> temporaryDuckLakes = new ArrayList<>();
    private final List<Path> temporaryDuckLakeDirs = new ArrayList<>();

    @AfterEach
    public void closePools() {
        DBUtils.closePool(MYSQL.url, MYSQL.user);
        DBUtils.closePool(POSTGRESQL.url, POSTGRESQL.user);
        DBUtils.closePool(ORACLE.url, ORACLE.user);
        DBUtils.closePool(DM.url, DM.user);
        DBUtils.closePool(DM.url, DM_SAME_NAME_TARGET_USER);
        DBUtils.closePool(SQLSERVER.url, SQLSERVER.user);
        for (Db duckLake : temporaryDuckLakes) {
            try {
                DBUtils.closePool(DBUtils.resolveDuckLakeJdbcUrl(toInfo(duckLake)), null);
            } catch (Exception ignored) {
                // 清理失败不影响后续测试
            }
        }
        for (Path dir : temporaryDuckLakeDirs) {
            deleteRecursively(dir);
        }
    }

    @Test
    @Timeout(300000)
    public void mysqlToOracleNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(MYSQL), "本地 MySQL 不可用，跳过 MySQL→Oracle 命名策略验证");
        assumeTrue(canConnect(ORACLE), "本地 Oracle 不可用，跳过 MySQL→Oracle 命名策略验证");

        String sourceTable = "ns_m2o_Mixed_Src";
        prepareMysqlSource(sourceTable);
        try {
            verifyStrategies(MYSQL, ORACLE, sourceTable, "ns_m2o_Source_Tgt", "ns_m2o_upper_tgt", "NS_M2O_LOWER_TGT");
        } finally {
            dropSourceTable(MYSQL, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void mysqlToPostgresNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(MYSQL), "本地 MySQL 不可用，跳过 MySQL→PostgreSQL 命名策略验证");
        assumeTrue(canConnect(POSTGRESQL), "本地 PostgreSQL 不可用，跳过 MySQL→PostgreSQL 命名策略验证");

        String sourceTable = "ns_m2p_Mixed_Src";
        prepareMysqlSource(sourceTable);
        try {
            verifyStrategies(
                MYSQL,
                POSTGRESQL,
                sourceTable,
                "ns_m2p_Source_Tgt",
                "ns_m2p_upper_tgt",
                "NS_M2P_LOWER_TGT"
            );
        } finally {
            dropSourceTable(MYSQL, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void mysqlToDorisNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(MYSQL), "本地 MySQL 不可用，跳过 MySQL→Doris 命名策略验证");
        assumeTrue(canConnect(DORIS), "本地 Doris 不可用，跳过 MySQL→Doris 命名策略验证");
        execute(DORIS, "CREATE DATABASE IF NOT EXISTS ns_target");

        String sourceTable = "ns_m2d_Mixed_Src";
        prepareMysqlSource(sourceTable);
        try {
            verifyStrategies(
                MYSQL,
                DORIS,
                sourceTable,
                "ns_m2d_Source_Tgt",
                "ns_m2d_upper_tgt",
                "NS_M2D_LOWER_TGT"
            );
        } finally {
            dropSourceTable(MYSQL, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void mysqlToDuckLakeNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(MYSQL), "本地 MySQL 不可用，跳过 MySQL→DuckLake 命名策略验证");
        Db duckLake = createDuckLake("m2l");

        String sourceTable = "ns_m2l_Mixed_Src";
        prepareMysqlSource(sourceTable);
        try {
            verifyStrategies(
                MYSQL,
                duckLake,
                sourceTable,
                "ns_m2l_Source_Tgt",
                "ns_m2l_upper_tgt",
                "NS_M2L_LOWER_TGT"
            );
        } finally {
            dropSourceTable(MYSQL, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void oracleToDorisNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(ORACLE), "本地 Oracle 不可用，跳过 Oracle→Doris 命名策略验证");
        assumeTrue(canConnect(DORIS), "本地 Doris 不可用，跳过 Oracle→Doris 命名策略验证");
        execute(DORIS, "CREATE DATABASE IF NOT EXISTS ns_target");

        String sourceTable = "ns_o2d_Mixed_Src";
        prepareOracleSource(sourceTable);
        try {
            verifyStrategies(
                ORACLE,
                DORIS,
                sourceTable,
                "ns_o2d_Source_Tgt",
                "ns_o2d_upper_tgt",
                "NS_O2D_LOWER_TGT"
            );
        } finally {
            dropSourceTable(ORACLE, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void oracleToDuckLakeNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(ORACLE), "本地 Oracle 不可用，跳过 Oracle→DuckLake 命名策略验证");
        Db duckLake = createDuckLake("o2l");

        String sourceTable = "ns_o2l_Mixed_Src";
        prepareOracleSource(sourceTable);
        try {
            verifyStrategies(
                ORACLE,
                duckLake,
                sourceTable,
                "ns_o2l_Source_Tgt",
                "ns_o2l_upper_tgt",
                "NS_O2L_LOWER_TGT"
            );
        } finally {
            dropSourceTable(ORACLE, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void oracleToMysqlNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(ORACLE), "本地 Oracle 不可用，跳过 Oracle→MySQL 命名策略验证");
        assumeTrue(canConnect(MYSQL), "本地 MySQL 不可用，跳过 Oracle→MySQL 命名策略验证");

        String sourceTable = "ns_o2m_Mixed_Src";
        prepareOracleSource(sourceTable);
        try {
            verifyStrategies(ORACLE, MYSQL, sourceTable, "ns_o2m_Source_Tgt", "ns_o2m_upper_tgt", "NS_O2M_LOWER_TGT");
        } finally {
            dropSourceTable(ORACLE, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void postgresToDmNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(POSTGRESQL), "本地 PostgreSQL 不可用，跳过 PostgreSQL→DM 命名策略验证");
        assumeTrue(canConnect(DM), "本地达梦不可用，跳过 PostgreSQL→DM 命名策略验证");

        String sourceTable = "ns_p2d_Mixed_Src";
        preparePostgresSource(sourceTable);
        try {
            verifyStrategies(
                POSTGRESQL,
                DM,
                sourceTable,
                "ns_p2d_Source_Tgt",
                "ns_p2d_upper_tgt",
                "NS_P2D_LOWER_TGT"
            );
        } finally {
            dropSourceTable(POSTGRESQL, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void mysqlToMysqlNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(MYSQL), "本地 MySQL 不可用，跳过 MySQL→MySQL 命名策略验证");
        execute(MYSQL, "CREATE DATABASE IF NOT EXISTS ns_target");

        String sourceTable = "ns_m2m_Mixed_Src";
        prepareMysqlSource(sourceTable);
        try {
            verifyStrategies(MYSQL, MYSQL_TARGET, sourceTable, "ns_m2m_Source_Tgt", "ns_m2m_upper_tgt", "NS_M2M_LOWER_TGT");
        } finally {
            dropSourceTable(MYSQL, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void postgresToPostgresNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(POSTGRESQL), "本地 PostgreSQL 不可用，跳过 PostgreSQL→PostgreSQL 命名策略验证");
        execute(POSTGRESQL, "CREATE SCHEMA IF NOT EXISTS ns_target");

        String sourceTable = "ns_p2p_Mixed_Src";
        preparePostgresSource(sourceTable);
        try {
            verifyStrategies(
                POSTGRESQL,
                POSTGRESQL_TARGET,
                sourceTable,
                "ns_p2p_Source_Tgt",
                "ns_p2p_upper_tgt",
                "NS_P2P_LOWER_TGT"
            );
        } finally {
            dropSourceTable(POSTGRESQL, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void oracleToOracleNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(ORACLE), "本地 Oracle 不可用，跳过 Oracle→Oracle 命名策略验证");

        String sourceTable = "ns_o2o_Mixed_Src";
        prepareOracleSource(sourceTable);
        try {
            // Oracle schema 即用户，源/目标同 schema 时不验证「回退源表名」，避免直接覆盖源表。
            verifyStrategies(
                ORACLE,
                ORACLE,
                sourceTable,
                "ns_o2o_Source_Tgt",
                "ns_o2o_upper_tgt",
                "NS_O2O_LOWER_TGT",
                false
            );
        } finally {
            dropSourceTable(ORACLE, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void mysqlToMysqlSameTableAndColumnNamesKeepData() throws Exception {
        assumeTrue(canConnect(MYSQL), "本地 MySQL 不可用，跳过 MySQL→MySQL 同表名验证");
        execute(MYSQL, "CREATE DATABASE IF NOT EXISTS ns_target");

        String sourceTable = "ns_m2m_Same_Mixed";
        prepareMysqlSource(sourceTable);
        try {
            // 配置目标表名与源表名完全相同，SOURCE 策略下自动建表后名称、字段、数据都应一致
            verifyStrategy(MYSQL, MYSQL_TARGET, sourceTable, sourceTable, "SOURCE");
        } finally {
            dropSourceTable(MYSQL, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void postgresToPostgresSameTableAndColumnNamesKeepData() throws Exception {
        assumeTrue(canConnect(POSTGRESQL), "本地 PostgreSQL 不可用，跳过 PostgreSQL→PostgreSQL 同表名验证");
        execute(POSTGRESQL, "CREATE SCHEMA IF NOT EXISTS ns_target");

        String sourceTable = "ns_p2p_Same_Mixed";
        preparePostgresSource(sourceTable);
        try {
            verifyStrategy(POSTGRESQL, POSTGRESQL_TARGET, sourceTable, sourceTable, "SOURCE");
        } finally {
            dropSourceTable(POSTGRESQL, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void oracleToOracleSameTableAndColumnNamesKeepData() throws Exception {
        assumeTrue(canConnect(ORACLE), "本地 Oracle 不可用，跳过 Oracle→Oracle 同表名验证");
        assumeTrue(canConnect(ORACLE_SYSTEM), "本地 Oracle SYSTEM 不可用，跳过 Oracle→Oracle 同表名验证");

        Db target = createOracleSameNameTargetSchema();
        String sourceTable = "ns_o2o_Same_Mixed";
        prepareOracleSource(sourceTable);
        try {
            // Oracle 源/目标使用不同 schema，保证两边表名、字段名完全一致
            verifyStrategy(ORACLE, target, sourceTable, sourceTable, "SOURCE");
        } finally {
            dropSourceTable(ORACLE, sourceTable);
            dropOracleSameNameTargetSchema();
        }
    }

    @Test
    @Timeout(300000)
    public void dmToDmSameTableAndColumnNamesKeepData() throws Exception {
        assumeTrue(canConnect(DM), "本地达梦不可用，跳过 DM→DM 同表名验证");

        Db target = createDmSameNameTargetSchema();
        String sourceTable = "ns_dm_Same_Mixed";
        prepareDmSource(sourceTable);
        try {
            // 达梦源/目标使用不同用户 schema，保证两边表名、字段名完全一致
            verifyStrategy(DM, target, sourceTable, sourceTable, "SOURCE");
        } finally {
            dropSourceTable(DM, sourceTable);
            dropDmSameNameTargetSchema();
        }
    }

    @Test
    @Timeout(300000)
    public void sqlServerToSqlServerSameTableAndColumnNamesKeepData() throws Exception {
        assumeTrue(canConnect(SQLSERVER), "本地 SQL Server 不可用，跳过 SQL Server→SQL Server 同表名验证");
        execute(SQLSERVER, "IF SCHEMA_ID('ns_src') IS NULL EXEC('CREATE SCHEMA ns_src')");
        execute(SQLSERVER, "IF SCHEMA_ID('ns_target') IS NULL EXEC('CREATE SCHEMA ns_target')");

        String sourceTable = "ns_ss_Same_Mixed";
        prepareSqlServerSource(sourceTable);
        try {
            // SQL Server 源/目标使用不同 schema，保证两边表名、字段名完全一致
            verifyStrategy(SQLSERVER, SQLSERVER_TARGET, sourceTable, sourceTable, "SOURCE");
        } finally {
            dropSourceTable(SQLSERVER, sourceTable);
            dropTargetTable(SQLSERVER_TARGET, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void dmToDmNamingStrategiesKeepMixedCaseAndData() throws Exception {
        assumeTrue(canConnect(DM), "本地达梦不可用，跳过 DM→DM 命名策略验证");

        String sourceTable = "ns_d2d_Mixed_Src";
        prepareDmSource(sourceTable);
        try {
            // DM 源/目标同 schema 时不验证「回退源表名」，避免直接覆盖源表。
            verifyStrategies(
                DM,
                DM,
                sourceTable,
                "ns_d2d_Source_Tgt",
                "ns_d2d_upper_tgt",
                "NS_D2D_LOWER_TGT",
                false
            );
        } finally {
            dropSourceTable(DM, sourceTable);
        }
    }

    @Test
    @Timeout(300000)
    public void batchEtlJobCreatesMultipleTablesWithNamingStrategy() throws Exception {
        assumeTrue(canConnect(MYSQL), "本地 MySQL 不可用，跳过批量 ETL 自动建表验证");
        assumeTrue(canConnect(POSTGRESQL), "本地 PostgreSQL 不可用，跳过批量 ETL 自动建表验证");
        execute(POSTGRESQL, "CREATE SCHEMA IF NOT EXISTS ns_target");

        List<String> sourceTables = List.of("ns_batch_Mixed_A", "ns_batch_Mixed_B", "ns_batch_Mixed_C");
        List<String> configuredTargets = List.of("ns_Batch_Tgt_A", "ns_Batch_Tgt_B", "ns_Batch_Tgt_C");
        List<String> strategies = List.of("SOURCE", "UPPER", "LOWER");

        try {
            for (String sourceTable : sourceTables) {
                prepareMysqlSource(sourceTable);
            }
            for (String strategy : strategies) {
                List<String> expectedTargets = configuredTargets
                    .stream()
                    .map(IdentifierCaseStrategy.from(strategy)::apply)
                    .toList();
                for (String expectedTarget : expectedTargets) {
                    dropTargetTable(POSTGRESQL_TARGET, expectedTarget);
                }

                String job = batchJob(MYSQL, POSTGRESQL_TARGET, sourceTables, configuredTargets, strategy);
                runJob(job);
                assertBatchTargets(POSTGRESQL_TARGET, strategy, expectedTargets);

                // 批量任务再次执行：所有目标表都应复用，数据仍为每表 2 行。
                runJob(job);
                assertBatchTargets(POSTGRESQL_TARGET, strategy, expectedTargets);
            }
        } finally {
            for (String sourceTable : sourceTables) {
                dropSourceTable(MYSQL, sourceTable);
            }
            for (String strategy : strategies) {
                for (String configuredTarget : configuredTargets) {
                    dropTargetTable(POSTGRESQL_TARGET, IdentifierCaseStrategy.from(strategy).apply(configuredTarget));
                }
            }
        }
    }

    @Test
    @Timeout(300000)
    public void historicalJobWithoutNamingStrategyStillSyncs() throws Exception {
        assumeTrue(canConnect(MYSQL), "本地 MySQL 不可用，跳过历史同步任务兼容性验证");
        execute(MYSQL, "CREATE DATABASE IF NOT EXISTS ns_target");

        String sourceTable = "ns_legacy_Mixed_Src";
        String configuredTarget = "ns_Legacy_Target";
        String normalizedTarget = configuredTarget.toLowerCase(Locale.ROOT);
        List<String> normalizedColumns = SOURCE_COLUMNS.stream().map(name -> name.toLowerCase(Locale.ROOT)).toList();

        prepareMysqlSource(sourceTable);
        dropTargetTable(MYSQL_TARGET, normalizedTarget);
        try {
            // 模拟升级前已保存的同步任务：job JSON 中没有 namingStrategy。
            String legacyJobJson = legacyJob(MYSQL, MYSQL_TARGET, sourceTable, configuredTarget);
            assertTrue(!legacyJobJson.contains("namingStrategy"), "历史任务 JSON 不应包含 namingStrategy");
            assertTrue(!legacyJobJson.contains("quoteIdentifiers"), "历史任务 JSON 不应包含 quoteIdentifiers");

            runJob(legacyJobJson);
            assertTargetIdentifiers(MYSQL_TARGET, normalizedTarget, normalizedColumns);
            assertTargetData(MYSQL_TARGET, normalizedTarget, normalizedColumns, 2);

            // 重复执行仍应复用历史小写表名，并保持 overwrite 幂等。
            runJob(legacyJobJson);
            assertTargetIdentifiers(MYSQL_TARGET, normalizedTarget, normalizedColumns);
            assertTargetData(MYSQL_TARGET, normalizedTarget, normalizedColumns, 2);
        } finally {
            dropSourceTable(MYSQL, sourceTable);
            dropTargetTable(MYSQL_TARGET, normalizedTarget);
        }
    }

    private void assertBatchTargets(Db target, String strategy, List<String> expectedTargets) throws SQLException {
        List<String> expectedColumns = applyStrategy(strategy, SOURCE_COLUMNS);
        for (String expectedTarget : expectedTargets) {
            assertTargetIdentifiers(target, expectedTarget, expectedColumns);
            assertTargetData(target, expectedTarget, expectedColumns, 2);
        }
    }

    private void verifyStrategies(
        Db source,
        Db target,
        String sourceTable,
        String sourceTarget,
        String upperTarget,
        String lowerTarget
    ) throws Exception {
        verifyStrategies(source, target, sourceTable, sourceTarget, upperTarget, lowerTarget, true);
    }

    private void verifyStrategies(
        Db source,
        Db target,
        String sourceTable,
        String sourceTarget,
        String upperTarget,
        String lowerTarget,
        boolean includeSourceNameFallback
    ) throws Exception {
        verifyStrategy(source, target, sourceTable, sourceTarget, "SOURCE");
        verifyStrategy(source, target, sourceTable, upperTarget, "UPPER");
        verifyStrategy(source, target, sourceTable, lowerTarget, "LOWER");

        if (includeSourceNameFallback) {
            // 未填写目标表名时回退源表名，再应用策略；覆盖三种策略，避免只验证手工目标名。
            verifySourceNameFallback(source, target, sourceTable, "SOURCE");
            verifySourceNameFallback(source, target, sourceTable, "UPPER");
            verifySourceNameFallback(source, target, sourceTable, "LOWER");
        }
    }

    private void verifySourceNameFallback(Db source, Db target, String sourceTable, String strategy) throws Exception {
        String expectedTarget = IdentifierCaseStrategy.from(strategy).apply(sourceTable);
        List<String> expectedColumns = applyStrategy(strategy, SOURCE_COLUMNS);
        dropTargetTable(target, expectedTarget);

        String job = job(source, target, sourceTable, null, strategy);
        runJob(job);
        assertTargetIdentifiers(target, expectedTarget, expectedColumns);
        assertTargetData(target, expectedTarget, expectedColumns, 2);

        runJob(job);
        assertTargetIdentifiers(target, expectedTarget, expectedColumns);
        assertTargetData(target, expectedTarget, expectedColumns, 2);

        dropTargetTable(target, expectedTarget);
    }

    private void verifyStrategy(Db source, Db target, String sourceTable, String configuredTarget, String strategy)
        throws Exception {
        String expectedTarget = IdentifierCaseStrategy.from(strategy).apply(configuredTarget);
        List<String> expectedColumns = applyStrategy(strategy, SOURCE_COLUMNS);
        dropTargetTable(target, expectedTarget);

        String job = job(source, target, sourceTable, configuredTarget, strategy);
        runJob(job);
        assertTargetIdentifiers(target, expectedTarget, expectedColumns);
        assertTargetData(target, expectedTarget, expectedColumns, 2);

        // 再次执行：已有目标表必须复用，overwrite 只清空/重写数据，不能重复建表或丢行。
        runJob(job);
        assertTargetIdentifiers(target, expectedTarget, expectedColumns);
        assertTargetData(target, expectedTarget, expectedColumns, 2);

        dropTargetTable(target, expectedTarget);
    }

    private List<String> applyStrategy(String strategy, List<String> names) {
        IdentifierCaseStrategy caseStrategy = IdentifierCaseStrategy.from(strategy);
        List<String> result = new ArrayList<>(names.size());
        for (String name : names) {
            result.add(caseStrategy.apply(name));
        }
        return result;
    }

    private void prepareMysqlSource(String table) throws SQLException {
        dropSourceTable(MYSQL, table);
        execute(
            MYSQL,
            "CREATE TABLE `test`.`" + table + "` (`Id` BIGINT PRIMARY KEY, `UserName` VARCHAR(50), `Amount` DECIMAL(10,2))"
        );
        execute(
            MYSQL,
            "INSERT INTO `test`.`" + table + "` (`Id`, `UserName`, `Amount`) VALUES (1, 'alice', 12.34), (2, 'bob', 56.78)"
        );
    }

    private void prepareOracleSource(String table) throws SQLException {
        dropSourceTable(ORACLE, table);
        execute(
            ORACLE,
            "CREATE TABLE \"DATAY\".\"" + table + "\" (\"Id\" NUMBER(19) PRIMARY KEY, \"UserName\" VARCHAR2(50), \"Amount\" NUMBER(10,2))"
        );
        execute(
            ORACLE,
            "INSERT INTO \"DATAY\".\"" + table + "\" (\"Id\", \"UserName\", \"Amount\") VALUES (1, 'alice', 12.34)"
        );
        execute(
            ORACLE,
            "INSERT INTO \"DATAY\".\"" + table + "\" (\"Id\", \"UserName\", \"Amount\") VALUES (2, 'bob', 56.78)"
        );
    }

    private Db createOracleSameNameTargetSchema() throws SQLException {
        try {
            execute(ORACLE_SYSTEM, "DROP USER " + ORACLE_SAME_NAME_TARGET_USER + " CASCADE");
        } catch (SQLException ignored) {
            // 上次执行残留时先清理
        }
        execute(
            ORACLE_SYSTEM,
            "CREATE USER " + ORACLE_SAME_NAME_TARGET_USER + " IDENTIFIED BY " + ORACLE_SAME_NAME_TARGET_PASSWORD
        );
        execute(
            ORACLE_SYSTEM,
            "GRANT CREATE SESSION, CREATE TABLE, UNLIMITED TABLESPACE TO " + ORACLE_SAME_NAME_TARGET_USER
        );
        return new Db(
            "oracle",
            ORACLE.url,
            ORACLE.driver,
            ORACLE_SAME_NAME_TARGET_USER,
            ORACLE_SAME_NAME_TARGET_PASSWORD,
            ORACLE_SAME_NAME_TARGET_USER
        );
    }

    private void dropOracleSameNameTargetSchema() {
        // 先关闭 ETL 写入使用的连接池，否则 Oracle 不允许删除当前连接用户
        try {
            DBUtils.closePool(ORACLE.url, ORACLE_SAME_NAME_TARGET_USER);
        } catch (Exception ignored) {
            // 连接池可能尚未创建
        }
        try {
            execute(ORACLE_SYSTEM, "DROP USER " + ORACLE_SAME_NAME_TARGET_USER + " CASCADE");
        } catch (Exception ignored) {
            // 用户可能已被清理
        }
    }

    private Db createDmSameNameTargetSchema() throws SQLException {
        try {
            execute(DM, "DROP USER " + DM_SAME_NAME_TARGET_USER + " CASCADE");
        } catch (SQLException ignored) {
            // 上次执行残留时先清理
        }
        execute(
            DM,
            "CREATE USER " + DM_SAME_NAME_TARGET_USER + " IDENTIFIED BY \"" + DM_SAME_NAME_TARGET_PASSWORD
                + "\" DEFAULT TABLESPACE MAIN"
        );
        execute(DM, "GRANT DBA TO " + DM_SAME_NAME_TARGET_USER);
        return new Db(
            "dm",
            DM.url,
            DM.driver,
            DM_SAME_NAME_TARGET_USER,
            DM_SAME_NAME_TARGET_PASSWORD,
            DM_SAME_NAME_TARGET_USER
        );
    }

    private void dropDmSameNameTargetSchema() {
        // 先关闭 ETL 写入使用的连接池，否则达梦不允许删除当前连接用户
        try {
            DBUtils.closePool(DM.url, DM_SAME_NAME_TARGET_USER);
        } catch (Exception ignored) {
            // 连接池可能尚未创建
        }
        try {
            execute(DM, "DROP USER " + DM_SAME_NAME_TARGET_USER + " CASCADE");
        } catch (Exception ignored) {
            // 用户可能已被清理
        }
    }

    private void prepareSqlServerSource(String table) throws SQLException {
        execute(SQLSERVER, "IF SCHEMA_ID('ns_src') IS NULL EXEC('CREATE SCHEMA ns_src')");
        dropSourceTable(SQLSERVER, table);
        execute(
            SQLSERVER,
            "CREATE TABLE ns_src." + quote(SQLSERVER, table) + " ("
                + quote(SQLSERVER, "Id") + " BIGINT PRIMARY KEY, "
                + quote(SQLSERVER, "UserName") + " NVARCHAR(50), "
                + quote(SQLSERVER, "Amount") + " DECIMAL(10,2))"
        );
        execute(
            SQLSERVER,
            "INSERT INTO ns_src." + quote(SQLSERVER, table)
                + " (" + quote(SQLSERVER, "Id") + ", " + quote(SQLSERVER, "UserName") + ", "
                + quote(SQLSERVER, "Amount") + ") VALUES (1, N'alice', 12.34), (2, N'bob', 56.78)"
        );
    }

    private void preparePostgresSource(String table) throws SQLException {
        dropSourceTable(POSTGRESQL, table);
        execute(
            POSTGRESQL,
            "CREATE TABLE public.\"" + table + "\" (\"Id\" BIGINT PRIMARY KEY, \"UserName\" VARCHAR(50), \"Amount\" NUMERIC(10,2))"
        );
        execute(
            POSTGRESQL,
            "INSERT INTO public.\"" + table + "\" (\"Id\", \"UserName\", \"Amount\") VALUES (1, 'alice', 12.34), (2, 'bob', 56.78)"
        );
    }

    private void prepareDmSource(String table) throws SQLException {
        dropSourceTable(DM, table);
        execute(
            DM,
            "CREATE TABLE DATAY.\"" + table + "\" (\"Id\" BIGINT PRIMARY KEY, \"UserName\" VARCHAR(50), \"Amount\" DECIMAL(10,2))"
        );
        execute(
            DM,
            "INSERT INTO DATAY.\"" + table + "\" (\"Id\", \"UserName\", \"Amount\") VALUES (1, 'alice', 12.34)"
        );
        execute(
            DM,
            "INSERT INTO DATAY.\"" + table + "\" (\"Id\", \"UserName\", \"Amount\") VALUES (2, 'bob', 56.78)"
        );
    }

    private String batchJob(
        Db source,
        Db target,
        List<String> sourceTables,
        List<String> configuredTargets,
        String strategy
    ) {
        String tableList = String.join(",", sourceTables);
        StringBuilder tableMapping = new StringBuilder();
        for (int i = 0; i < sourceTables.size(); i++) {
            if (i > 0) {
                tableMapping.append(", ");
            }
            tableMapping.append("\"").append(sourceTables.get(i)).append("\": \"").append(configuredTargets.get(i)).append("\"");
        }
        return """
            {
              "units": [
                {
                  ".id": "BatchInput",
                  ".name": "StreamJdbcInput",
                  "sourceId": {
                    "type": "%s",
                    "url": "%s",
                    "driver": "%s",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s",
                    "extraParams": %s
                  },
                  "schema": "%s",
                  "table": "%s"
                },
                {
                  ".id": "BatchOutput",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {
                    "type": "%s",
                    "url": "%s",
                    "driver": "%s",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s",
                    "extraParams": %s
                  },
                  "schema": "%s",
                  "table": "",
                  "model": "overwrite",
                  "tableMapping": { %s },
                  "namingStrategy": "%s"
                }
              ],
              "connections": [
                { "sourceId": "BatchInput", "targetId": "BatchOutput", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            source.type(),
            source.url(),
            source.driver(),
            source.user(),
            source.password(),
            source.schema(),
            extraParamsJson(source),
            source.schema(),
            tableList,
            target.type(),
            target.url(),
            target.driver(),
            target.user(),
            target.password(),
            target.schema(),
            extraParamsJson(target),
            target.schema(),
            tableMapping,
            strategy
        );
    }

    private String legacyJob(Db source, Db target, String sourceTable, String configuredTarget) {
        JSONObject job = JSON.parseObject(job(source, target, sourceTable, configuredTarget, "SOURCE"));
        JSONArray units = job.getJSONArray("units");
        for (int i = 0; i < units.size(); i++) {
            JSONObject unit = units.getJSONObject(i);
            if ("StreamJdbcOutput".equals(unit.getString(".name"))) {
                unit.remove("namingStrategy");
            }
        }
        return job.toJSONString();
    }

    private String job(Db source, Db target, String sourceTable, String configuredTarget, String strategy) {
        String tableMapping = configuredTarget == null
            ? ""
            : "                  \"tableMapping\": { \"" + sourceTable + "\": \"" + configuredTarget + "\" },\n";
        return """
            {
              "units": [
                {
                  ".id": "StreamJdbcInput",
                  ".name": "StreamJdbcInput",
                  "sourceId": {
                    "type": "%s",
                    "url": "%s",
                    "driver": "%s",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s",
                    "extraParams": %s
                  },
                  "schema": "%s",
                  "table": "%s"
                },
                {
                  ".id": "StreamJdbcOutput",
                  ".name": "StreamJdbcOutput",
                  "sourceId": {
                    "type": "%s",
                    "url": "%s",
                    "driver": "%s",
                    "username": "%s",
                    "password": "%s",
                    "dbschema": "%s",
                    "extraParams": %s
                  },
                  "schema": "%s",
                  "table": "",
                  "model": "overwrite",
                  %s"namingStrategy": "%s"
                }
              ],
              "connections": [
                { "sourceId": "StreamJdbcInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
              ],
              "version": "1.0.0"
            }
            """.formatted(
            source.type,
            source.url,
            source.driver,
            source.user,
            source.password,
            source.schema,
            extraParamsJson(source),
            source.schema,
            sourceTable,
            target.type,
            target.url,
            target.driver,
            target.user,
            target.password,
            target.schema,
            extraParamsJson(target),
            target.schema,
            tableMapping,
            strategy
        );
    }

    private void runJob(String job) throws Exception {
        new ETLFlowTask().runJob(job);
    }

    private void assertTargetIdentifiers(Db db, String table, List<String> expectedColumns) throws SQLException {
        try (Connection conn = open(db)) {
            List<String> actualTables = queryStrings(conn, tableQuery(db), table);
            assertTrue(actualTables.contains(table), "目标表 " + table + " 不存在，实际表：" + actualTables);

            List<String> actualColumns = queryStrings(conn, columnQuery(db), table);
            assertEquals(expectedColumns, actualColumns, "目标表 " + table + " 的字段名不符合策略");
        }
    }

    private void assertTargetData(Db db, String table, List<String> columns, int expectedRows) throws SQLException {
        String quotedTable = qualifiedQuotedTable(db, table);
        String quotedColumns = String.join(", ", columns.stream().map(column -> quote(db, column)).toList());
        String sql = "SELECT " + quotedColumns + " FROM " + quotedTable + " ORDER BY 1";
        try (Connection conn = open(db); Statement statement = conn.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            int count = 0;
            assertTrue(rs.next(), "目标表 " + quotedTable + " 应至少有 " + expectedRows + " 行数据");
            do {
                count++;
                if (count == 1) {
                    assertEquals(1L, rs.getLong(1));
                    assertEquals("alice", rs.getString(2));
                    assertEquals(0, new BigDecimal("12.34").compareTo(rs.getBigDecimal(3)));
                } else if (count == 2) {
                    assertEquals(2L, rs.getLong(1));
                    assertEquals("bob", rs.getString(2));
                    assertEquals(0, new BigDecimal("56.78").compareTo(rs.getBigDecimal(3)));
                }
            } while (rs.next());
            assertEquals(expectedRows, count, "目标表 " + quotedTable + " 的数据行数不正确");
        }
    }

    private String tableQuery(Db db) {
        return switch (db.type) {
            case "mysql", "doris" ->
                "SELECT table_name FROM information_schema.tables WHERE table_schema = '" + db.schema + "' AND table_name = ?";
            case "postgresql", "sqlserver" ->
                "SELECT table_name FROM information_schema.tables WHERE table_schema = '" + db.schema + "' AND table_name = ?";
            case "ducklake" ->
                "SELECT table_name FROM information_schema.tables WHERE table_catalog = 'ducklake' AND table_schema = '"
                    + db.schema + "' AND table_name = ?";
            case "oracle" -> "SELECT table_name FROM all_tables WHERE owner = '" + db.schema + "' AND table_name = ?";
            case "dm" -> "SELECT table_name FROM user_tables WHERE table_name = ?";
            default -> throw new IllegalArgumentException("不支持的目标库: " + db.type);
        };
    }

    private String columnQuery(Db db) {
        return switch (db.type) {
            case "mysql", "doris" ->
                "SELECT column_name FROM information_schema.columns WHERE table_schema = '" + db.schema + "' AND table_name = ? ORDER BY ordinal_position";
            case "postgresql", "sqlserver" ->
                "SELECT column_name FROM information_schema.columns WHERE table_schema = '" + db.schema + "' AND table_name = ? ORDER BY ordinal_position";
            case "ducklake" ->
                "SELECT column_name FROM information_schema.columns WHERE table_catalog = 'ducklake' AND table_schema = '"
                    + db.schema + "' AND table_name = ? ORDER BY ordinal_position";
            case "oracle" ->
                "SELECT column_name FROM all_tab_columns WHERE owner = '" + db.schema + "' AND table_name = ? ORDER BY column_id";
            case "dm" -> "SELECT column_name FROM user_tab_columns WHERE table_name = ? ORDER BY column_id";
            default -> throw new IllegalArgumentException("不支持的目标库: " + db.type);
        };
    }

    private List<String> queryStrings(Connection conn, String sql, String... params) throws SQLException {
        try (PreparedStatement statement = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                statement.setString(i + 1, params[i]);
            }
            try (ResultSet rs = statement.executeQuery()) {
                List<String> values = new ArrayList<>();
                while (rs.next()) {
                    values.add(rs.getString(1));
                }
                return values;
            }
        }
    }

    private void dropSourceTable(Db db, String table) {
        try {
            execute(db, "DROP TABLE " + qualifiedQuotedTable(db, table));
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }

    private void dropTargetTable(Db db, String table) {
        try {
            execute(db, "DROP TABLE " + qualifiedQuotedTable(db, table));
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }

    private String qualifiedQuotedTable(Db db, String table) {
        if ("mysql".equals(db.type) || "doris".equals(db.type)) {
            return "`" + db.schema + "`." + quote(db, table);
        }
        if ("ducklake".equals(db.type)) {
            return "ducklake." + db.schema + "." + quote(db, table);
        }
        return db.schema + "." + quote(db, table);
    }

    private String quote(Db db, String identifier) {
        if ("mysql".equals(db.type) || "doris".equals(db.type)) {
            return "`" + identifier.replace("`", "``") + "`";
        }
        if ("sqlserver".equals(db.type)) {
            return "[" + identifier.replace("]", "]]") + "]";
        }
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private Connection open(Db db) throws SQLException {
        if ("dm".equals(db.type) || "ducklake".equals(db.type) || "sqlserver".equals(db.type)) {
            return DBUtils.getConnection(toInfo(db));
        }
        return DriverManager.getConnection(db.url, db.user, db.password);
    }

    private DatasourceInfo toInfo(Db db) {
        DatasourceInfo info = new DatasourceInfo();
        info.setType(db.type);
        info.setUrl(db.url);
        info.setDriver(db.driver);
        info.setUsername(db.user);
        info.setPassword(db.password);
        info.setDbschema(db.schema);
        if (db.extraParams != null && !db.extraParams.isEmpty()) {
            info.setExtraParams(Map.copyOf(db.extraParams));
        }
        return info;
    }

    private boolean canConnect(Db db) {
        try (Connection ignored = open(db)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void execute(Db db, String sql) throws SQLException {
        try (Connection conn = open(db); Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private Db createDuckLake(String prefix) throws Exception {
        Path base = Files.createTempDirectory("datay-ns-ducklake-" + prefix + "-");
        Path metadata = base.resolve("metadata.ducklake");
        Path data = base.resolve("data");
        Files.createDirectories(data);

        Path scratch = Files.createTempFile("datay-ns-ducklake-" + prefix + "-scratch-", ".duckdb");
        Files.deleteIfExists(scratch);
        Exception failure = null;
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:" + scratch);
             Statement statement = conn.createStatement()) {
            statement.execute("INSTALL ducklake");
            statement.execute("LOAD ducklake");
            statement.execute(
                "ATTACH 'ducklake:" + sqlLiteral(metadata.toString())
                    + "' AS ducklake (data_path '" + sqlLiteral(data.toString()) + "')"
            );
        } catch (Exception e) {
            failure = e;
        } finally {
            Files.deleteIfExists(scratch);
        }
        if (failure != null) {
            deleteRecursively(base);
            assumeTrue(false, "DuckLake 扩展不可用，跳过验证: " + failure.getMessage());
        }

        Db db = new Db(
            "ducklake",
            "ducklake:" + metadata,
            "org.duckdb.DuckDBDriver",
            "",
            "",
            "main",
            Map.of("s3.data_path", data.toString())
        );
        temporaryDuckLakes.add(db);
        temporaryDuckLakeDirs.add(base);
        return db;
    }

    private String extraParamsJson(Db db) {
        if (db.extraParams == null || db.extraParams.isEmpty()) {
            return "{}";
        }
        StringBuilder json = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> entry : db.extraParams.entrySet()) {
            if (!first) {
                json.append(", ");
            }
            first = false;
            json.append('"').append(jsonEscape(entry.getKey())).append("\": \"")
                .append(jsonEscape(entry.getValue())).append('"');
        }
        return json.append('}').toString();
    }

    private String jsonEscape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private String sqlLiteral(String value) {
        return value.replace("'", "''");
    }

    private void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                    // 尽力清理临时文件
                }
            });
        } catch (Exception ignored) {
            // 尽力清理临时文件
        }
    }

    private record Db(String type, String url, String driver, String user, String password, String schema,
                      Map<String, String> extraParams) {
        private Db(String type, String url, String driver, String user, String password, String schema) {
            this(type, url, driver, user, password, schema, Map.of());
        }
    }
}
