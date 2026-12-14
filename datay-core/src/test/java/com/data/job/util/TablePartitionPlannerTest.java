package com.data.job.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/**
 * {@link TablePartitionPlanner} 分区方案测试。
 */
class TablePartitionPlannerTest {

    @Test
    void numericPlanCoversRangeWithoutOverlap() {
        ColumnMeta column = new ColumnMeta("id", "INT");
        TablePartitionPlanner.Plan plan = TablePartitionPlanner.plan(column, 1, 100, 4);

        assertTrue(plan.isPartitionable());
        assertEquals(4, plan.size());
        assertEquals("id >= 1 AND id < 25", plan.predicate(0));
        assertEquals("id >= 25 AND id < 49", plan.predicate(1));
        assertEquals("id >= 49 AND id < 73", plan.predicate(2));
        assertEquals("id >= 73 AND id <= 100", plan.predicate(3));
        assertNull(plan.predicate(4));
        assertNull(plan.predicate(-1));
    }

    @Test
    void numericPlanUsesAtMostOnePartitionPerIntegerValue() {
        ColumnMeta column = new ColumnMeta("id", "BIGINT");
        TablePartitionPlanner.Plan plan = TablePartitionPlanner.plan(column, 1, 3, 5);

        assertEquals(3, plan.size());
        assertEquals("id >= 1 AND id < 2", plan.predicate(0));
        assertEquals("id >= 2 AND id < 3", plan.predicate(1));
        assertEquals("id >= 3 AND id <= 3", plan.predicate(2));
    }

    @Test
    void numericPlanRejectsSingleValue() {
        ColumnMeta column = new ColumnMeta("id", "INT");
        assertFalse(TablePartitionPlanner.plan(column, 7, 7, 4).isPartitionable());
    }

    @Test
    void charPlanUsesFirstCharacterRange() {
        ColumnMeta column = new ColumnMeta("code", "VARCHAR");
        TablePartitionPlanner.Plan plan = TablePartitionPlanner.plan(column, "a", "z", 4);

        assertEquals(4, plan.size());
        assertEquals("code >= 'a' AND code < 'g'", plan.predicate(0));
        assertEquals("code >= 's' AND code <= 'z'", plan.predicate(3));
    }

    @Test
    void numericStringPlanKeepsOriginalWidth() {
        ColumnMeta column = new ColumnMeta("code", "VARCHAR");
        TablePartitionPlanner.Plan plan = TablePartitionPlanner.plan(column, "0001", "0100", 4);

        assertEquals(4, plan.size());
        assertEquals("code >= '0001' AND code < '0025'", plan.predicate(0));
        assertEquals("code >= '0073' AND code <= '0100'", plan.predicate(3));
    }

    @Test
    void uppercaseStringPlanUsesUppercaseRange() {
        ColumnMeta column = new ColumnMeta("code", "VARCHAR");
        TablePartitionPlanner.Plan plan = TablePartitionPlanner.plan(column, "A", "Z", 4);

        assertEquals(4, plan.size());
        assertEquals("code >= 'A' AND code < 'G'", plan.predicate(0));
        assertEquals("code >= 'S' AND code <= 'Z'", plan.predicate(3));
    }

    @Test
    void uppercaseStringPlanHandlesLeadingDigits() {
        ColumnMeta column = new ColumnMeta("code", "VARCHAR");
        TablePartitionPlanner.Plan plan = TablePartitionPlanner.plan(column, "0", "F", 4);

        assertEquals(4, plan.size());
        assertEquals("code >= '0' AND code < '3'", plan.predicate(0));
        assertEquals("code >= '9' AND code <= 'F'", plan.predicate(3));
    }

    @Test
    void datePlanSplitsByDay() {
        ColumnMeta column = new ColumnMeta("stat_date", "DATE");
        TablePartitionPlanner.Plan plan = TablePartitionPlanner.plan(
            column, Date.valueOf("2026-01-01"), Date.valueOf("2026-01-05"), 4);

        assertEquals(4, plan.size());
        assertEquals("stat_date >= '2026-01-01' AND stat_date < '2026-01-02'", plan.predicate(0));
        assertEquals("stat_date >= '2026-01-04' AND stat_date < '2026-01-06'", plan.predicate(3));
    }

