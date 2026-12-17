package com.data.job.component.cdc;

import cn.hutool.core.bean.BeanUtil;
import com.data.job.DatasourceInfo;
import com.github.shyiko.mysql.binlog.event.QueryEventData;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 MySQL CDC 表选择配置的解析与匹配规则。
 *
 * <p>表选择（{@code tables}）优先于正则（{@code tableNamePattern}），两者都为空时表示全部表。</p>
 */
class MySQLCdcTableSelectionTest {

    private final BinlogEventHandler noopHandler = new BinlogEventHandler() {
        @Override
        public void handleEvent(BinlogEvent event) {}

        @Override
        public void handleError(BinlogEvent event, Exception exception) {}
    };

    @Test
    void parseCommaSeparatedTableNames() {
        assertEquals(List.of("CDC_DEMO", "CUSTOMERS"), MySQLBinlogInput.parseTableNames(" CDC_DEMO, CUSTOMERS ,"));
        assertTrue(MySQLBinlogInput.parseTableNames(null).isEmpty());
        assertTrue(MySQLBinlogInput.parseTableNames("  ").isEmpty());
    }

    @Test
    void parseArrayAndObjectArrayTableNames() {
        assertEquals(List.of("A", "B"), MySQLBinlogInput.parseTableNames(Arrays.asList("A", "B")));
        // 忽略大小写去重，保留首次出现的写法
        assertEquals(List.of("A", "B"), MySQLBinlogInput.parseTableNames(Arrays.asList("A", "a", "B")));

        Map<String, Object> first = new LinkedHashMap<>();
        first.put("table", "T1");
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("tableName", "T2");
        assertEquals(List.of("T1", "T2"), MySQLBinlogInput.parseTableNames(Arrays.asList(first, second)));
    }

    @Test
    void parseSchemaQualifiedAndQuotedTableNames() {
        assertEquals(List.of("CDC_DEMO"), MySQLBinlogInput.parseTableNames("test.CDC_DEMO"));
        assertEquals(List.of("CDC_DEMO"), MySQLBinlogInput.parseTableNames("`test`.`CDC_DEMO`"));
        assertEquals(List.of("CDC_DEMO"), MySQLBinlogInput.parseTableNames("\"test\".\"CDC_DEMO\""));
    }

    @Test
    void configBindingSupportsCommaSeparatedAndObjectArrayTables() {
        Map<String, Object> commaParams = new LinkedHashMap<>();
        commaParams.put("tables", "T1, T2");
        MySQLBinlogInput fromComma = new MySQLBinlogInput();
        BeanUtil.fillBeanWithMapIgnoreCase(commaParams, fromComma, true);
        assertEquals(List.of("T1", "T2"), fromComma.getSelectedTables());

        Map<String, Object> arrayParams = new LinkedHashMap<>();
        arrayParams.put("tables", List.of(Map.of("table", "A"), Map.of("table", "B")));
        MySQLBinlogInput fromArray = new MySQLBinlogInput();
        BeanUtil.fillBeanWithMapIgnoreCase(arrayParams, fromArray, true);
        assertEquals(List.of("A", "B"), fromArray.getSelectedTables());
    }

    @Test
    void explicitTableSelectionTakesPrecedenceOverPattern() {
        MySQLBinlogCollector collector = collector("CDC_.*");
        collector.setTargetTableNames(List.of("CDC_DEMO"));

        assertTrue(collector.matchesTargetTable("CDC_DEMO"));
        assertTrue(collector.matchesTargetTable("cdc_demo"));
        assertFalse(collector.matchesTargetTable("CDC_OTHER"));
    }

    @Test
    void patternIsUsedWhenNoTableSelected() {
        MySQLBinlogCollector collector = collector("CDC_.*");

        assertTrue(collector.matchesTargetTable("CDC_DEMO"));
        assertFalse(collector.matchesTargetTable("CUSTOMERS"));
    }

    @Test
    void allTablesWhenNeitherTableSelectionNorPatternConfigured() {
        MySQLBinlogCollector collector = collector(null);

        assertTrue(collector.matchesTargetTable("CDC_DEMO"));
        assertTrue(collector.matchesTargetTable("ANY_TABLE"));
    }

    @Test
    void emptyTableSelectionFallsBackToPattern() {
        MySQLBinlogCollector collector = collector("^ORDER.*");
        collector.setTargetTableNames(List.of());
        collector.setTargetTableNames(List.of("  "));

        assertTrue(collector.matchesTargetTable("ORDER_ITEM"));
        assertFalse(collector.matchesTargetTable("CDC_DEMO"));
    }

    @Test
    void ddlFilterRespectsExplicitTableSelection() throws Exception {
        assertEquals(1, handleDdl("dba_task_log", List.of("dba_task_log")).size());
        assertTrue(handleDdl("dba_other", List.of("dba_task_log")).isEmpty());
    }

    @Test
    void missingSelectedTablesCanBeDetected() throws Exception {
        MySQLBinlogInput input = new MySQLBinlogInput();
        input.setTables("A,B");

        Method missingMethod = MySQLBinlogInput.class.getDeclaredMethod("missingSelectedTables", Set.class);
        missingMethod.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<String> missing = (List<String>) missingMethod.invoke(input, Set.of("A"));

        assertEquals(List.of("B"), missing);
    }

    private List<BinlogEvent> handleDdl(String table, List<String> selectedTables) throws Exception {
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
        collector.setCollectDdl(true);
        collector.setTargetTableNames(selectedTables);

        QueryEventData data = new QueryEventData();
        data.setDatabase("test");
        data.setSql("ALTER TABLE test." + table + " ADD COLUMN test int DEFAULT 0");

        Method handleQueryEvent = MySQLBinlogCollector.class.getDeclaredMethod("handleQueryEvent", QueryEventData.class);
        handleQueryEvent.setAccessible(true);
        handleQueryEvent.invoke(collector, data);
        return events;
    }

    private MySQLBinlogCollector collector(String tableNamePattern) {
        MySQLBinlogCollector collector = new MySQLBinlogCollector(datasource(), noopHandler);
        if (tableNamePattern != null) {
            collector.setTableNamePattern(Pattern.compile(tableNamePattern));
        }
        return collector;
    }

    private DatasourceInfo datasource() {
        DatasourceInfo datasource = new DatasourceInfo();
        datasource.setUrl("jdbc:mysql://127.0.0.1:1/test");
        datasource.setUsername("root");
        datasource.setPassword("");
        return datasource;
    }
}
