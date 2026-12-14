package com.data.job.util;

import com.data.metadata.ColumnMeta;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 表分区规划器。
 * <p>
 * 根据分区列的最小值/最大值，把一张表按分区字段切分为若干互不重叠、完整覆盖的区间，
 * 供 {@code GenerateTableSelectSql} 生成分区 SQL，也供 {@code StreamJdbcInput} 在并发读取时
 * 让每个线程只读取自己的区间。
 *
 * <p>支持四种策略：
 * <ul>
 *   <li>数值列：按数值范围均分；</li>
 *   <li>日期时间列：按日期/时间范围均分，日期列按天切分，时间列按秒切分；</li>
 *   <li>数字字符串列：按数值范围均分，并按原始长度补零后以字符串字面量输出；</li>
 *   <li>普通字符串列：按首字符（0-9、a-z、A-Z）范围均分。</li>
 * </ul>
 *
 * <p>无法分区时（无最小值/最大值、类型不支持、区间为 0 等）返回空方案，由调用方回退为普通查询。
 */
public final class TablePartitionPlanner {

    private static final DateTimeFormatter DATE_TIME_FORMATTER =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private TablePartitionPlanner() {
    }

    /**
     * 查询分区列的最小值/最大值。
     *
     * @param conn           数据库连接
     * @param qualifiedTable 已带 schema 的表名
     * @param columnName     分区列
     * @return {@code [min, max]}；任一为空时返回 {@code null}
     */
    public static Object[] queryMinMax(Connection conn, String qualifiedTable, String columnName) throws SQLException {
        String sql = "SELECT MIN(" + columnName + "), MAX(" + columnName + ") FROM " + qualifiedTable;
        try (PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            if (rs.next()) {
                Object min = rs.getObject(1);
                Object max = rs.getObject(2);
                if (min == null || max == null || min.toString().isEmpty() || max.toString().isEmpty()) {
                    return null;
                }
                return new Object[]{min, max};
            }
        }
        return null;
    }

