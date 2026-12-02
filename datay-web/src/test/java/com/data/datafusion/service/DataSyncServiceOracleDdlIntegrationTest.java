package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.DataSync;
import com.data.datafusion.domain.Job;
import com.data.datafusion.repository.DataSyncRepository;
import com.data.datafusion.repository.DataSyncTableConfigRepository;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.DataSyncDTO;
import com.data.datafusion.service.dto.DataSyncTableConfigDTO;
import com.data.datafusion.service.mapper.DataSyncMapper;
import com.data.datafusion.service.mapper.DataSyncTableConfigMapper;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 数据同步任务保存路径（{@link DataSyncService#syncTablesDDL}）的 MySQL→Oracle 验证。
 *
 * <p>直接调用保存任务时执行的建表逻辑，覆盖 MySQL 复杂类型转换、Oracle 大小写表名
 * 以及重复保存不重复建表。</p>
 */
class DataSyncServiceOracleDdlIntegrationTest {

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "1234qwer";
    private static final String MYSQL_SCHEMA = "test";

    private static final String ORACLE_URL = "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1";
    private static final String ORACLE_USER = "datay";
    private static final String ORACLE_PASSWORD = "datay123";
    private static final String ORACLE_SCHEMA = "DATAY";

    private static final String SOURCE_TABLE = "ds_m2o_ddl_src";
    private static final String TARGET_TABLE = "ds_m2o_ddl_tgt";
    private static final String BATCH_SOURCE_TABLE_A = "ds_batch_Mixed_A";
    private static final String BATCH_SOURCE_TABLE_B = "ds_Batch_Mixed_B";
    private static final String BATCH_TARGET_TABLE_A = "ds_batch_tgt_a";
    private static final String BATCH_TARGET_TABLE_B = "DS_BATCH_TGT_B";

    @BeforeEach
    void checkDatabases() {
        org.junit.jupiter.api.Assumptions.assumeTrue(
            canConnect(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD),
            "本地 MySQL 不可用，跳过保存路径验证"
        );
        org.junit.jupiter.api.Assumptions.assumeTrue(
            canConnect(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD),
            "本地 Oracle 不可用，跳过保存路径验证"
        );
    }

    @AfterEach
    void tearDown() {
        for (String sourceTable : List.of(SOURCE_TABLE, BATCH_SOURCE_TABLE_A, BATCH_SOURCE_TABLE_B)) {
            try {
                execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test.`" + sourceTable + "`");
            } catch (Exception ignored) {}
        }
        for (String targetTable : List.of(TARGET_TABLE, "DS_BATCH_TGT_A", "DS_BATCH_TGT_B")) {
            dropOracleTable(targetTable);
        }
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
    }

    @Test
    @Timeout(180000)
    void savingTaskCreatesLegalOracleTableAndRepeatedSaveDoesNotRecreate() throws Exception {
        prepareSourceTable();
        dropOracleTable(TARGET_TABLE);

        DataSyncService service = service();
        DataSyncDTO dto = dataSync();
        service.syncTablesDDL(dto);
        // 第二次保存：Oracle 实际表名为大写，配置为小写，必须命中已存在表而不是再次 CREATE TABLE
        service.syncTablesDDL(dto);

        assertOracleDdl();
    }

    @Test
    @Timeout(180000)
    void savingBatchTaskCreatesAllTargetTablesWithStrategy() throws Exception {
        prepareBatchSourceTables();
        dropOracleTable("DS_BATCH_TGT_A");
        dropOracleTable("DS_BATCH_TGT_B");

        DataSyncService service = service();
        DataSyncDTO dto = batchDataSync();
        service.syncTablesDDL(dto);
        // 批量任务重复保存时，所有目标表都必须命中已存在表，不能再次 CREATE TABLE
        service.syncTablesDDL(dto);

        assertOracleBatchDdl("DS_BATCH_TGT_A");
        assertOracleBatchDdl("DS_BATCH_TGT_B");
    }

    @Test
    @Timeout(180000)
    void createDataSyncTaskCanBeSavedRepeatedly() throws Exception {
        prepareSourceTable();
        dropOracleTable(TARGET_TABLE);

        DataSyncRepository dataSyncRepository = mock(DataSyncRepository.class);
        DataSyncMapper dataSyncMapper = mock(DataSyncMapper.class);
        JobService jobService = mock(JobService.class);
        DataSync entity = new DataSync();
        Job job = new Job();
        job.setId("1");
        when(dataSyncMapper.toEntity(any(DataSyncDTO.class))).thenReturn(entity);
        when(dataSyncRepository.save(any(DataSync.class))).thenReturn(entity);
        when(jobService.save(any(Job.class))).thenReturn(job);

        DataSyncService service = new DataSyncService(
            dataSyncRepository,
            dataSourceService(),
            mock(DataSyncTableConfigMapper.class),
            dataSyncMapper,
            mock(DataSyncTableConfigRepository.class),
            jobService,
            mock(MaterializeOptionsService.class)
        );

        // createDataSyncTask 是前端点击保存时走的完整入口：先同步 DDL，再保存 ETL 任务
        service.createDataSyncTask(dataSync());
        service.createDataSyncTask(dataSync());

        assertOracleDdl();
    }

    @Test
    @Timeout(240000)
    void generatedJobMigratesDataWithTargetTableMapping() throws Exception {
        prepareSourceTable();
        dropOracleTable(TARGET_TABLE);

        DataSyncService service = service();
        String jobJson = service.generateETLJobJson(dataSync());

        // 直接执行保存任务时生成的 ETL Job（含目标表重命名映射），验证真实数据迁移
        new ETLFlowTask().runJob(jobJson);

        assertOracleDdl();
        assertOracleData();
    }

    private void prepareSourceTable() throws SQLException {
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + SOURCE_TABLE);
        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "CREATE TABLE test." + SOURCE_TABLE
                + " (id BIGINT PRIMARY KEY, name VARCHAR(50), content MEDIUMTEXT, amount DECIMAL(64,0))"
        );
        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "INSERT INTO test." + SOURCE_TABLE + " (id, name, content, amount) VALUES "
                + "(1, 'alice', '中文内容', 12345678901234567890123456789012345678)"
        );
    }

    private DataSyncService service() {
        return new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService(),
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );
    }

    private DataSourceService dataSourceService() {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("mysql-src")).thenReturn(Optional.of(datasource(
            "mysql-src", "mysql", MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, MYSQL_SCHEMA
        )));
        when(dataSourceService.findOne("oracle-tgt")).thenReturn(Optional.of(datasource(
            "oracle-tgt", "oracle", ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, ORACLE_SCHEMA
        )));
        return dataSourceService;
    }

    private void assertOracleDdl() throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
            Statement statement = conn.createStatement()
        ) {
            try (ResultSet rs = statement.executeQuery(
                "SELECT COLUMN_NAME, DATA_TYPE, DATA_PRECISION FROM ALL_TAB_COLUMNS "
                    + "WHERE OWNER = 'DATAY' AND TABLE_NAME = 'DS_M2O_DDL_TGT'"
            )) {
                boolean sawContent = false;
                boolean sawAmount = false;
                boolean sawId = false;
                while (rs.next()) {
                    String column = rs.getString("COLUMN_NAME");
                    if ("ID".equals(column)) {
                        sawId = true;
                    } else if ("CONTENT".equals(column)) {
                        sawContent = true;
                        assertThat(rs.getString("DATA_TYPE")).isEqualTo("CLOB");
                    } else if ("AMOUNT".equals(column)) {
                        sawAmount = true;
                        assertThat(rs.getString("DATA_TYPE")).isEqualTo("NUMBER");
                        assertThat(rs.getInt("DATA_PRECISION")).isEqualTo(38);
                    }
                }
                assertThat(sawId).as("ID 列").isTrue();
                assertThat(sawContent).as("MEDIUMTEXT 应建为 CLOB").isTrue();
                assertThat(sawAmount).as("DECIMAL(64) 应建为 NUMBER(38)").isTrue();
            }

            try (ResultSet rs = statement.executeQuery(
                "SELECT COUNT(*) FROM ALL_CONSTRAINTS WHERE OWNER = 'DATAY' "
                    + "AND TABLE_NAME = 'DS_M2O_DDL_TGT' AND CONSTRAINT_TYPE = 'P'"
            )) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).as("应保留主键约束").isEqualTo(1);
            }
        }
    }

    private void assertOracleData() throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
            Statement statement = conn.createStatement();
            ResultSet rs = statement.executeQuery(
                "SELECT id, name, content, amount FROM DATAY.DS_M2O_DDL_TGT ORDER BY id"
            )
        ) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getLong("ID")).isEqualTo(1L);
            assertThat(rs.getString("NAME")).isEqualTo("alice");
            assertThat(rs.getString("CONTENT")).isEqualTo("中文内容");
            assertThat(rs.getBigDecimal("AMOUNT"))
                .isEqualByComparingTo(new java.math.BigDecimal("12345678901234567890123456789012345678"));
            assertThat(rs.next()).isFalse();
        }
    }

    private void prepareBatchSourceTables() throws SQLException {
        for (String sourceTable : List.of(BATCH_SOURCE_TABLE_A, BATCH_SOURCE_TABLE_B)) {
            execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test.`" + sourceTable + "`");
            execute(
                MYSQL_URL,
                MYSQL_USER,
                MYSQL_PASSWORD,
                "CREATE TABLE test.`" + sourceTable + "` "
                    + "(`Id` BIGINT PRIMARY KEY, `UserName` VARCHAR(50), `Amount` DECIMAL(10,2))"
            );
            execute(
                MYSQL_URL,
                MYSQL_USER,
                MYSQL_PASSWORD,
                "INSERT INTO test.`" + sourceTable + "` (`Id`, `UserName`, `Amount`) VALUES (1, 'alice', 12.34)"
            );
        }
    }

    private DataSyncDTO batchDataSync() {
        DataSyncDTO dto = dataSync();
        dto.setSelectedTables(
            List.of(
                batchTable(BATCH_SOURCE_TABLE_A, BATCH_TARGET_TABLE_A),
                batchTable(BATCH_SOURCE_TABLE_B, BATCH_TARGET_TABLE_B)
            )
        );
        return dto;
    }

    private DataSyncTableConfigDTO batchTable(String sourceTable, String targetTable) {
        DataSyncTableConfigDTO table = new DataSyncTableConfigDTO();
        table.setSrcSchemaName(MYSQL_SCHEMA);
        table.setSrcTableName(sourceTable);
        table.setDesSchemaName(ORACLE_SCHEMA);
        table.setDesTableName(targetTable);
        return table;
    }

    private void assertOracleBatchDdl(String table) throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
            Statement statement = conn.createStatement()
        ) {
            try (ResultSet rs = statement.executeQuery(
                "SELECT COLUMN_NAME FROM ALL_TAB_COLUMNS WHERE OWNER = 'DATAY' AND TABLE_NAME = '" + table + "'"
            )) {
                java.util.Set<String> columns = new java.util.HashSet<>();
                while (rs.next()) {
                    columns.add(rs.getString("COLUMN_NAME"));
                }
                assertThat(columns).containsExactlyInAnyOrder("ID", "USERNAME", "AMOUNT");
            }
            try (ResultSet rs = statement.executeQuery(
                "SELECT COUNT(*) FROM ALL_CONSTRAINTS WHERE OWNER = 'DATAY' "
                    + "AND TABLE_NAME = '" + table + "' AND CONSTRAINT_TYPE = 'P'"
            )) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).as("应保留主键约束").isEqualTo(1);
            }
        }
    }

    private DataSyncDTO dataSync() {
        DataSyncTableConfigDTO table = new DataSyncTableConfigDTO();
        table.setSrcSchemaName(MYSQL_SCHEMA);
        table.setSrcTableName(SOURCE_TABLE);
        table.setDesSchemaName(ORACLE_SCHEMA);
        table.setDesTableName(TARGET_TABLE);

        DataSyncDTO dto = new DataSyncDTO();
        dto.setSource("mysql-src");
        dto.setTarget("oracle-tgt");
        dto.setType("FULL_SYNC");
        // 显式使用大写策略，保持 Oracle 未加引号标识符的历史断言
        dto.setNamingStrategy("UPPER");
        dto.setSelectedTables(List.of(table));
        return dto;
    }

    private DataSourceDTO datasource(String id, String type, String url, String user, String password, String schema) {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setId(id);
        dto.setType(type);
        dto.setUrl(url);
        dto.setUsername(user);
        dto.setPassword(password);
        dto.setSchemaName(schema);
        return dto;
    }

    private boolean canConnect(String url, String user, String password) {
        try (Connection ignored = DriverManager.getConnection(url, user, password)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void execute(String url, String user, String password, String sql) throws SQLException {
        try (Connection conn = DriverManager.getConnection(url, user, password); Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private void dropOracleTable(String table) {
        try {
            execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, "DROP TABLE " + ORACLE_SCHEMA + "." + table);
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }
}