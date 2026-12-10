package com.data.job.component.cdc;

import com.data.job.DatasourceInfo;
import com.github.shyiko.mysql.binlog.event.QueryEventData;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证跨库 DDL 的库/表过滤：SQL 中显式限定的库名应优先于 {@code USE} 指定的默认库。
 */
class MySQLBinlogCollectorDdlFilterTest {

    @Test
    void shouldUseSchemaQualifiedInSqlWhenItMatchesPattern() throws Exception {
        List<BinlogEvent> events = handleDdl("hk_test", "ALTER TABLE hk_dba.dba_task_log ADD COLUMN test int DEFAULT 0", "hk_dba");

        assertEquals(1, events.size(), "SQL 中限定的 hk_dba 应通过 databaseNamePattern 过滤");
        assertEquals("hk_dba", events.get(0).getDatabase(), "事件库名应使用 SQL 中限定的 hk_dba");
        assertTrue(events.get(0).getQuery().contains("hk_dba.dba_task_log"));
    }

    @Test
    void shouldNotFilterWhenUseDatabaseAlreadyMatches() throws Exception {
        List<BinlogEvent> events = handleDdl("hk_dba", "ALTER TABLE hk_dba.dba_task_log ADD COLUMN test2 int DEFAULT 0", "hk_dba");

        assertEquals(1, events.size());
        assertEquals("hk_dba", events.get(0).getDatabase());
    }

    @Test
    void shouldFilterByQualifiedSchemaInsteadOfUseDatabase() throws Exception {
        List<BinlogEvent> events = handleDdl("hk_dba", "ALTER TABLE hk_test.other_table ADD COLUMN test int DEFAULT 0", "hk_dba");

        assertTrue(events.isEmpty(), "SQL 限定为 hk_test 时不应因为 USE hk_dba 而放行");
    }

    @Test
    void shouldFallbackToUseDatabaseWhenSqlHasNoSchema() throws Exception {
        List<BinlogEvent> events = handleDdl("hk_dba", "ALTER TABLE dba_task_log ADD COLUMN test int DEFAULT 0", "hk_dba");

        assertEquals(1, events.size());
        assertEquals("hk_dba", events.get(0).getDatabase());
    }

    @Test
    void shouldParseBacktickQuotedSchema() throws Exception {
        List<BinlogEvent> events = handleDdl(
            "hk_test",
            "ALTER TABLE `hk_dba`.`dba_task_log` ADD COLUMN test int DEFAULT 0",
            "hk_dba"
        );

        assertEquals(1, events.size());
        assertEquals("hk_dba", events.get(0).getDatabase());
    }

    @Test
    void shouldApplyTableNamePatternWithQualifiedSchema() throws Exception {
        List<BinlogEvent> events = handleDdl(
            "hk_test",
            "ALTER TABLE hk_dba.dba_task_log ADD COLUMN test int DEFAULT 0",
            "hk_dba",
            "dba_.*"
        );

        assertEquals(1, events.size());
    }

    @Test
    void shouldUseQualifiedSchemaForCreateTable() throws Exception {
        List<BinlogEvent> events = handleDdl(
            "hk_test",
            "CREATE TABLE IF NOT EXISTS hk_dba.dba_task_log (id int)",
            "hk_dba"
        );

        assertEquals(1, events.size());
        assertEquals("hk_dba", events.get(0).getDatabase());
    }

    @Test
    void shouldUseQualifiedSchemaForDropTable() throws Exception {
        List<BinlogEvent> events = handleDdl("hk_test", "DROP TABLE IF EXISTS hk_dba.dba_task_log", "hk_dba");

        assertEquals(1, events.size());
        assertEquals("hk_dba", events.get(0).getDatabase());
    }

    @Test
    void shouldUseQualifiedSchemaForTruncateWithoutTableKeyword() throws Exception {
        List<BinlogEvent> events = handleDdl("hk_test", "TRUNCATE hk_dba.dba_task_log", "hk_dba");

        assertEquals(1, events.size());
        assertEquals("hk_dba", events.get(0).getDatabase());
    }

    @Test
    void shouldUseQualifiedSchemaForRenameTable() throws Exception {
        List<BinlogEvent> events = handleDdl(
            "hk_test",
            "RENAME TABLE hk_dba.old_log TO hk_dba.new_log",
            "hk_dba"
        );

        assertEquals(1, events.size());
        assertEquals("hk_dba", events.get(0).getDatabase());
    }

    @Test
    void shouldFilterUnmatchedTableWithQualifiedSchema() throws Exception {
        List<BinlogEvent> events = handleDdl(
            "hk_test",
            "ALTER TABLE hk_dba.other_table ADD COLUMN test int DEFAULT 0",
            "hk_dba",
            "dba_.*"
        );

        assertTrue(events.isEmpty());
    }

    @Test
    void shouldNotEmitDdlWhenCollectDdlDisabled() throws Exception {
        List<BinlogEvent> events = handleDdl(
            "hk_dba",
            "ALTER TABLE hk_dba.dba_task_log ADD COLUMN test int DEFAULT 0",
            "hk_dba",
            null,
            false
        );

        assertTrue(events.isEmpty(), "DDL 采集默认关闭时不应下发 QUERY 事件");
    }

    private List<BinlogEvent> handleDdl(String useDatabase, String sql, String databasePattern) throws Exception {
        return handleDdl(useDatabase, sql, databasePattern, null);
    }

    private List<BinlogEvent> handleDdl(
        String useDatabase,
        String sql,
        String databasePattern,
        String tablePattern
    ) throws Exception {
        return handleDdl(useDatabase, sql, databasePattern, tablePattern, true);
    }

    private List<BinlogEvent> handleDdl(
        String useDatabase,
        String sql,
        String databasePattern,
        String tablePattern,
        boolean collectDdl
    ) throws Exception {
        List<BinlogEvent> events = new ArrayList<>();
        MySQLBinlogCollector collector = new MySQLBinlogCollector(
            datasource(),
            new BinlogEventHandler() {
                @Override
                public void handleEvent(BinlogEvent event) {
                    events.add(event);
                }

                @Override
                public void handleError(BinlogEvent event, Exception exception) {}
            }
        );
        if (collectDdl) {
            collector.setCollectDdl(true);
        }
        if (databasePattern != null) {
            collector.setDatabaseNamePattern(Pattern.compile(databasePattern));
        }
        if (tablePattern != null) {
            collector.setTableNamePattern(Pattern.compile(tablePattern));
        }

        QueryEventData data = new QueryEventData();
        data.setDatabase(useDatabase);
        data.setSql(sql);

        Method handleQueryEvent = MySQLBinlogCollector.class.getDeclaredMethod("handleQueryEvent", QueryEventData.class);
        handleQueryEvent.setAccessible(true);
        handleQueryEvent.invoke(collector, data);
        return events;
    }

    private DatasourceInfo datasource() {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setUrl("jdbc:mysql://127.0.0.1:1/test");
        datasource.setUsername("root");
        datasource.setPassword("");
        return datasource;
    }
}