    @Test
    void timestampPlanSplitsBySecond() {
        ColumnMeta column = new ColumnMeta("update_time", "TIMESTAMP");
        LocalDateTime start = LocalDateTime.of(2026, 1, 1, 0, 0, 0);
        TablePartitionPlanner.Plan plan = TablePartitionPlanner.plan(
            column, Timestamp.valueOf(start), Timestamp.valueOf(start.plusSeconds(40)), 4);

        assertEquals(4, plan.size());
        assertEquals("update_time >= '2026-01-01 00:00:00' AND update_time < '2026-01-01 00:00:10'",
            plan.predicate(0));
        assertEquals("update_time >= '2026-01-01 00:00:30' AND update_time < '2026-01-01 00:00:41'",
            plan.predicate(3));
    }

    @Test
    void datePlanUsesDialectLiteral() {
        ColumnMeta column = new ColumnMeta("stat_date", "DATE");
        TablePartitionPlanner.Plan plan = TablePartitionPlanner.plan(
            column, Date.valueOf("2026-01-01"), Date.valueOf("2026-01-05"), 4, "ORACLE");

        assertTrue(plan.predicate(0).contains("TO_DATE('2026-01-01', 'YYYY-MM-DD')"));
        assertTrue(plan.predicate(0).contains("TO_DATE('2026-01-02', 'YYYY-MM-DD')"));
    }

    @Test
    void unsupportedTypeIsNotPartitionable() {
        ColumnMeta column = new ColumnMeta("payload", "BLOB");
        assertFalse(TablePartitionPlanner.supports(column));
        assertFalse(TablePartitionPlanner.plan(column, "a", "z", 4).isPartitionable());
    }

    @Test
    void numericStringAndTemporalTypesAreSupported() {
        assertTrue(TablePartitionPlanner.supports(new ColumnMeta("id", "INT")));
        assertTrue(TablePartitionPlanner.supports(new ColumnMeta("id", "BIGINT")));
        assertTrue(TablePartitionPlanner.supports(new ColumnMeta("id", "DECIMAL(18,2)")));
        assertTrue(TablePartitionPlanner.supports(new ColumnMeta("id", "VARCHAR(64)")));
        assertTrue(TablePartitionPlanner.supports(new ColumnMeta("id", "CHAR(2)")));
        // 日期时间列只作为显式配置的分区字段，主键回退保持原有行为（整表读取）
        assertFalse(TablePartitionPlanner.supports(new ColumnMeta("created_at", "TIMESTAMP")));
        assertTrue(TablePartitionPlanner.supportsPartitionField(new ColumnMeta("created_at", "DATE")));
        assertTrue(TablePartitionPlanner.supportsPartitionField(new ColumnMeta("created_at", "TIMESTAMP")));
        assertTrue(TablePartitionPlanner.supportsPartitionField(new ColumnMeta("created_at", "DATETIME")));
    }

    @Test
    void planByRowCountUsesCeilOfRowsAndSplitSize() {
        ColumnMeta column = new ColumnMeta("id", "INT");

        TablePartitionPlanner.Plan plan = TablePartitionPlanner.planByRowCount(column, 1, 100, 100, 25);

        assertTrue(plan.isPartitionable());
        assertEquals(4, plan.size(), "100 行按 splitSize=25 应切成 4 个分区");
    }

    @Test
    void planByRowCountKeepsSinglePartitionWhenRowsFit() {
        ColumnMeta column = new ColumnMeta("id", "INT");

        assertFalse(TablePartitionPlanner.planByRowCount(column, 1, 100, 100, 100).isPartitionable());
        assertFalse(TablePartitionPlanner.planByRowCount(column, 1, 100, 99, 100).isPartitionable());
        assertFalse(TablePartitionPlanner.planByRowCount(column, 1, 100, 0, 100).isPartitionable());
    }
}
