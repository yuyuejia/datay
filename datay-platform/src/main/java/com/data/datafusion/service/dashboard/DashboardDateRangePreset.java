package com.data.datafusion.service.dashboard;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 日期范围筛选器的动态默认值预设解析。
 *
 * <p>前端加载看板时会按浏览器本地日期解析；这里的实现用于服务端回退，
 * 保证 API / 嵌入页在调用方未传筛选值时也能得到一致的相对时间范围。
 */
public final class DashboardDateRangePreset {

    public static final String TODAY = "today";
    public static final String YESTERDAY = "yesterday";
    public static final String LAST_7_DAYS = "last7Days";
    public static final String LAST_30_DAYS = "last30Days";
    public static final String THIS_WEEK = "thisWeek";
    public static final String LAST_WEEK = "lastWeek";
    public static final String THIS_MONTH = "thisMonth";
    public static final String LAST_MONTH = "lastMonth";
    public static final String THIS_YEAR = "thisYear";
    public static final String LAST_YEAR = "lastYear";

    public static final Set<String> PRESETS = Set.of(
        TODAY,
        YESTERDAY,
        LAST_7_DAYS,
        LAST_30_DAYS,
        THIS_WEEK,
        LAST_WEEK,
        THIS_MONTH,
        LAST_MONTH,
        THIS_YEAR,
        LAST_YEAR
    );

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private DashboardDateRangePreset() {}

    public static boolean isSupported(String preset) {
        return preset != null && PRESETS.contains(preset);
    }

    /**
     * 按指定参考日期解析动态默认值。
     *
     * @param preset      预设标识
     * @param granularity 日期粒度：date / datetime
     * @param reference   参考日期（通常是“今天”）
     * @return 日期区间；未知预设返回 null
     */
    public static Map<String, String> resolve(String preset, String granularity, LocalDate reference) {
        if (!isSupported(preset) || reference == null) {
            return null;
        }
        LocalDate start;
        LocalDate end;
        switch (preset) {
            case TODAY -> {
                start = reference;
                end = reference;
            }
            case YESTERDAY -> {
                start = reference.minusDays(1);
                end = start;
            }
            case LAST_7_DAYS -> {
                start = reference.minusDays(6);
                end = reference;
            }
            case LAST_30_DAYS -> {
                start = reference.minusDays(29);
                end = reference;
            }
            case THIS_WEEK -> {
                start = reference.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                end = reference;
            }
            case LAST_WEEK -> {
                LocalDate thisMonday = reference.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                start = thisMonday.minusWeeks(1);
                end = thisMonday.minusDays(1);
            }
            case THIS_MONTH -> {
                start = reference.withDayOfMonth(1);
                end = reference;
            }
            case LAST_MONTH -> {
                start = reference.minusMonths(1).withDayOfMonth(1);
                end = reference.withDayOfMonth(1).minusDays(1);
            }
            case THIS_YEAR -> {
                start = reference.withDayOfYear(1);
                end = reference;
            }
            case LAST_YEAR -> {
                start = reference.minusYears(1).withDayOfYear(1);
                end = reference.withDayOfYear(1).minusDays(1);
            }
            default -> {
                return null;
            }
        }
        return buildRange(start, end, granularity);
    }

    private static Map<String, String> buildRange(LocalDate start, LocalDate end, String granularity) {
        Map<String, String> range = new LinkedHashMap<>();
        if (DashboardSpecValidator.DATE_GRANULARITY_DATETIME.equals(granularity)) {
            range.put("start", start.format(DATE_FORMAT) + " 00:00:00");
            range.put("end", end.format(DATE_FORMAT) + " 23:59:59");
        } else {
            range.put("start", start.format(DATE_FORMAT));
            range.put("end", end.format(DATE_FORMAT));
        }
        return range;
    }
}