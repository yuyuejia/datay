package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.DataSync;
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
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 数据同步「批量任务」MySQL→Oracle、PostgreSQL→Oracle 真实迁移验证。
 *
 * <p>一个同步任务选择多张源表，走真实的 {@link DataSyncService} 建表与 ETL Job 生成链路，
 * 覆盖多表批量迁移、目标表重命名、同批混合「重命名/不改名」、复杂类型、中文、二进制大字段，
 * 以及重复执行 overwrite 不产生重复数据。</p>
 */
class DataSyncBatchOracleIntegrationTest {

    private static final String MYSQL_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = "1234qwer";
    private static final String MYSQL_SCHEMA = "test";

    private static final String PG_URL = "jdbc:postgresql://127.0.0.1:5432/testdb";
    private static final String PG_USER = "admin";
    private static final String PG_PASSWORD = "123456";
    private static final String PG_SCHEMA = "public";

    private static final String ORACLE_URL = "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1";
    private static final String ORACLE_USER = "datay";
    private static final String ORACLE_PASSWORD = "datay123";
    private static final String ORACLE_SCHEMA = "DATAY";

    private static final String MYSQL_ORDERS = "m2o_batch_orders";
    private static final String MYSQL_USERS = "m2o_batch_users";
    private static final String MYSQL_DOCS = "m2o_batch_docs";
    private static final String MYSQL_ORDERS_TGT = "m2o_batch_orders_tgt";
    private static final String MYSQL_USERS_TGT = "m2o_batch_users_tgt";
    private static final String MYSQL_DOCS_TGT = "m2o_batch_docs";

    private static final String PG_ORDERS = "p2o_batch_orders";
    private static final String PG_USERS = "p2o_batch_users";
    private static final String PG_DOCS = "p2o_batch_docs";
    private static final String PG_ORDERS_TGT = "p2o_batch_orders_tgt";
    private static final String PG_USERS_TGT = "p2o_batch_users_tgt";
    private static final String PG_DOCS_TGT = "p2o_batch_docs";

    private static final byte[] PAYLOAD_1 = new byte[] { 0, 1, 2, 3, 127, -1, -128 };
    private static final byte[] PAYLOAD_2 = largePayload();

