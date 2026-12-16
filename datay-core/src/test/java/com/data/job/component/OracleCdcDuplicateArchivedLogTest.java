package com.data.job.component;

import com.data.job.DatasourceInfo;
import com.data.job.component.cdc.BinlogEvent;
import com.data.job.component.cdc.BinlogEventHandler;
import com.data.job.component.cdc.CdcMiningException;
import com.data.job.component.cdc.OracleLogMinerCollector;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Oracle CDC 归档日志多副本回归测试（默认跳过）。
 *
 * <p>复现客户环境：同一份归档日志被归档到多个目标（FRA + {@code LOG_ARCHIVE_DEST_n}、
 * Data Guard 备库等）时，PDB 内的 {@code START_LOGMNR} 会自动注册区间内的日志，
 * 同一 {@code THREAD#/SEQUENCE#} 的两个副本被重复注册，Oracle 抛出
 * {@code ORA-00604 + ORA-01289 + ORA-06512}。该错误无法通过重试恢复，组件必须
 * 立即失败并给出可操作提示，而不是每秒重试刷日志。</p>
 *
 * <p>故障注入后，测试会通过 {@code DBMS_BACKUP_RESTORE.DELETEARCHIVEDLOG} 删除多余副本，
 * 验证「同一起始 SCN 在清理重复副本之后能够继续采集」，覆盖客户修复后的恢复路径。</p>
 *
 * <p>测试会临时增加一个归档目标，因此默认关闭；本地验证时执行：</p>
 * <pre>
 * mvn -pl datay-core test -Dtest=OracleCdcDuplicateArchivedLogTest \
 *     -Doracle.dupLogTest=true
 * </pre>
 *
 * <p>需要 SYSDBA 连接（默认 {@code sys/oracle@//127.0.0.1:1521/FREE}，可通过
 * {@code oracle.sys.url / oracle.sys.user / oracle.sys.password} 覆盖）。</p>
 *
 * <p>注意：测试会删除自己构造的多余归档副本（保留每个 THREAD#/SEQUENCE# 的原始副本），
 * 建议只在一次性的 Oracle 测试实例上运行。</p>
 */
public class OracleCdcDuplicateArchivedLogTest {

    private static final String ORACLE_URL = System.getProperty(
        "oracle.url",
        "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1"
    );
    private static final String ORACLE_USER = System.getProperty("oracle.user", "datay");
    private static final String ORACLE_PASSWORD = System.getProperty("oracle.password", "datay123");
    private static final String SCHEMA = System.getProperty("oracle.schema", "DATAY");
    private static final String TABLE = "CDC_DUP_SRC";

    private static final String SYS_URL = System.getProperty("oracle.sys.url", "jdbc:oracle:thin:@//127.0.0.1:1521/FREE");
    private static final String SYS_USER = System.getProperty("oracle.sys.user", "sys");
    private static final String SYS_PASSWORD = System.getProperty("oracle.sys.password", "oracle");

    @Test
    public void pdbWithDuplicateArchivedLogFailsFastAndRecoversAfterCleanup() throws Exception {
        assumeTrue("true".equalsIgnoreCase(System.getProperty("oracle.dupLogTest", "false")),
            "默认跳过会修改归档目标配置的测试，需 -Doracle.dupLogTest=true 显式开启");
        assumeTrue(supportsLogMiner(), "本地 Oracle 未开启 ARCHIVELOG/补充日志或权限不足，跳过测试");
        assumeTrue(supportsDba(), "无法使用 SYSDBA 连接，跳过测试");

        long duplicateFirstChange;
        try (Connection dba = openDba()) {
            List<String> dests = writableArchiveDestinations(dba);
            assumeTrue(dests.size() >= 2, "找不到两个可写的归档目录，跳过测试（可用 -Doracle.archiveDest1/2 指定）");

            String originalDest1 = parameter(dba, "log_archive_dest_1");
            String originalDest2 = parameter(dba, "log_archive_dest_2");
            String originalState1 = parameter(dba, "log_archive_dest_state_1");
            String originalState2 = parameter(dba, "log_archive_dest_state_2");
            // 如果原环境没有显式配置归档目标，测试结束后必须留下一个可用目标，
            // 否则归档进程会进入 Stuck archiver，后续 LogMiner 采集将缺少在线/归档日志。
            String restoreDest1 =
                isBlank(originalDest1) && isBlank(originalDest2) ? "LOCATION=" + dests.get(0) : originalDest1;
            try {
                execute(dba, "ALTER SYSTEM SET log_archive_dest_1='LOCATION=" + dests.get(0) + "' SCOPE=BOTH");
                execute(dba, "ALTER SYSTEM SET log_archive_dest_2='LOCATION=" + dests.get(1) + "' SCOPE=BOTH");
                execute(dba, "ALTER SYSTEM SET log_archive_dest_state_1=ENABLE SCOPE=BOTH");
                execute(dba, "ALTER SYSTEM SET log_archive_dest_state_2=ENABLE SCOPE=BOTH");
                duplicateFirstChange = createDuplicateArchivedLog(dba);
            } finally {
                restoreParameter(dba, "log_archive_dest_1", restoreDest1);
                restoreParameter(dba, "log_archive_dest_2", originalDest2);
                restoreParameter(dba, "log_archive_dest_state_1", originalState1);
                restoreParameter(dba, "log_archive_dest_state_2", originalState2);
            }
        }

        DatasourceInfo datasource = datasource();
        try (Connection pdb = openPdb()) {
            createTableIfAbsent(pdb, SCHEMA + "." + TABLE);
        }

        // 1. 重复注册：必须立即失败，不能每秒重试刷日志
        OracleLogMinerCollector failing = new OracleLogMinerCollector(
            datasource,
            SCHEMA,
            TABLE,
            duplicateFirstChange - 1,
            500L,
            new NoopHandler()
        );
        failing.prepare();
        long startedAt = System.currentTimeMillis();
        try {
            CdcMiningException error = assertThrows(CdcMiningException.class, failing::start);
            long elapsed = System.currentTimeMillis() - startedAt;
            System.out.println("[DUP-LOG-ERROR] " + error.getMessage());
            assertTrue(
                elapsed < 30_000L,
                "重复日志文件属于不可恢复错误，应立即失败而不是持续重试，实际耗时 " + elapsed + "ms"
            );
            assertTrue(
                error.getMessage().contains("ORA-01289"),
                "错误信息应包含 ORA-01289，实际：" + error.getMessage()
            );
            assertTrue(
                error.getMessage().contains("重复") && error.getMessage().contains("PDB"),
                "错误信息应给出多副本与 PDB 的处理提示，实际：" + error.getMessage()
            );
            assertTrue(
                error.getMessage().contains("挖掘 SCN 区间"),
                "错误信息应带上卡住的 SCN 区间，实际：" + error.getMessage()
            );
        } finally {
            // 无论断言是否通过都清理重复副本，避免影响后续测试
            try (Connection dba = openDba()) {
                cleanDuplicateArchivedLogs(dba, duplicateFirstChange - 1, currentScn(dba));
            }
        }

        // 2. 清理重复副本后，从同一个起始 SCN 继续采集
        try (Connection dba = openDba()) {
            long endScn = currentScn(dba);
            int deleted = cleanDuplicateArchivedLogs(dba, duplicateFirstChange - 1, endScn);
            assertEquals(
                0,
                duplicateCount(dba, duplicateFirstChange - 1, endScn),
                "清理后区间内仍存在多副本归档日志，已删除 " + deleted + " 份"
            );
        }

        AtomicInteger inserts = new AtomicInteger();
        AtomicReference<Throwable> recoveryError = new AtomicReference<>();
        int recoveryId = 900_000 + ThreadLocalRandom.current().nextInt(99_999);
        OracleLogMinerCollector recovering = new OracleLogMinerCollector(
            datasource,
            SCHEMA,
            TABLE,
            duplicateFirstChange - 1,
            300L,
            new CountingInsertHandler(inserts, recoveryId)
        );
        recovering.prepare();
        Thread worker = new Thread(() -> {
            try {
                recovering.start();
            } catch (Throwable e) {
                recoveryError.set(e);
            }
        }, "oracle-duplicate-recovery");
        worker.start();
        try {
            Thread.sleep(2000L);
            insertRow(recoveryId);

            long deadline = System.currentTimeMillis() + 120_000L;
            while (System.currentTimeMillis() < deadline && inserts.get() == 0 && recoveryError.get() == null) {
                Thread.sleep(200L);
            }
            assertNull(
                recoveryError.get(),
                "清理重复副本后仍无法恢复采集：" + recoveryError.get()
            );
            assertEquals(
                1,
                inserts.get(),
                "清理重复副本后未从原起始 SCN 继续采集到新写入的数据"
            );
        } finally {
            recovering.stop();
            worker.join(15_000L);
        }
    }

    /**
     * 删除挖掘区间内同一 {@code THREAD#/SEQUENCE#} 的多余副本，每个日志保留最早注册（RECID 最小）的一份。
     *
     * <p>使用 Oracle 内部恢复包 {@code DBMS_BACKUP_RESTORE.DELETEARCHIVEDLOG}，仅用于测试环境；
     * 等价于 RMAN 的 {@code DELETE ARCHIVELOG}。生产环境应使用 RMAN 或修正归档目标配置。</p>
     *
     * @return 删除的副本数量
     */
    private int cleanDuplicateArchivedLogs(Connection dba, long startScn, long endScn) throws SQLException {
        String select =
            "SELECT RECID, STAMP, NAME, THREAD#, SEQUENCE#, RESETLOGS_CHANGE#, FIRST_CHANGE# " +
            "FROM (SELECT RECID, STAMP, NAME, THREAD#, SEQUENCE#, RESETLOGS_CHANGE#, FIRST_CHANGE#, " +
            "ROW_NUMBER() OVER (PARTITION BY THREAD#, SEQUENCE# ORDER BY RECID) AS RN " +
            "FROM V$ARCHIVED_LOG WHERE DELETED = 'NO' AND NAME IS NOT NULL " +
            "AND FIRST_CHANGE# <= ? AND (NEXT_CHANGE# IS NULL OR NEXT_CHANGE# >= ?)) " +
            "WHERE RN > 1";
        List<Object[]> rows = new ArrayList<>();
        try (PreparedStatement ps = dba.prepareStatement(select)) {
            ps.setLong(1, endScn);
            ps.setLong(2, startScn);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new Object[] {
                        rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4),
                        rs.getLong(5), rs.getLong(6), rs.getLong(7)
                    });
                }
            }
        }
        String delete =
            "BEGIN SYS.DBMS_BACKUP_RESTORE.DELETEARCHIVEDLOG(" +
            "RECID => ?, STAMP => ?, FNAME => ?, THREAD => ?, SEQUENCE => ?, " +
            "RESETLOGS_CHANGE => ?, FIRST_CHANGE => ?, BLKSIZE => 512, FORCE => 1); END;";
        for (Object[] row : rows) {
            try (PreparedStatement ps = dba.prepareStatement(delete)) {
                ps.setLong(1, (Long) row[0]);
                ps.setLong(2, (Long) row[1]);
                ps.setString(3, (String) row[2]);
                ps.setLong(4, (Long) row[3]);
                ps.setLong(5, (Long) row[4]);
                ps.setLong(6, (Long) row[5]);
                ps.setLong(7, (Long) row[6]);
                ps.execute();
            }
        }
        return rows.size();
    }

    private int duplicateCount(Connection dba, long startScn, long endScn) throws SQLException {
        String sql =
            "SELECT COUNT(*) FROM (SELECT THREAD#, SEQUENCE# FROM V$ARCHIVED_LOG " +
            "WHERE DELETED = 'NO' AND NAME IS NOT NULL " +
            "AND FIRST_CHANGE# <= ? AND (NEXT_CHANGE# IS NULL OR NEXT_CHANGE# >= ?) " +
            "GROUP BY THREAD#, SEQUENCE# HAVING COUNT(*) > 1)";
        try (PreparedStatement ps = dba.prepareStatement(sql)) {
            ps.setLong(1, endScn);
            ps.setLong(2, startScn);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        }
    }

    private long currentScn(Connection dba) throws SQLException {
        try (Statement st = dba.createStatement(); ResultSet rs = st.executeQuery("SELECT CURRENT_SCN FROM V$DATABASE")) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private DatasourceInfo datasource() {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setUrl(ORACLE_URL);
        datasource.setUsername(ORACLE_USER);
        datasource.setPassword(ORACLE_PASSWORD);
        datasource.setDriver("oracle.jdbc.OracleDriver");
        return datasource;
    }

    private void insertRow(int id) throws SQLException {
        try (
            Connection conn = openPdb();
            PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO " + SCHEMA + "." + TABLE + " (ID, NAME) VALUES (?, 'resume-after-fix')"
            )
        ) {
            ps.setInt(1, id);
            ps.executeUpdate();
        }
    }

    /**
     * 每次归档切换都会同时写两个归档目标，等待出现同一 THREAD#/SEQUENCE# 的多个副本。
     */
    private long createDuplicateArchivedLog(Connection dba) throws Exception {
        for (int i = 0; i < 10; i++) {
            execute(dba, "ALTER SYSTEM ARCHIVE LOG CURRENT");
            try (
                PreparedStatement ps = dba.prepareStatement(
                    "SELECT FIRST_CHANGE#, COUNT(*) AS COPIES FROM V$ARCHIVED_LOG " +
                    "WHERE DELETED = 'NO' AND NAME IS NOT NULL " +
                    "GROUP BY THREAD#, SEQUENCE#, FIRST_CHANGE# HAVING COUNT(*) > 1 ORDER BY FIRST_CHANGE#"
                );
                ResultSet rs = ps.executeQuery()
            ) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
            Thread.sleep(1000L);
        }
        throw new IllegalStateException("未能构造出多副本归档日志（两个归档目标是否都生效？）");
    }

    /**
     * 选择两个已存在的归档目录；额外的归档目标需要数据库服务器上真实存在的目录。
     */
    private List<String> writableArchiveDestinations(Connection dba) throws SQLException {
        List<String> dirs = new ArrayList<>();
        String configured1 = System.getProperty("oracle.archiveDest1");
        String configured2 = System.getProperty("oracle.archiveDest2");
        if (configured1 != null) {
            dirs.add(configured1);
        }
        if (configured2 != null) {
            dirs.add(configured2);
        }
        if (dirs.size() < 2) {
            try (
                PreparedStatement ps = dba.prepareStatement(
                    "SELECT DISTINCT REGEXP_SUBSTR(NAME, '^(.*)/', 1, 1, NULL, 1) AS DIR " +
                    "FROM V$ARCHIVED_LOG WHERE DELETED = 'NO' AND NAME IS NOT NULL AND NAME LIKE '/%'"
                );
                ResultSet rs = ps.executeQuery()
            ) {
                while (rs.next()) {
                    String dir = rs.getString(1);
                    if (dir != null && !dir.isEmpty() && !dirs.contains(dir)) {
                        dirs.add(dir);
                    }
                }
            }
        }
        if (dirs.size() < 2 && !dirs.contains("/tmp")) {
            dirs.add("/tmp");
        }
        return dirs.size() > 2 ? new ArrayList<>(dirs.subList(0, 2)) : dirs;
    }

    private String parameter(Connection conn, String name) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT VALUE FROM V$PARAMETER WHERE NAME = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private void restoreParameter(Connection conn, String name, String value) {
        try {
            if (value == null || value.isEmpty()) {
                execute(conn, "ALTER SYSTEM RESET " + name + " SCOPE=BOTH");
            } else {
                execute(conn, "ALTER SYSTEM SET " + name + "='" + value.replace("'", "''") + "' SCOPE=BOTH");
            }
        } catch (Exception ignored) {
        }
    }

    private boolean supportsLogMiner() {
        try (Connection conn = openPdb(); Statement st = conn.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT LOG_MODE, SUPPLEMENTAL_LOG_DATA_MIN FROM V$DATABASE")) {
                if (!rs.next() || !"ARCHIVELOG".equalsIgnoreCase(rs.getString(1))) {
                    return false;
                }
                String suppMin = rs.getString(2);
                return suppMin != null && !"NO".equalsIgnoreCase(suppMin);
            }
        } catch (Exception e) {
            return false;
        }
    }

    private Connection openPdb() throws SQLException {
        return DriverManager.getConnection(ORACLE_URL, ORACLE_USER, ORACLE_PASSWORD);
    }

    private boolean supportsDba() {
        try (Connection conn = openDba()) {
            return conn != null;
        } catch (SQLException e) {
            return false;
        }
    }

    private void createTableIfAbsent(Connection conn, String qualifiedTable) {
        try {
            execute(conn, "CREATE TABLE " + qualifiedTable + " (ID NUMBER PRIMARY KEY, NAME VARCHAR2(50))");
        } catch (SQLException e) {
            if (e.getErrorCode() != 955) {
                throw new IllegalStateException("创建测试表失败：" + qualifiedTable, e);
            }
        }
    }

    private Connection openDba() {
        java.util.Properties properties = new java.util.Properties();
        properties.setProperty("user", SYS_USER);
        properties.setProperty("password", SYS_PASSWORD);
        properties.setProperty("internal_logon", "sysdba");
        try {
            return DriverManager.getConnection(SYS_URL, properties);
        } catch (SQLException e) {
            return null;
        }
    }

    private static void execute(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static final class NoopHandler implements BinlogEventHandler {

        @Override
        public void handleEvent(BinlogEvent event) {}

        @Override
        public void handleError(BinlogEvent event, Exception exception) {}
    }

    private static final class CountingInsertHandler implements BinlogEventHandler {

        private final AtomicInteger inserts;
        private final int expectedId;

        private CountingInsertHandler(AtomicInteger inserts, int expectedId) {
            this.inserts = inserts;
            this.expectedId = expectedId;
        }

        @Override
        public void handleEvent(BinlogEvent event) {
            if (event.getEventType() != BinlogEvent.EventType.INSERT || event.getAfterData() == null) {
                return;
            }
            Object id = event.getAfterData().get("ID");
            if (id != null && String.valueOf(expectedId).equals(String.valueOf(id))) {
                inserts.incrementAndGet();
            }
        }

        @Override
        public void handleError(BinlogEvent event, Exception exception) {
            System.out.println("[DUP-RECOVERY] handler error: " + exception.getMessage());
        }

        @Override
        public void checkpoint(long resumeFromScn, Map<String, Long> maxProcessedScnByTable) {
            // 测试不需要持久化位点
        }
    }
}
