package com.data.datafusion.service.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link DashboardDateRangePreset} 单元测试。
 */
class DashboardDateRangePresetTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 7);

    @Test
    void shouldResolveDayPresets() {
        assertThat(DashboardDateRangePreset.resolve("today", "date", MONDAY))
            .isEqualTo(Map.of("start", "2026-12-07", "end", "2026-12-07"));
        assertThat(DashboardDateRangePreset.resolve("yesterday", "date", MONDAY))
            .isEqualTo(Map.of("start", "2026-12-06", "end", "2026-12-06"));
        assertThat(DashboardDateRangePreset.resolve("last7Days", "date", MONDAY))
            .isEqualTo(Map.of("start", "2026-12-01", "end", "2026-12-07"));
        assertThat(DashboardDateRangePreset.resolve("last30Days", "date", MONDAY))
            .isEqualTo(Map.of("start", "2026-11-08", "end", "2026-12-07"));
    }

    @Test
    void shouldResolveWeekPresetsFromMonday() {
        assertThat(DashboardDateRangePreset.resolve("thisWeek", "date", MONDAY))
            .isEqualTo(Map.of("start", "2026-12-07", "end", "2026-12-07"));
        assertThat(DashboardDateRangePreset.resolve("lastWeek", "date", MONDAY))
            .isEqualTo(Map.of("start", "2026-11-30", "end", "2026-12-06"));

        LocalDate sunday = LocalDate.of(2026, 12, 13);
        assertThat(DashboardDateRangePreset.resolve("thisWeek", "date", sunday))
            .isEqualTo(Map.of("start", "2026-12-07", "end", "2026-12-13"));
    }

    @Test
    void shouldResolveMonthAndYearPresets() {
        assertThat(DashboardDateRangePreset.resolve("thisMonth", "date", MONDAY))
            .isEqualTo(Map.of("start", "2026-12-01", "end", "2026-12-07"));
        assertThat(DashboardDateRangePreset.resolve("lastMonth", "date", MONDAY))
            .isEqualTo(Map.of("start", "2026-11-01", "end", "2026-11-30"));
        assertThat(DashboardDateRangePreset.resolve("thisYear", "date", MONDAY))
            .isEqualTo(Map.of("start", "2026-01-01", "end", "2026-12-07"));
        assertThat(DashboardDateRangePreset.resolve("lastYear", "date", MONDAY))
            .isEqualTo(Map.of("start", "2025-01-01", "end", "2025-12-31"));
    }

    @Test
    void shouldFillTimeBoundariesForDatetimeGranularity() {
        assertThat(DashboardDateRangePreset.resolve("today", "datetime", MONDAY))
            .isEqualTo(Map.of("start", "2026-12-07 00:00:00", "end", "2026-12-07 23:59:59"));
        assertThat(DashboardDateRangePreset.resolve("lastMonth", "datetime", MONDAY))
            .isEqualTo(Map.of("start", "2026-11-01 00:00:00", "end", "2026-11-30 23:59:59"));
    }

    @Test
    void shouldReturnNullForUnsupportedPreset() {
        assertThat(DashboardDateRangePreset.resolve("tomorrow", "date", MONDAY)).isNull();
        assertThat(DashboardDateRangePreset.resolve(null, "date", MONDAY)).isNull();
    }
}