    @AfterEach
    void tearDown() {
        try {
            execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + MYSQL_ORDERS);
            execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + MYSQL_USERS);
            execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + MYSQL_DOCS);
        } catch (Exception ignored) {}
        try {
            execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS public." + PG_ORDERS);
            execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS public." + PG_USERS);
            execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS public." + PG_DOCS);
        } catch (Exception ignored) {}
        for (String table : List.of(
            MYSQL_ORDERS_TGT,
            MYSQL_USERS_TGT,
            MYSQL_DOCS_TGT,
            PG_ORDERS_TGT,
            PG_USERS_TGT,
            PG_DOCS_TGT
        )) {
            dropOracleTable(table);
        }
        DBUtils.closePool(MYSQL_URL, MYSQL_USER);
        DBUtils.closePool(PG_URL, PG_USER);
        DBUtils.closePool(ORACLE_URL, ORACLE_USER);
    }

    @Test
    @Timeout(240000)
    void mysqlBatchMigratesAllSelectedTables() throws Exception {
        assumeTrue(canConnect(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD), "本地 MySQL 不可用，跳过批量任务验证");
        assumeTrue(canConnect(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD), "本地 Oracle 不可用，跳过批量任务验证");

        prepareMysqlTables();
        dropTargets(MYSQL_ORDERS_TGT, MYSQL_USERS_TGT, MYSQL_DOCS_TGT);

        DataSyncService service = service(
            "mysql-src",
            datasource("mysql-src", "mysql", MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, MYSQL_SCHEMA)
        );
        DataSyncDTO sync = sync(
            "mysql-src",
            MYSQL_SCHEMA,
            table(MYSQL_ORDERS, MYSQL_ORDERS_TGT),
            table(MYSQL_USERS, MYSQL_USERS_TGT),
            table(MYSQL_DOCS, MYSQL_DOCS_TGT)
        );

        // 保存路径批量建表 + 生成的 ETL Job 一次迁移多张表
        service.syncTablesDDL(sync);
        String jobJson = service.generateETLJobJson(sync);
        new ETLFlowTask().runJob(jobJson);

        verifyMysqlBatchResult();

        // 再次执行：overwrite 模式应清空后写入，不得出现重复数据
        new ETLFlowTask().runJob(jobJson);
        verifyMysqlBatchResult();
    }

    @Test
    @Timeout(240000)
    void postgresqlBatchMigratesAllSelectedTables() throws Exception {
        assumeTrue(canConnect(PG_URL, PG_USER, PG_PASSWORD), "本地 PostgreSQL 不可用，跳过批量任务验证");
        assumeTrue(canConnect(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD), "本地 Oracle 不可用，跳过批量任务验证");

        preparePostgresTables();
        dropTargets(PG_ORDERS_TGT, PG_USERS_TGT, PG_DOCS_TGT);

        DataSyncService service = service(
            "pg-src",
            datasource("pg-src", "postgresql", PG_URL, PG_USER, PG_PASSWORD, PG_SCHEMA)
        );
        DataSyncDTO sync = sync(
            "pg-src",
            PG_SCHEMA,
            table(PG_ORDERS, PG_ORDERS_TGT),
            table(PG_USERS, PG_USERS_TGT),
            table(PG_DOCS, PG_DOCS_TGT)
        );

        service.syncTablesDDL(sync);
        String jobJson = service.generateETLJobJson(sync);
        new ETLFlowTask().runJob(jobJson);

        verifyPostgresBatchResult();

        new ETLFlowTask().runJob(jobJson);
        verifyPostgresBatchResult();
    }

    private void prepareMysqlTables() throws Exception {
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + MYSQL_ORDERS);
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + MYSQL_USERS);
        execute(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD, "DROP TABLE IF EXISTS test." + MYSQL_DOCS);

        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "CREATE TABLE test." + MYSQL_ORDERS
                + " (id BIGINT PRIMARY KEY, name VARCHAR(50), amount DECIMAL(10,2), content TEXT)"
        );
        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "INSERT INTO test." + MYSQL_ORDERS + " VALUES "
                + "(1,'订单一',12.34,'中文订单内容'),(2,'order-2',56.78,'line1\\nline2')"
        );

        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "CREATE TABLE test." + MYSQL_USERS
                + " (id BIGINT PRIMARY KEY, user_name VARCHAR(50), active TINYINT(1), created_at DATETIME)"
        );
        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "INSERT INTO test." + MYSQL_USERS + " VALUES "
                + "(1,'张三',1,'2025-01-02 03:04:05'),(2,'李四',0,'2025-02-03 04:05:06')"
        );

        execute(
            MYSQL_URL,
            MYSQL_USER,
            MYSQL_PASSWORD,
            "CREATE TABLE test." + MYSQL_DOCS + " (id BIGINT PRIMARY KEY, payload MEDIUMBLOB, note TEXT)"
        );
        try (
            Connection conn = DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO test." + MYSQL_DOCS + " (id, payload, note) VALUES (?, ?, ?)"
            )
        ) {
            ps.setLong(1, 1L);
            ps.setBytes(2, PAYLOAD_1);
            ps.setString(3, "文档一");
            ps.executeUpdate();

            ps.setLong(1, 2L);
            ps.setBytes(2, PAYLOAD_2);
            ps.setString(3, "文档二");
            ps.executeUpdate();
        }
    }

    private void preparePostgresTables() throws Exception {
        execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS public." + PG_ORDERS);
        execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS public." + PG_USERS);
        execute(PG_URL, PG_USER, PG_PASSWORD, "DROP TABLE IF EXISTS public." + PG_DOCS);

        execute(
            PG_URL,
            PG_USER,
            PG_PASSWORD,
            "CREATE TABLE public." + PG_ORDERS
                + " (id BIGINT PRIMARY KEY, name VARCHAR(50), amount NUMERIC(10,2), content TEXT)"
        );
        execute(
            PG_URL,
            PG_USER,
            PG_PASSWORD,
            "INSERT INTO public." + PG_ORDERS + " VALUES "
                + "(1,'订单一',12.34,'中文订单内容'),(2,'order-2',56.78,E'line1\\nline2')"
        );

        execute(
            PG_URL,
            PG_USER,
            PG_PASSWORD,
            "CREATE TABLE public." + PG_USERS
                + " (id BIGINT PRIMARY KEY, user_name VARCHAR(50), active BOOLEAN, created_at TIMESTAMP)"
        );
        execute(
            PG_URL,
            PG_USER,
            PG_PASSWORD,
            "INSERT INTO public." + PG_USERS + " VALUES "
                + "(1,'张三',true,'2025-01-02 03:04:05'),(2,'李四',false,'2025-02-03 04:05:06')"
        );

        execute(
            PG_URL,
            PG_USER,
            PG_PASSWORD,
            "CREATE TABLE public." + PG_DOCS + " (id BIGINT PRIMARY KEY, payload BYTEA, note TEXT)"
        );
        try (
            Connection conn = DriverManager.getConnection(PG_URL, PG_USER, PG_PASSWORD);
            PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO public." + PG_DOCS + " (id, payload, note) VALUES (?, ?, ?)"
            )
        ) {
            ps.setLong(1, 1L);
            ps.setBytes(2, PAYLOAD_1);
            ps.setString(3, "文档一");
            ps.executeUpdate();

            ps.setLong(1, 2L);
            ps.setBytes(2, PAYLOAD_2);
            ps.setString(3, "文档二");
            ps.executeUpdate();
        }
    }

    private void verifyMysqlBatchResult() throws Exception {
        try (
            Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
            Statement st = conn.createStatement()
        ) {
            assertTableCount(st, MYSQL_ORDERS_TGT, 2);
            assertTableCount(st, MYSQL_USERS_TGT, 2);
            assertTableCount(st, MYSQL_DOCS_TGT, 2);

            try (ResultSet rs = st.executeQuery(
                "SELECT id, name, amount, content FROM " + ORACLE_SCHEMA + "." + MYSQL_ORDERS_TGT + " ORDER BY id"
            )) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong("ID")).isEqualTo(1L);
                assertThat(rs.getString("NAME")).isEqualTo("订单一");
                assertThat(rs.getBigDecimal("AMOUNT")).isEqualByComparingTo(new BigDecimal("12.34"));
                assertThat(rs.getString("CONTENT")).isEqualTo("中文订单内容");
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong("ID")).isEqualTo(2L);
                assertThat(rs.getString("CONTENT")).isEqualTo("line1\nline2");
                assertThat(rs.next()).isFalse();
            }

            try (ResultSet rs = st.executeQuery(
                "SELECT id, user_name, active, created_at FROM " + ORACLE_SCHEMA + "." + MYSQL_USERS_TGT + " ORDER BY id"
            )) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("USER_NAME")).isEqualTo("张三");
                assertThat(rs.getInt("ACTIVE")).isEqualTo(1);
                assertThat(rs.getTimestamp("CREATED_AT")).isEqualTo(java.sql.Timestamp.valueOf("2025-01-02 03:04:05"));
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("USER_NAME")).isEqualTo("李四");
                assertThat(rs.getInt("ACTIVE")).isEqualTo(0);
                assertThat(rs.getTimestamp("CREATED_AT")).isEqualTo(java.sql.Timestamp.valueOf("2025-02-03 04:05:06"));
                assertThat(rs.next()).isFalse();
            }

            try (ResultSet rs = st.executeQuery(
                "SELECT id, payload, note FROM " + ORACLE_SCHEMA + "." + MYSQL_DOCS_TGT + " ORDER BY id"
            )) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBytes("PAYLOAD")).isEqualTo(PAYLOAD_1);
                assertThat(rs.getString("NOTE")).isEqualTo("文档一");
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBytes("PAYLOAD")).isEqualTo(PAYLOAD_2);
                assertThat(rs.next()).isFalse();
            }
        }
    }

    private void verifyPostgresBatchResult() throws Exception {
        try (
            Connection conn = DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
            Statement st = conn.createStatement()
        ) {
            assertTableCount(st, PG_ORDERS_TGT, 2);
            assertTableCount(st, PG_USERS_TGT, 2);
            assertTableCount(st, PG_DOCS_TGT, 2);

            try (ResultSet rs = st.executeQuery(
                "SELECT id, name, amount, content FROM " + ORACLE_SCHEMA + "." + PG_ORDERS_TGT + " ORDER BY id"
            )) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("NAME")).isEqualTo("订单一");
                assertThat(rs.getBigDecimal("AMOUNT")).isEqualByComparingTo(new BigDecimal("12.34"));
                assertThat(rs.getString("CONTENT")).isEqualTo("中文订单内容");
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("CONTENT")).isEqualTo("line1\nline2");
                assertThat(rs.next()).isFalse();
            }

            try (ResultSet rs = st.executeQuery(
                "SELECT id, user_name, active, created_at FROM " + ORACLE_SCHEMA + "." + PG_USERS_TGT + " ORDER BY id"
            )) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("USER_NAME")).isEqualTo("张三");
                assertThat(rs.getInt("ACTIVE")).isEqualTo(1);
                assertThat(rs.getTimestamp("CREATED_AT")).isEqualTo(java.sql.Timestamp.valueOf("2025-01-02 03:04:05"));
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("USER_NAME")).isEqualTo("李四");
                assertThat(rs.getInt("ACTIVE")).isEqualTo(0);
                assertThat(rs.getTimestamp("CREATED_AT")).isEqualTo(java.sql.Timestamp.valueOf("2025-02-03 04:05:06"));
                assertThat(rs.next()).isFalse();
            }

            try (ResultSet rs = st.executeQuery(
                "SELECT id, payload, note FROM " + ORACLE_SCHEMA + "." + PG_DOCS_TGT + " ORDER BY id"
            )) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBytes("PAYLOAD")).isEqualTo(PAYLOAD_1);
                assertThat(rs.getString("NOTE")).isEqualTo("文档一");
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBytes("PAYLOAD")).isEqualTo(PAYLOAD_2);
                assertThat(rs.next()).isFalse();
            }
        }
    }

    private void assertTableCount(Statement st, String table, int expected) throws Exception {
        try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + ORACLE_SCHEMA + "." + table)) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).as(table + " 行数").isEqualTo(expected);
        }
    }

    private DataSyncService service(String sourceId, DataSourceDTO source) {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne(sourceId)).thenReturn(Optional.of(source));
        when(dataSourceService.findOne("oracle-tgt")).thenReturn(Optional.of(
            datasource("oracle-tgt", "oracle", ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, ORACLE_SCHEMA)
        ));
        return new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService,
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );
    }

    private DataSyncDTO sync(String sourceId, String sourceSchema, DataSyncTableConfigDTO... tables) {
        DataSyncDTO dto = new DataSyncDTO();
        dto.setSource(sourceId);
        dto.setTarget("oracle-tgt");
        dto.setType("FULL_SYNC");
        // 显式使用大写策略，保持 Oracle 未加引号标识符的历史断言
        dto.setNamingStrategy("UPPER");
        dto.setSelectedTables(List.of(tables));
        return dto;
    }

    private static DataSyncTableConfigDTO table(String source, String target) {
        DataSyncTableConfigDTO table = new DataSyncTableConfigDTO();
        table.setSrcSchemaName(null);
        table.setSrcTableName(source);
        table.setDesSchemaName(ORACLE_SCHEMA);
        table.setDesTableName(target);
        return table;
    }

    private static DataSourceDTO datasource(String id, String type, String url, String user, String password, String schema) {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setId(id);
        dto.setType(type);
        dto.setUrl(url);
        dto.setUsername(user);
        dto.setPassword(password);
        dto.setSchemaName(schema);
        return dto;
    }

    private void dropTargets(String... tables) {
        for (String table : tables) {
            dropOracleTable(table);
        }
    }

    private void dropOracleTable(String table) {
        try {
            execute(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD, "DROP TABLE " + ORACLE_SCHEMA + "." + table);
        } catch (Exception ignored) {
            // 表可能不存在
        }
    }

    private boolean canConnect(String url, String user, String password) {
        try (Connection ignored = DriverManager.getConnection(url, user, password)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void execute(String url, String user, String password, String sql) throws Exception {
        try (Connection conn = DriverManager.getConnection(url, user, password); Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private static byte[] largePayload() {
        byte[] bytes = new byte[5000];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i % 251);
        }
        return bytes;
    }
}