package com.data.job.component.cdc;

import cn.hutool.core.bean.BeanUtil;
import com.data.job.DatasourceInfo;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 Oracle CDC 表选择配置的解析与匹配规则。
 *
 * <p>表选择（{@code tables}）优先于正则（{@code tableNamePattern}），两者都为空时表示全部表。</p>
 */
class OracleCdcTableSelectionTest {

    private final BinlogEventHandler noopHandler = new BinlogEventHandler() {
        @Override
        public void handleEvent(BinlogEvent event) {}

        @Override
        public void handleError(BinlogEvent event, Exception exception) {}
    };

    @Test
    void parseCommaSeparatedTableNames() {
        assertEquals(List.of("CDC_DEMO", "CUSTOMERS"), OracleCDCInput.parseTableNames(" CDC_DEMO, CUSTOMERS ,"));
        assertTrue(OracleCDCInput.parseTableNames(null).isEmpty());
        assertTrue(OracleCDCInput.parseTableNames("  ").isEmpty());
    }

    @Test
    void parseArrayAndObjectArrayTableNames() {
        assertEquals(List.of("A", "B"), OracleCDCInput.parseTableNames(Arrays.asList("A", "B")));
        // 忽略大小写去重，保留首次出现的写法
        assertEquals(List.of("A", "B"), OracleCDCInput.parseTableNames(Arrays.asList("A", "a", "B")));

        Map<String, Object> first = new LinkedHashMap<>();
        first.put("table", "T1");
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("tableName", "T2");
        assertEquals(List.of("T1", "T2"), OracleCDCInput.parseTableNames(Arrays.asList(first, second)));
    }

    @Test
    void parseSchemaQualifiedAndQuotedTableNames() {
        assertEquals(List.of("CDC_DEMO"), OracleCDCInput.parseTableNames("DATAY.CDC_DEMO"));
        assertEquals(List.of("CDC_DEMO"), OracleCDCInput.parseTableNames("\"DATAY\".\"CDC_DEMO\""));
    }

    @Test
    void configBindingSupportsCommaSeparatedAndObjectArrayTables() {
        Map<String, Object> commaParams = new LinkedHashMap<>();
        commaParams.put("tables", "T1, T2");
        OracleCDCInput fromComma = new OracleCDCInput();
        BeanUtil.fillBeanWithMapIgnoreCase(commaParams, fromComma, true);
        assertEquals(List.of("T1", "T2"), fromComma.getSelectedTables());

        Map<String, Object> arrayParams = new LinkedHashMap<>();
        arrayParams.put("tables", List.of(Map.of("table", "A"), Map.of("table", "B")));
        OracleCDCInput fromArray = new OracleCDCInput();
        BeanUtil.fillBeanWithMapIgnoreCase(arrayParams, fromArray, true);
        assertEquals(List.of("A", "B"), fromArray.getSelectedTables());
    }

    @Test
    void explicitTableSelectionTakesPrecedenceOverPattern() {
        OracleLogMinerCollector collector = collector("CDC_.*");
        collector.setTargetTableNames(List.of("CDC_DEMO"));

        assertTrue(collector.matchesTargetTable("CDC_DEMO"));
        assertTrue(collector.matchesTargetTable("cdc_demo"));
        assertFalse(collector.matchesTargetTable("CDC_OTHER"));
    }

    @Test
    void patternIsUsedWhenNoTableSelected() {
        OracleLogMinerCollector collector = collector("CDC_.*");

        assertTrue(collector.matchesTargetTable("CDC_DEMO"));
        assertFalse(collector.matchesTargetTable("CUSTOMERS"));
    }

    @Test
    void allTablesWhenNeitherTableSelectionNorPatternConfigured() {
        OracleLogMinerCollector collector = collector(null);

        assertTrue(collector.matchesTargetTable("CDC_DEMO"));
        assertTrue(collector.matchesTargetTable("ANY_TABLE"));
    }

    @Test
    void emptyTableSelectionFallsBackToPattern() {
        OracleLogMinerCollector collector = collector("^ORDER.*");
        collector.setTargetTableNames(List.of());
        collector.setTargetTableNames(List.of("  "));

        assertTrue(collector.matchesTargetTable("ORDER_ITEM"));
        assertFalse(collector.matchesTargetTable("CDC_DEMO"));
    }

    private OracleLogMinerCollector collector(String tableNamePattern) {
        return new OracleLogMinerCollector(new DatasourceInfo(), "DATAY", tableNamePattern, null, 1000L, noopHandler);
    }
}