    /**
     * 查询分区列的统计信息：最小值、最大值、满足条件的行数和非空行数。
     *
     * <p>非空行数用于判断分区列是否存在 NULL。范围查询不会包含 NULL 行，调用方需要额外生成
     * {@code column IS NULL} 分区，避免用户指定可空字段作为分区字段时丢数据。</p>
     *
     * @param conn           数据库连接
     * @param qualifiedTable 已带 schema 的表名
     * @param columnName     分区列
     * @param condition      统计条件（如 where / 增量条件），为空时统计整表
     * @return 统计信息；查询失败或无结果时返回 {@code null}
     */
    public static Stats queryStats(Connection conn, String qualifiedTable, String columnName, String condition)
            throws SQLException {
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT MIN(").append(columnName).append("), MAX(").append(columnName)
            .append("), COUNT(*), COUNT(").append(columnName).append(") FROM ").append(qualifiedTable);
        if (condition != null && !condition.trim().isEmpty()) {
            sql.append(" WHERE ").append(condition);
        }
        try (PreparedStatement stmt = conn.prepareStatement(sql.toString());
             ResultSet rs = stmt.executeQuery()) {
            if (rs.next()) {
                return new Stats(rs.getObject(1), rs.getObject(2), rs.getLong(3), rs.getLong(4));
            }
        }
        return null;
    }

    /**
     * 判断列类型是否支持分区（用于未显式配置分区字段时的单列主键回退）。
     */
    public static boolean supports(ColumnMeta column) {
        return column != null && (isNumericType(column.getType()) || isStringType(column.getType()));
    }

    /**
     * 判断列类型是否支持作为显式配置的分区字段。
     *
     * <p>与主键回退相比额外支持日期时间列；日期时间分区需要方言字面量，只在明确配置时启用。</p>
     */
    public static boolean supportsPartitionField(ColumnMeta column) {
        return column != null
            && (isNumericType(column.getType()) || isTemporalType(column.getType()) || isStringType(column.getType()));
    }

    /**
     * 按行数和每分区行数生成分区方案。
     *
     * <p>分区数 = {@code ceil(rowCount / splitSize)}；行数不超过一个分区、或无法生成有效区间时返回空方案。</p>
     *
     * @param column    分区列
     * @param minValue  分区列最小值
     * @param maxValue  分区列最大值
     * @param rowCount  待读取行数
     * @param splitSize 每个分区的目标行数
     * @return 分区方案；不需要或不可分区时返回空方案
     */
    public static Plan planByRowCount(ColumnMeta column, Object minValue, Object maxValue,
                                      long rowCount, int splitSize) {
        return planByRowCount(column, minValue, maxValue, rowCount, splitSize, null);
    }

    /**
     * 按行数和每分区行数生成分区方案，并按数据库方言生成日期/时间字面量。
     *
     * @param dbType 数据库类型（如 ORACLE、SQLSERVER），用于日期时间字面量转换；可为 {@code null}
     */
    public static Plan planByRowCount(ColumnMeta column, Object minValue, Object maxValue,
                                      long rowCount, int splitSize, String dbType) {
        if (column == null || minValue == null || maxValue == null || rowCount <= 0 || splitSize <= 0) {
            return Plan.empty();
        }
        long partitionCount = rowCount / splitSize + (rowCount % splitSize == 0 ? 0 : 1);
        if (partitionCount <= 1) {
            return Plan.empty();
        }
        return plan(column, minValue, maxValue, (int) Math.min(Integer.MAX_VALUE, partitionCount), dbType);
    }

    /**
     * 生成分区方案。
     *
     * @param column         分区列
     * @param minValue       分区列最小值
     * @param maxValue       分区列最大值
     * @param partitionCount 期望分区数（实际分区数可能更少）
     * @return 分区方案；不可分区时返回空方案
     */
    public static Plan plan(ColumnMeta column, Object minValue, Object maxValue, int partitionCount) {
        return plan(column, minValue, maxValue, partitionCount, null);
    }

    /**
     * 生成分区方案，并按数据库方言生成日期/时间字面量。
     *
     * @param column         分区列
     * @param minValue       分区列最小值
     * @param maxValue       分区列最大值
     * @param partitionCount 期望分区数（实际分区数可能更少）
     * @param dbType         数据库类型（如 ORACLE、SQLSERVER），用于日期时间字面量转换；可为 {@code null}
     * @return 分区方案；不可分区时返回空方案
     */
    public static Plan plan(ColumnMeta column, Object minValue, Object maxValue, int partitionCount, String dbType) {
        if (column == null || minValue == null || maxValue == null || partitionCount <= 0) {
            return Plan.empty();
        }
        if (isNumericType(column.getType())) {
            return numericPlan(column, minValue.toString(), maxValue.toString(), partitionCount, false, 0);
        }
        if (isTemporalType(column.getType())) {
            return temporalPlan(column, minValue, maxValue, partitionCount, dbType);
        }
        if (isStringType(column.getType())) {
            String minStr = minValue.toString();
            String maxStr = maxValue.toString();
            if (isUnsignedInteger(minStr) && isUnsignedInteger(maxStr) && minStr.length() == maxStr.length()) {
                Plan numericPlan = numericPlan(column, minStr, maxStr, partitionCount, true, minStr.length());
                if (numericPlan.isPartitionable()) {
                    return numericPlan;
                }
            }
            return charPlan(column, minStr, maxStr, partitionCount);
        }
        return Plan.empty();
    }

    /**
     * 判断是否为数值类型。
     */
    public static boolean isNumericType(String type) {
        if (type == null) {
            return false;
        }
        String typeUpper = type.toUpperCase();
        return typeUpper.contains("INT") || typeUpper.contains("NUM")
            || typeUpper.contains("DECIMAL") || typeUpper.contains("FLOAT")
            || typeUpper.contains("DOUBLE") || typeUpper.contains("REAL");
    }

    /**
     * 判断是否为日期/时间类型（DATE、DATETIME、TIMESTAMP 等）。
     */
    public static boolean isTemporalType(String type) {
        if (type == null) {
            return false;
        }
        String typeUpper = type.toUpperCase();
        // 纯 TIME 列与日期列的比较语义不同，暂不纳入分区；DATE / DATETIME / TIMESTAMP 均可按天或按秒切分
        return typeUpper.contains("DATE") || typeUpper.contains("TIMESTAMP");
    }

    /**
     * 判断是否为字符串类型。
     */
    public static boolean isStringType(String type) {
        if (type == null) {
            return false;
        }
        String typeUpper = type.toUpperCase();
        return typeUpper.contains("CHAR") || typeUpper.contains("TEXT")
            || typeUpper.contains("VARCHAR") || typeUpper.contains("STRING");
    }

    private static Plan numericPlan(ColumnMeta column, String minText, String maxText,
                                    int partitionCount, boolean quoted, int padWidth) {
        BigDecimal min = toBigDecimal(minText);
        BigDecimal max = toBigDecimal(maxText);
        if (min == null || max == null) {
            return Plan.empty();
        }
        BigDecimal range = max.subtract(min);
        if (range.signum() <= 0) {
            return Plan.empty();
        }

        // 实际分区数不超过区间可容纳的整数个数，避免生成大量空区间；range 为 2 时可容纳 1、2、3 三个整数
        int count = partitionCount;
        if (range.compareTo(BigDecimal.valueOf(partitionCount)) < 0) {
            count = Math.max(1, range.intValue() + 1);
        }
        BigDecimal partitionSize = range.divide(BigDecimal.valueOf(count), 0, RoundingMode.FLOOR);
        if (partitionSize.signum() <= 0) {
            partitionSize = BigDecimal.ONE;
        }

        List<Range> ranges = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            BigDecimal start = min.add(partitionSize.multiply(BigDecimal.valueOf(i)));
            boolean last = i == count - 1;
            BigDecimal end = last ? max : start.add(partitionSize);
            ranges.add(new Range(formatLiteral(start, quoted, padWidth),
                formatLiteral(end, quoted, padWidth), last));
        }
        return new Plan(column, ranges);
    }

