package com.data.job.component.cdc;

import com.data.job.DatasourceInfo;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Oracle CDC 表选择与真实 Oracle 的集成验证。
 *
 * <p>直接调用采集器 {@code prepare()} 解析表范围，验证：显式选表只保留所选表、
 * 未选表时同步全部表、所选表不存在时快速失败。</p>
 */
class OracleCdcTableSelectionIntegrationTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String SCHEMA = System.getProperty("oracle.schema", "DATAY");

    private static final String TABLE_A = "CDC_MULTI_A";
    private static final String TABLE_B = "CDC_MULTI_B";

    private final BinlogEventHandler noopHandler = new BinlogEventHandler() {
        @Override
        public void handleEvent(BinlogEvent event) {}

        @Override
        public void handleError(BinlogEvent event, Exception exception) {}
    };

    @Test
    void explicitSelectionResolvesOnlySelectedTables() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");

        OracleLogMinerCollector collector = new OracleLogMinerCollector(
            datasource(),
            SCHEMA,
            null,
            null,
            1000L,
            noopHandler
        );
        collector.setTargetTableNames(List.of(TABLE_A.toLowerCase()));
        collector.prepare();

        assertEquals(List.of(TABLE_A), targetTables(collector));
    }

    @Test
    void noSelectionResolvesAllTables() throws Exception {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");

        OracleLogMinerCollector collector = new OracleLogMinerCollector(
            datasource(),
            SCHEMA,
            null,
            null,
            1000L,
            noopHandler
        );
        collector.prepare();

        List<String> tables = targetTables(collector);
        assertTrue(tables.contains(TABLE_A), "未选表时应包含 " + TABLE_A + "，实际：" + tables);
        assertTrue(tables.contains(TABLE_B), "未选表时应包含 " + TABLE_B + "，实际：" + tables);
    }

    @Test
    void missingSelectedTableFailsFast() {
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");

        OracleLogMinerCollector collector = new OracleLogMinerCollector(
            datasource(),
            SCHEMA,
            null,
            null,
            1000L,
            noopHandler
        );
        collector.setTargetTableNames(List.of("CDC_NOT_EXISTS_TABLE"));

        RuntimeException error = assertThrows(RuntimeException.class, collector::prepare);
        String messages = messages(error);
        assertTrue(messages.contains("未在 schema"), messages);
        assertTrue(messages.contains("CDC_NOT_EXISTS_TABLE"), messages);
    }

    private List<String> targetTables(OracleLogMinerCollector collector) {
        return collector.getTargetTables().stream().map(CdcSnapshotReader.TableRef::getTable).toList();
    }

    private DatasourceInfo datasource() {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setType("oracle");
        datasource.setUrl(ORACLE_URL);
        datasource.setUsername(ORACLE_USER);
        datasource.setPassword(ORACLE_PASSWORD);
        datasource.setDriver("oracle.jdbc.OracleDriver");
        datasource.setDbschema(SCHEMA);
        return datasource;
    }

    private boolean supportsLogMiner() {
        try (Connection conn = open()) {
            String logMode;
            String suppMin;
            try (
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT LOG_MODE, SUPPLEMENTAL_LOG_DATA_MIN FROM V$DATABASE")
            ) {
                if (!rs.next()) {
                    return false;
                }
                logMode = rs.getString(1);
                suppMin = rs.getString(2);
            }
            return "ARCHIVELOG".equalsIgnoreCase(logMode) && suppMin != null && !"NO".equalsIgnoreCase(suppMin);
        } catch (Exception e) {
            return false;
        }
    }

    private Connection open() throws Exception {
        return DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
    }

    private static String messages(Throwable throwable) {
        StringBuilder builder = new StringBuilder();
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current.getMessage() != null) {
                builder.append(current.getMessage()).append(" <- ");
            }
        }
        return builder.toString();
    }
}