    private static Plan charPlan(ColumnMeta column, String minStr, String maxStr, int partitionCount) {
        if (minStr.isEmpty() || maxStr.isEmpty()) {
            return Plan.empty();
        }
        char minChar = minStr.charAt(0);
        char maxChar = maxStr.charAt(0);
        // 数字+小写字母与数字+大写字母分别使用各自的编码空间，避免区间跨度过大
        if (isValidCharRange(minChar) && isValidCharRange(maxChar)) {
            int minVal = charToNumericValue(minChar);
            int maxVal = charToNumericValue(maxChar);
            int charRange = maxVal - minVal;
            if (charRange <= 0) {
                return Plan.empty();
            }

            int count = Math.min(partitionCount, charRange);
            int partitionSize = Math.max(1, charRange / count);

            List<Range> ranges = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int startVal = minVal + i * partitionSize;
                int endVal = startVal + partitionSize;
                // 首区间从首字符开始，避免 min 为多字符串时漏掉同首字符的较短字符串
                String start = String.valueOf(numericValueToChar(startVal));
                boolean last = i == count - 1;
                String end = last ? maxStr : String.valueOf(numericValueToChar(endVal));
                ranges.add(new Range(quote(start), quote(end), last));
            }
            return new Plan(column, ranges);
        }
        if (isUpperOrDigit(minChar) && isUpperOrDigit(maxChar)) {
            return upperCharPlan(column, minChar, maxChar, maxStr, partitionCount);
        }
        return Plan.empty();
    }

    private static Plan upperCharPlan(ColumnMeta column, char minChar, char maxChar, String maxStr, int partitionCount) {
        int minVal = upperOrDigitToNumericValue(minChar);
        int maxVal = upperOrDigitToNumericValue(maxChar);
        int charRange = maxVal - minVal;
        if (charRange <= 0) {
            return Plan.empty();
        }

        int count = Math.min(partitionCount, charRange);
        int partitionSize = Math.max(1, charRange / count);

        List<Range> ranges = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int startVal = minVal + i * partitionSize;
            int endVal = startVal + partitionSize;
            String start = String.valueOf(numericValueToUpperChar(startVal));
            boolean last = i == count - 1;
            String end = last ? maxStr : String.valueOf(numericValueToUpperChar(endVal));
            ranges.add(new Range(quote(start), quote(end), last));
        }
        return new Plan(column, ranges);
    }

    /**
     * 日期/时间列分区：按时间范围均分，日期列按天切分，时间列按秒切分。
     *
     * <p>最后一个区间使用 {@code max + 1 个最小单位} 作为右开边界，避免时间值带小数秒时
     * 使用 {@code <= max} 截断导致最后一条数据被漏掉。</p>
     */
    private static Plan temporalPlan(ColumnMeta column, Object minValue, Object maxValue,
                                     int partitionCount, String dbType) {
        Long minMillis = toEpochMillis(minValue);
        Long maxMillis = toEpochMillis(maxValue);
        if (minMillis == null || maxMillis == null || maxMillis <= minMillis) {
            return Plan.empty();
        }
        boolean dateOnly = isDateOnlyType(column.getType());
        long unitMillis = dateOnly ? 24L * 60 * 60 * 1000 : 1000L;
        long range = maxMillis - minMillis;
        int maxByPrecision = (int) Math.max(1, range / unitMillis);
        int count = Math.max(1, Math.min(partitionCount, maxByPrecision));
        long step = Math.max(unitMillis, (range / count) / unitMillis * unitMillis);

        List<Range> ranges = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            long start = minMillis + step * i;
            long end = minMillis + step * (i + 1);
            boolean last = i == count - 1;
            if (last) {
                end = maxMillis + unitMillis;
            }
            ranges.add(new Range(formatTemporal(start, dateOnly, dbType),
                formatTemporal(end, dateOnly, dbType), false));
        }
        return new Plan(column, ranges);
    }

    private static boolean isDateOnlyType(String type) {
        if (type == null) {
            return false;
        }
        String typeUpper = type.toUpperCase();
        // DATETIME / TIMESTAMP 包含 TIME，按时间类型处理；纯 DATE 按天切分
        return typeUpper.contains("DATE") && !typeUpper.contains("TIME");
    }

    /**
     * 将 JDBC 返回的最小值/最大值转换为 epoch 毫秒。
     */
    private static Long toEpochMillis(Object value) {
        if (value == null) {
            return null;
        }
        ZoneId zone = ZoneId.systemDefault();
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.getTime();
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli();
        }
        if (value instanceof java.util.Date date) {
            return date.getTime();
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.atZone(zone).toInstant().toEpochMilli();
        }
        if (value instanceof LocalDate date) {
            return date.atStartOfDay(zone).toInstant().toEpochMilli();
        }
        if (value instanceof OffsetDateTime dateTime) {
            return dateTime.toInstant().toEpochMilli();
        }
        if (value instanceof ZonedDateTime dateTime) {
            return dateTime.toInstant().toEpochMilli();
        }
        if (value instanceof Instant instant) {
            return instant.toEpochMilli();
        }
        if (value instanceof Number number) {
            return number.longValue();
        }

        String text = value.toString().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Timestamp.valueOf(text).getTime();
        } catch (IllegalArgumentException ignored) {
            // 非 "yyyy-MM-dd HH:mm:ss[.f]" 格式，继续尝试 ISO 格式
        }
        try {
            return LocalDateTime.parse(text.replace(' ', 'T'), DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                .atZone(zone)
                .toInstant()
                .toEpochMilli();
        } catch (Exception ignored) {
            // 非日期时间格式，继续尝试纯日期
        }
        try {
            return LocalDate.parse(text).atStartOfDay(zone).toInstant().toEpochMilli();
        } catch (Exception ignored) {
            // 非日期格式，放弃解析
        }
        return null;
    }

    /**
     * 按数据库方言生成日期/时间字面量。
     *
     * <p>Oracle/DM 的 {@code DATE} 受 NLS_DATE_FORMAT 影响，SQL Server 不支持标准
     * {@code DATE '...'} 字面量，因此需要显式转换；其余数据库使用标准带引号字符串。</p>
     */
    private static String formatTemporal(long epochMillis, boolean dateOnly, String dbType) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDateTime dateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), zone);
        String db = dbType == null ? "" : dbType.toUpperCase();
        if (dateOnly) {
            String text = dateTime.toLocalDate().toString();
            if (db.contains("ORACLE") || db.equals("DM")) {
                return "TO_DATE('" + text + "', 'YYYY-MM-DD')";
            }
            if (db.contains("SQLSERVER")) {
                return "CAST('" + text + "' AS date)";
            }
            return quote(text);
        }
        String text = dateTime.format(DATE_TIME_FORMATTER);
        if (db.contains("ORACLE") || db.equals("DM")) {
            return "TO_TIMESTAMP('" + text + "', 'YYYY-MM-DD HH24:MI:SS')";
        }
        if (db.contains("SQLSERVER")) {
            return "CAST('" + text + "' AS datetime2)";
        }
        return quote(text);
    }

    private static boolean isUnsignedInteger(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidCharRange(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z');
    }

    private static boolean isUpperOrDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z');
    }

    private static int upperOrDigitToNumericValue(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        return 10 + (c - 'A');
    }

    private static char numericValueToUpperChar(int value) {
        if (value >= 0 && value <= 9) {
            return (char) ('0' + value);
        }
        if (value >= 10 && value <= 35) {
            return (char) ('A' + (value - 10));
        }
        return '0';
    }

    private static int charToNumericValue(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        return 10 + (c - 'a');
    }

    private static char numericValueToChar(int value) {
        if (value >= 0 && value <= 9) {
            return (char) ('0' + value);
        }
        if (value >= 10 && value <= 35) {
            return (char) ('a' + (value - 10));
        }
        return '0';
    }

    private static BigDecimal toBigDecimal(String text) {
        try {
            return new BigDecimal(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String formatLiteral(BigDecimal value, boolean quoted, int padWidth) {
        String text;
        if (quoted && padWidth > 0) {
            text = String.format("%0" + padWidth + "d", value.toBigInteger());
        } else {
            text = value.stripTrailingZeros().toPlainString();
        }
        return quoted ? quote(text) : text;
    }

    private static String quote(String text) {
        return "'" + text + "'";
    }

    /**
     * 分区列统计信息。
     */
    public static final class Stats {

        private final Object min;
        private final Object max;
        private final long count;
        private final long nonNullCount;

        public Stats(Object min, Object max, long count) {
            this(min, max, count, count);
        }

        public Stats(Object min, Object max, long count, long nonNullCount) {
            this.min = min;
            this.max = max;
            this.count = count;
            this.nonNullCount = nonNullCount;
        }

        public Object getMin() {
            return min;
        }

        public Object getMax() {
            return max;
        }

        public long getCount() {
            return count;
        }

        /**
         * 分区列 NULL 行数；范围查询不包含 NULL，调用方可据此补一个 {@code column IS NULL} 分区。
         */
        public long getNullCount() {
            return Math.max(0, count - nonNullCount);
        }

        public boolean hasNulls() {
            return getNullCount() > 0;
        }

        public boolean hasRange() {
            return min != null && max != null
                && !min.toString().isEmpty() && !max.toString().isEmpty();
        }
    }

    /**
     * 分区方案。
     */
    public static final class Plan {

        private static final Plan EMPTY = new Plan(null, Collections.emptyList());

        private final ColumnMeta column;
        private final List<Range> ranges;

        private Plan(ColumnMeta column, List<Range> ranges) {
            this.column = column;
            this.ranges = ranges;
        }

        public static Plan empty() {
            return EMPTY;
        }

        public boolean isPartitionable() {
            return column != null && !ranges.isEmpty();
        }

        public int size() {
            return ranges.size();
        }

        public String getColumnName() {
            return column == null ? null : column.getName();
        }

        /**
         * 获取指定分区的谓词；索引越界时返回 {@code null}。
         */
        public String predicate(int index) {
            if (!isPartitionable() || index < 0 || index >= ranges.size()) {
                return null;
            }
            return ranges.get(index).toPredicate(column.getName());
        }
    }

    /**
     * 单个分区区间，左闭右开（最后一个区间右闭）。
     */
    private static final class Range {

        private final String start;
        private final String end;
        private final boolean endInclusive;

        private Range(String start, String end, boolean endInclusive) {
            this.start = start;
            this.end = end;
            this.endInclusive = endInclusive;
        }

        private String toPredicate(String columnName) {
            return columnName + " >= " + start + " AND " + columnName
                + (endInclusive ? " <= " : " < ") + end;
        }
    }
}
