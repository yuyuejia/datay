package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.datasource.DataSourceConnection;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.QueryResult;
import com.data.datasource.provider.influxdb.InfluxDbConnection;
import com.data.job.ComponentRegister;
import com.data.job.DatasourceInfo;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.AllDataType;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * InfluxDB 数据输入组件（非 JDBC）。
 *
 * <p>从 InfluxDB 读取数据点：默认按数据源 Schema（Bucket/Database）与 measurement 构建查询，
 * 也可直接填写 Flux（2.x）、InfluxQL（1.x）或 SQL / InfluxQL（3.x）语句。结果按 {@code batchSize} 分批以 JSON 数组
 * 向下游传递，并携带 measurement 名与表元数据（供下游自动建表）。
 *
 * <p>{@code syncMode} 支持全量同步（{@code full}）与增量同步（{@code incremental}）；增量模式按
 * {@code incrColumn}（默认 {@code time}）只读取字段值大于上次水位的记录，水位
 * （{@code <组件ID>.lastIncrValue.<measurement>}）随批次写入 FlowFile 状态并由引擎持久化。
 * 推荐使用时间列 {@code time}（1.x/2.x/3.x 均支持）；3.x / 1.x 也支持数值或字符串字段。
 * 全量与增量模式均可配置起始 {@code start} / 结束 {@code stop} 时间，两者均留空时同步所有数据；
 * 首次执行没有水位时按全量/时间窗口查询，之后从上次水位续跑。
 */
@ComponentRegister(
    value = "InfluxDBInput",
    name = "InfluxDB 输入",
    group = "数据输入",
    desc = "从 InfluxDB 读取数据点（默认按 Bucket/measurement 构建 Flux/InfluxQL，或直接填写查询语句），支持增量同步与字段选择，分批向下游传递。",
    order = 72
)
public class InfluxDBInput extends FlowComponent {

    private static final Pattern NUMERIC_VALUE = Pattern.compile("^-?\\d+(\\.\\d+)?([eE][+-]?\\d+)?$");
    private static final Pattern RELATIVE_DURATION = Pattern.compile("^-?\\d+[a-zA-Z]+$");

    private DatasourceInfo datasource;
    private String measurement;
    private String query;
    private String syncMode;
    private String start;
    private String stop;
    /** 兼容旧配置：为 true 时忽略 start/stop，读取全部时间范围；start/stop 均为空时同样读取全部数据。 */
    private boolean allTime;
    private int batchSize = 1000;
    /**
     * 增量字段。增量模式下为空时默认 {@code time}；推荐填 {@code time}（按时间水位增量），
     * 3.x / 1.x 也可填写数值或字符串字段。
     */
    private String incrColumn;
    /**
     * 要同步的字段（tag / field）配置。为空时同步全部字段。
     * <p>支持字符串数组、{@code [{name: "..."}]} 对象数组、JSON 数组字符串或逗号分隔字符串。</p>
     */
    private Object fields;
    /** 解析后的字段列表，保留用户选择顺序并按原始大小写去重。 */
    private List<String> selectedFields = List.of();

    public InfluxDBInput() {
        setType(ComponentType.SOURCE);
    }

    @Override
    public void execute(FlowFile flowFile) {
        if (flowFile.getAttribute("_end") != null) {
            return;
        }
        if (datasource == null) {
            throw new IllegalArgumentException("InfluxDBInput 未配置数据源");
        }
        String bucket = datasource.getDbschema();
        String measurementName = measurement == null ? null : measurement.trim();
        String incrField = resolveIncrField();
        // 自定义查询且未填写 measurement 时，以 _all 作为水位维度，保证同一任务多次执行使用同一个状态 key。
        String watermarkTable = measurementName == null || measurementName.isEmpty() ? "_all" : measurementName;
        String statusKey = incrField == null ? null : "lastIncrValue." + watermarkTable;
        Object lastValue = statusKey == null ? null : getStatus(statusKey);

        try (DataSourceConnection connection = DataSourceProviderFactory.connect(this.datasource)) {
            if (!(connection instanceof InfluxDbConnection influx)) {
                throw new IllegalStateException(
                    "InfluxDBInput 需要 InfluxDB 数据源，实际类型: " + datasource.getType()
                );
            }
            boolean customQuery = query != null && !query.trim().isEmpty();
            List<String> projectionFields = List.of();
            if (!selectedFields.isEmpty()) {
                if (customQuery) {
                    // 自定义查询的字段由查询语句决定，避免再叠加字段选择造成结果和元数据不一致
                    logInfo("已配置自定义查询，忽略字段选择配置");
                } else if ("2".equals(influx.getVersion())) {
                    throw new IllegalArgumentException(
                        "InfluxDB 2.x 自动查询暂不支持字段选择，请填写自定义 Flux 查询并在查询中保留所需字段"
                    );
                } else {
                    projectionFields = resolveProjectionFields(influx.getVersion(), incrField);
                    logInfo("字段选择: " + projectionFields);
                }
            }
            if (incrField != null) {
                if (lastValue == null) {
                    logInfo(
                        "增量同步，measurement: " + watermarkTable + "，增量字段: " + incrField + "，首次执行（无水位），读取全部/当前时间窗口数据"
                    );
                } else {
                    logInfo(
                        "增量同步，measurement: " +
                        watermarkTable +
                        "，增量字段: " +
                        incrField +
                        "，上次水位: " +
                        lastValue
                    );
                }
            }
            String statement = buildStatement(influx, bucket, measurementName, incrField, lastValue, projectionFields);
            logInfo("执行 InfluxDB 查询: " + statement);

            QueryResult result = influx.executeQuery(statement, null, 0);
            List<Map<String, Object>> rows = result.getRows();
            if (incrField != null) {
                // 统一按增量字段升序后处理：查询可能按 time 返回（数值/字符串增量字段无序）
                // 或自定义查询未排序，排序后逐批推进的水位才是单调递增的，避免中断恢复时跳过早先批次之后的小值。
                rows = new ArrayList<>(rows);
                rows.sort((left, right) ->
                    compareIncrValuesForSort(
                        incrField,
                        findIncrValue(left, incrField),
                        findIncrValue(right, incrField)
                    )
                );
            }
            String table = resolveTableName(result, measurementName);
            logInfo("读取到 " + rows.size() + " 条数据点，measurement: " + table);

            TableMeta tableMeta = null;
            Map<String, String> columnRenames = Map.of();
            if (table != null) {
                try {
                    // 3.x 查询使用连接默认数据库（influx.database / Schema），表元数据也要取同一数据库。
                    String metadataSchema = "3".equals(influx.getVersion()) ? null : bucket;
                    tableMeta = influx.getTableMeta(metadataSchema, table);
                } catch (Exception e) {
                    logInfo("读取表元数据失败（忽略）：" + e.getMessage());
                }
                tableMeta = resolveTableMeta(result, table, tableMeta, projectionFields);
                // InfluxDB 列名区分大小写，而 DuckDB/MySQL 等关系型目标库不区分；
                // 冲突列改名后，表元数据和输出数据必须使用同一套列名。
                columnRenames = renameCaseConflictColumns(tableMeta);
                if (!columnRenames.isEmpty()) {
                    logInfo(
                        "表 " + table + " 存在仅大小写不同的列，已自动重命名（保留首个列名）：" + columnRenames
                    );
                }
            }

            int effectiveBatch = batchSize <= 0 ? 1000 : batchSize;
            int sentRows = 0;
            Object watermark = lastValue;
            List<Map<String, Object>> batch = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> row = rows.get(i);
                Object current = null;
                if (incrField != null) {
                    current = findIncrValue(row, incrField);
                    if (lastValue != null && (current == null || compareIncrValues(incrField, current, lastValue) <= 0)) {
                        continue;
                    }
                    if (current != null && isAfter(current, incrField, watermark)) {
                        watermark = canonicalIncrValue(incrField, current);
                    }
                }
                batch.add(row);
                if (
                    batch.size() >= effectiveBatch &&
                    (incrField == null || isEndOfIncrGroup(rows, i, incrField, current))
                ) {
                    // 同一增量值的记录不拆到不同批次：只有整组发送后才推进到该值，
                    // 避免组内部分记录已提交、其余记录因中断恢复后满足 > 水位被跳过。
                    updateWatermarkStatus(flowFile, statusKey, watermark);
                    sendRecords(batch, table, tableMeta, flowFile, columnRenames);
                    sentRows += batch.size();
                    batch = new ArrayList<>();
                }
            }
            if (!batch.isEmpty()) {
                updateWatermarkStatus(flowFile, statusKey, watermark);
                sendRecords(batch, table, tableMeta, flowFile, columnRenames);
                sentRows += batch.size();
            }
            if (sentRows == 0) {
                sendRecords(new ArrayList<>(), table, tableMeta, flowFile, columnRenames);
            }
            if (incrField != null && watermark != null) {
                logInfo("增量同步水位: " + statusKey + " = " + watermark);
            }
            logInfo("读取到 " + rows.size() + " 条数据点，发送 " + sentRows + " 条，measurement: " + table);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            logError("读取 InfluxDB 失败：" + e.getMessage());
            throw new RuntimeException("读取 InfluxDB 失败", e);
        }
    }

    /** 解析同步模式与增量字段；兼容未配置 syncMode 的旧任务（填写 incrColumn 即增量同步）。 */
    private String resolveIncrField() {
        String column = incrColumn == null ? "" : incrColumn.trim();
        String mode = syncMode == null ? "" : syncMode.trim();
        if ("full".equalsIgnoreCase(mode)) {
            return null;
        }
        if ("incremental".equalsIgnoreCase(mode)) {
            return column.isEmpty() ? "time" : column;
        }
        return column.isEmpty() ? null : column;
    }

    private void updateWatermarkStatus(FlowFile flowFile, String statusKey, Object watermark) {
        if (flowFile == null || statusKey == null || watermark == null) {
            return;
        }
        // Component.getStatus 会拼接组件 ID 前缀，FlowFile 状态保存的是完整 key，这里同样拼接。
        flowFile.setStatus(getId() + "." + statusKey, canonicalString(watermark));
    }

    /**
     * 计算自动查询需要返回的字段。
     *
     * <p>保留用户选择顺序；为保证增量同步可用，自动补充增量字段。3.x SQL 不会自动返回
     * {@code time}，需显式加入投影；InfluxQL（1.x）查询结果始终包含 {@code time}，
     * 不能把 time 当作普通字段放入 SELECT。
     * 未选择任何字段时返回空列表，表示沿用 {@code SELECT *}。</p>
     */
    private List<String> resolveProjectionFields(String version, String incrField) {
        if (selectedFields.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> names = new LinkedHashSet<>(selectedFields);
        if (!"1".equals(version)) {
            names.add("time");
        }
        if (incrField != null && !incrField.trim().isEmpty()) {
            String column = incrField.trim();
            if (!isTimeIncrColumn(column)) {
                names.add(column);
            }
        }
        return new ArrayList<>(names);
    }

    /** 生成 SELECT 投影列；字段为空时返回 {@code *}。 */
    private static String projectionFieldsClause(List<String> projectionFields, boolean sqlIdentifiers) {
        if (projectionFields == null || projectionFields.isEmpty()) {
            return "*";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < projectionFields.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            String column = projectionFields.get(i);
            sb.append(sqlIdentifiers ? sqlIdentifier(column) : influxQlIdentifier(column));
        }
        return sb.toString();
    }

    private String buildStatement(
        InfluxDbConnection influx,
        String bucket,
        String measurementName,
        String incrField,
        Object lastValue,
        List<String> projectionFields
    ) {
        if (query != null && !query.trim().isEmpty()) {
            // 自定义查询保持 SQL/Flux/InfluxQL 原样，增量过滤在读取结果后按 incrColumn 完成
            return query.trim();
        }
        String version = influx.getVersion();
        if ("3".equals(version)) {
            if (measurementName == null || measurementName.isEmpty()) {
                throw new IllegalArgumentException("InfluxDB 3.x 需要指定 measurement（表名），或直接填写 SQL / InfluxQL 查询语句");
            }
            StringBuilder sb = new StringBuilder();
            sb
                .append("SELECT ")
                .append(projectionFieldsClause(projectionFields, true))
                .append(" FROM ")
                .append(sqlIdentifier(measurementName));
            List<String> conditions = new ArrayList<>();
            if (incrField != null && lastValue != null) {
                // 已有水位时以水位作为下界，不再叠加 start 初始窗口，避免任务暂停超过窗口后漏数据
                if (!allTime) {
                    String stopCondition = buildV3TimeCondition("<=", stop);
                    if (stopCondition != null) {
                        conditions.add(stopCondition);
                    }
                }
                if (isTimeIncrColumn(incrField)) {
                    conditions.add("time > " + formatSqlLiteral("time", lastValue));
                } else {
                    conditions.add(
                        sqlIdentifier(incrField) + " > " + formatSqlLiteral(incrField, lastValue)
                    );
                }
            } else {
                String timeCondition = buildV3TimeCondition();
                if (timeCondition != null && !timeCondition.isEmpty()) {
                    conditions.add(timeCondition);
                }
            }
            if (!conditions.isEmpty()) {
                sb.append(" WHERE ").append(String.join(" AND ", conditions));
            }
            sb.append(" ORDER BY time");
            return sb.toString();
        }
        if ("1".equals(version)) {
            String tableRef = measurementName == null || measurementName.isEmpty()
                ? "/.*/"
                : influxQlIdentifier(measurementName);
            List<String> conditions = new ArrayList<>();
            if (incrField != null && lastValue != null) {
                String column = isTimeIncrColumn(incrField) ? "time" : influxQlIdentifier(incrField);
                conditions.add(
                    column + " > " + formatInfluxQlLiteral(incrField, lastValue)
                );
                if (!allTime) {
                    addInfluxQlTimeCondition(conditions, "<=", stop);
                }
            } else if (!allTime) {
                addInfluxQlTimeCondition(conditions, ">=", start);
                addInfluxQlTimeCondition(conditions, "<=", stop);
            }
            StringBuilder sb = new StringBuilder("SELECT ")
                .append(projectionFieldsClause(projectionFields, false))
                .append(" FROM ")
                .append(tableRef);
            if (!conditions.isEmpty()) {
                sb.append(" WHERE ").append(String.join(" AND ", conditions));
            }
            return sb.toString();
        }
        if (bucket == null || bucket.trim().isEmpty()) {
            throw new IllegalArgumentException("InfluxDB 2.x 需要配置数据源 Schema（Bucket），或直接填写 Flux 查询语句");
        }
        if (incrField != null && lastValue != null && !isTimeIncrColumn(incrField)) {
            throw new IllegalArgumentException(
                "InfluxDB 2.x 自动生成查询仅支持按 time 增量同步；如需按其他字段增量，请填写自定义 Flux 查询并在结果中包含该字段"
            );
        }
        String timeWatermark =
            incrField != null && lastValue != null && isTimeIncrColumn(incrField)
                ? canonicalString(canonicalIncrValue("time", lastValue))
                : null;
        StringBuilder sb = new StringBuilder();
        sb.append("from(bucket: ").append(fluxString(bucket.trim())).append(")\n");
        sb.append("  |> range(start: ");
        if (timeWatermark != null) {
            sb.append(fluxTimeLiteral(timeWatermark));
            if (!allTime && hasText(stop)) {
                sb.append(", stop: ").append(fluxTimeArgument(stop));
            }
        } else if (allTime) {
            // Flux 的 start: 0 表示从 Unix 纪元读取全部数据
            sb.append("0");
        } else {
            // 未设置起始时间时从 Unix 纪元开始，只设置结束时间也能读取历史数据
            sb.append(hasText(start) ? fluxTimeArgument(start) : "0");
            if (hasText(stop)) {
                sb.append(", stop: ").append(fluxTimeArgument(stop));
            }
        }
        sb.append(")\n");
        if (measurementName != null && !measurementName.isEmpty()) {
            sb.append("  |> filter(fn: (r) => r._measurement == ").append(fluxString(measurementName)).append(")\n");
        }
        if (timeWatermark != null) {
            // range 的起始时间是包含边界，额外过滤 > 上次水位，避免重复读取边界数据
            sb.append("  |> filter(fn: (r) => r._time > ").append(fluxTimeLiteral(timeWatermark)).append(")\n");
        }
        return sb.toString();
    }

    private static String buildV3TimeCondition(String operator, String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        return "time " + operator + " " + sqlString(canonicalString(canonicalIncrValue("time", trimmed)));
    }

    /** 3.x SQL 时间条件：支持 -30d/-1h 等相对时间与 ISO 时间字面量。 */
    private String buildV3TimeCondition() {
        if (allTime) {
            return null;
        }
        List<String> conditions = new ArrayList<>();
        String startCondition = v3TimeCondition(">=", start);
        if (startCondition != null) {
            conditions.add(startCondition);
        }
        String stopCondition = v3TimeCondition("<=", stop);
        if (stopCondition != null) {
            conditions.add(stopCondition);
        }
        return String.join(" AND ", conditions);
    }

    private static String v3TimeCondition(String operator, String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        java.util.regex.Matcher matcher = Pattern.compile("^-(\\d+)([smhdw])$")
            .matcher(trimmed.toLowerCase());
        if (matcher.matches()) {
            String amount = matcher.group(1);
            String unit;
            switch (matcher.group(2)) {
                case "s":
                    unit = "seconds";
                    break;
                case "m":
                    unit = "minutes";
                    break;
                case "h":
                    unit = "hours";
                    break;
                case "w":
                    unit = "weeks";
                    break;
                default:
                    unit = "days";
                    break;
            }
            return "time " + operator + " now() - INTERVAL '" + amount + " " + unit + "'";
        }
        return buildV3TimeCondition(operator, trimmed);
    }

    private static String sqlIdentifier(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static String sqlString(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private static String influxQlIdentifier(String value) {
        return "\"" + value.replace("\"", "\\\"") + "\"";
    }

    private static String influxQlString(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    private static void addInfluxQlTimeCondition(List<String> conditions, String operator, String value) {
        if (!hasText(value)) {
            return;
        }
        conditions.add("time " + operator + " " + influxQlTimeLiteral(value));
    }

    /** InfluxQL 时间字面量：相对时长转为 now() - 30d，绝对时间转为带引号字符串。 */
    private static String influxQlTimeLiteral(String value) {
        String trimmed = value.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        if (RELATIVE_DURATION.matcher(trimmed).matches()) {
            if (trimmed.startsWith("-") || trimmed.startsWith("+")) {
                return "now() " + trimmed.charAt(0) + " " + trimmed.substring(1);
            }
            return "now() + " + trimmed;
        }
        if (trimmed.toLowerCase().startsWith("now(")) {
            return trimmed;
        }
        return influxQlString(trimmed);
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static String fluxString(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** Flux range 的起止时间：保留 -30d 等相对时长，绝对时间转成 time(v: "...")。 */
    private static String fluxTimeArgument(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        if (trimmed.isEmpty()) {
            return trimmed;
        }
        if (RELATIVE_DURATION.matcher(trimmed).matches()) {
            return trimmed;
        }
        if (trimmed.startsWith("now(") || trimmed.startsWith("time(")) {
            return trimmed;
        }
        if (trimmed.matches("^\\d{4}-\\d{2}-\\d{2}.*")) {
            return fluxTimeLiteral(canonicalString(canonicalIncrValue("time", trimmed)));
        }
        return trimmed;
    }

    private static String fluxTimeLiteral(String canonicalTime) {
        return "time(v: " + fluxString(canonicalTime) + ")";
    }

    private static boolean isTimeIncrColumn(String incrField) {
        return "time".equalsIgnoreCase(incrField) || "_time".equalsIgnoreCase(incrField);
    }

    private static Object findIncrValue(Map<String, Object> row, String incrField) {
        if (row == null) {
            return null;
        }
        Object value = rowValue(row, incrField);
        if (value != null) {
            return value;
        }
        if (isTimeIncrColumn(incrField)) {
            value = rowValue(row, "time");
            if (value != null) {
                return value;
            }
            return rowValue(row, "_time");
        }
        return null;
    }

    /** 读取查询结果行中的列值，兼容大小写不一致的列名。 */
    private static Object rowValue(Map<String, Object> row, String column) {
        if (row == null || column == null) {
            return null;
        }
        if (row.containsKey(column)) {
            return row.get(column);
        }
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(column)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** 把增量值归一化为可持久化的字符串；时间统一转成 UTC Instant 字符串，避免时区/格式差异。 */
    private static String canonicalIncrValue(String incrField, Object value) {
        if (value == null) {
            return null;
        }
        if (isTimeIncrColumn(incrField)) {
            String text = String.valueOf(value).trim();
            Instant instant = parseInstant(text);
            return instant != null ? instant.toString() : text;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        return String.valueOf(value).trim();
    }

    private static String canonicalString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static boolean isAfter(Object current, String incrField, Object previous) {
        if (current == null) {
            return false;
        }
        if (previous == null) {
            return true;
        }
        return compareIncrValues(incrField, current, previous) > 0;
    }

    private static int compareIncrValuesForSort(String incrField, Object left, Object right) {
        if (left == null && right == null) {
            return 0;
        }
        if (left == null) {
            return 1;
        }
        if (right == null) {
            return -1;
        }
        return compareIncrValues(incrField, left, right);
    }

    /** 判断当前行是否已到达同一增量值分组的最后一行。 */
    private static boolean isEndOfIncrGroup(
        List<Map<String, Object>> rows,
        int index,
        String incrField,
        Object current
    ) {
        if (index + 1 >= rows.size()) {
            return true;
        }
        Object next = findIncrValue(rows.get(index + 1), incrField);
        if (current == null || next == null) {
            return current == null && next == null;
        }
        return compareIncrValues(incrField, current, next) != 0;
    }

    private static int compareIncrValues(String incrField, Object left, Object right) {
        if (isTimeIncrColumn(incrField)) {
            Instant leftInstant = parseInstant(String.valueOf(left));
            Instant rightInstant = parseInstant(String.valueOf(right));
            if (leftInstant != null && rightInstant != null) {
                return leftInstant.compareTo(rightInstant);
            }
        }
        String leftText = String.valueOf(left).trim();
        String rightText = String.valueOf(right).trim();
        BigDecimal leftNumber = parseDecimal(leftText);
        BigDecimal rightNumber = parseDecimal(rightText);
        if (leftNumber != null && rightNumber != null) {
            return leftNumber.compareTo(rightNumber);
        }
        return leftText.compareTo(rightText);
    }

    private static BigDecimal parseDecimal(String value) {
        if (value == null || !NUMERIC_VALUE.matcher(value).matches()) {
            return null;
        }
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** InfluxDB 结果中的时间可能是带 Z、带时区偏移、无时区（按 UTC）或空格分隔的格式。 */
    private static Instant parseInstant(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ignored) {
            // 继续尝试带时区或本地时间格式
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException ignored) {
            // 继续尝试无时区时间（InfluxDB 存储与返回均为 UTC）
        }
        String normalized = text.length() > 10 && text.charAt(10) == ' ' ? text.substring(0, 10) + 'T' + text.substring(11) : text;
        try {
            return LocalDateTime.parse(normalized).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static String formatSqlLiteral(String incrField, Object value) {
        String canonical = canonicalIncrValue(incrField, value);
        if (isTimeIncrColumn(incrField) || parseDecimal(canonical) == null) {
            return sqlString(canonical);
        }
        return canonical;
    }

    private static String formatInfluxQlLiteral(String incrField, Object value) {
        String canonical = canonicalIncrValue(incrField, value);
        if (isTimeIncrColumn(incrField) || parseDecimal(canonical) == null) {
            return influxQlString(canonical);
        }
        return canonical;
    }

    private String resolveTableName(QueryResult result, String measurementName) {
        if (measurementName != null && !measurementName.isEmpty()) {
            return measurementName;
        }
        for (Map<String, Object> row : result.getRows()) {
            Object value = row.get("_measurement");
            if (value != null && !String.valueOf(value).isEmpty()) {
                return String.valueOf(value);
            }
        }
        return null;
    }

    /**
     * 解析下游建表所需的表元数据。
     *
     * <p>InfluxDB 3.x 的 information_schema 可能因表名大小写不一致或元数据缺失返回空列，
     * 直接传递空列会导致下游建表失败（例如 DuckDB 生成 DDL 时无列可拼接）。这里在元数据为空时
     * 按实际查询结果推断列；自定义查询时按查询投影列裁剪/补齐，避免目标表出现结果中不存在的列。</p>
     */
    private TableMeta resolveTableMeta(QueryResult result, String table, TableMeta sourceMeta,
                                       List<String> projectionFields) {
        if (table == null) {
            return null;
        }
        List<String> resultColumns = result == null ? List.of() : result.getColumns();
        List<ColumnMeta> sourceColumns = sourceMeta == null ? List.of() : sourceMeta.columns();
        boolean customQuery = query != null && !query.trim().isEmpty();
        List<String> targetNames = new ArrayList<>();
        if (customQuery && !resultColumns.isEmpty()) {
            targetNames.addAll(resultColumns);
        } else if (projectionFields != null && !projectionFields.isEmpty()) {
            targetNames.addAll(projectionFields);
        } else if (!sourceColumns.isEmpty()) {
            for (ColumnMeta column : sourceColumns) {
                if (column != null && column.getName() != null && !column.getName().isBlank()) {
                    targetNames.add(column.getName());
                }
            }
        } else if (!resultColumns.isEmpty()) {
            targetNames.addAll(resultColumns);
        }
        if (targetNames.isEmpty()) {
            return sourceMeta;
        }
        List<Map<String, Object>> rows = result == null ? List.of() : result.getRows();
        List<ColumnMeta> columns = new ArrayList<>();
        for (String name : targetNames) {
            ColumnMeta existing = findColumn(sourceColumns, name);
            String type = existing != null && existing.getType() != null && !existing.getType().isBlank()
                ? existing.getType()
                : inferColumnType(rows, name);
            columns.add(new ColumnMeta(name, type));
        }
        TableMeta resolved = new TableMeta(table, columns);
        if (sourceMeta != null) {
            resolved.setSchema(sourceMeta.getSchema());
            resolved.setDbType(sourceMeta.getDbType());
            resolved.setComment(sourceMeta.getComment());
        }
        if (resolved.getDbType() == null) {
            resolved.setDbType("INFLUXDB");
        }
        return resolved;
    }

    private static ColumnMeta findColumn(List<ColumnMeta> columns, String name) {
        for (ColumnMeta column : columns) {
            if (column != null && column.getName() != null && column.getName().equals(name)) {
                return column;
            }
        }
        for (ColumnMeta column : columns) {
            if (column != null && column.getName() != null && column.getName().equalsIgnoreCase(name)) {
                return column;
            }
        }
        return null;
    }

    private static String inferColumnType(List<Map<String, Object>> rows, String column) {
        for (Map<String, Object> row : rows) {
            Object value = rowValue(row, column);
            if (value == null) {
                continue;
            }
            if (value instanceof Boolean) {
                return AllDataType.BOOLEAN.getName();
            }
            if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
                || value instanceof BigInteger) {
                return AllDataType.BIGINT.getName();
            }
            if (value instanceof Number) {
                return AllDataType.DOUBLE.getName();
            }
            if (value instanceof java.util.Date || value instanceof Instant || value instanceof LocalDateTime
                || value instanceof OffsetDateTime) {
                return AllDataType.TIMESTAMP.getName();
            }
            if (isTimeIncrColumn(column) && parseInstant(String.valueOf(value)) != null) {
                return AllDataType.TIMESTAMP.getName();
            }
            return AllDataType.STRING.getName();
        }
        return isTimeIncrColumn(column) ? AllDataType.TIMESTAMP.getName() : AllDataType.STRING.getName();
    }

    /**
     * 处理列名大小写冲突。
     *
     * <p>InfluxDB 3 的列名区分大小写（例如 field {@code MsgId} 与 tag {@code msgId} 可以共存），
     * 而 DuckDB、MySQL 等关系型目标库的列名不区分大小写，直接建表会报列名重复。
     * 这里保留首个出现的列名，其余冲突列追加 {@code _2}、{@code _3} 后缀，并返回
     * 原列名到新列名的映射，供输出行同步改名，确保两列数据都能写入目标表。</p>
     */
    private static Map<String, String> renameCaseConflictColumns(TableMeta tableMeta) {
        if (tableMeta == null || tableMeta.columns() == null || tableMeta.columns().isEmpty()) {
            return Map.of();
        }
        List<ColumnMeta> columns = tableMeta.columns();
        Set<String> originalLowerNames = new HashSet<>();
        for (ColumnMeta column : columns) {
            if (column != null && column.getName() != null && !column.getName().isBlank()) {
                originalLowerNames.add(column.getName().toLowerCase(Locale.ROOT));
            }
        }
        Set<String> assignedLowerNames = new HashSet<>();
        Set<String> seenExactNames = new HashSet<>();
        Map<String, String> renames = new LinkedHashMap<>();
        List<ColumnMeta> normalized = new ArrayList<>(columns.size());
        for (ColumnMeta column : columns) {
            if (column == null) {
                continue;
            }
            String name = column.getName();
            if (name == null || name.isBlank()) {
                normalized.add(column);
                continue;
            }
            if (!seenExactNames.add(name)) {
                // 同一列名的重复元数据行只保留一份
                continue;
            }
            String lowerName = name.toLowerCase(Locale.ROOT);
            if (assignedLowerNames.add(lowerName)) {
                normalized.add(column);
                continue;
            }
            String renamed;
            int suffix = 2;
            do {
                renamed = name + "_" + suffix++;
            } while (
                assignedLowerNames.contains(renamed.toLowerCase(Locale.ROOT)) ||
                originalLowerNames.contains(renamed.toLowerCase(Locale.ROOT))
            );
            column.setName(renamed);
            assignedLowerNames.add(renamed.toLowerCase(Locale.ROOT));
            renames.put(name, renamed);
            normalized.add(column);
        }
        if (normalized.size() != columns.size()) {
            tableMeta.setColumns(normalized);
        }
        return renames;
    }

    private void sendRecords(List<Map<String, Object>> rows, String table, TableMeta tableMeta,
                             FlowFile sourceFlowFile, Map<String, String> columnRenames) {
        JSONArray array = new JSONArray();
        boolean hasRenames = columnRenames != null && !columnRenames.isEmpty();
        for (Map<String, Object> row : rows) {
            if (!hasRenames) {
                array.add(new JSONObject(row));
                continue;
            }
            JSONObject renamedRow = new JSONObject();
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                String key = entry.getKey();
                renamedRow.put(
                    key == null ? null : columnRenames.getOrDefault(key, key),
                    entry.getValue()
                );
            }
            array.add(renamedRow);
        }
        FlowFile out = new FlowFile();
        out.setJsonArray(array);
        if (table != null) {
            out.setAttribute(FlowFile.ATTRIBUTE_TABLE, table);
        }
        if (tableMeta != null) {
            out.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, tableMeta);
        }
        if (sourceFlowFile != null && !sourceFlowFile.getStatusMap().isEmpty()) {
            out.getStatusMap().putAll(sourceFlowFile.getStatusMap());
        }
        writeRecords(out);
    }

    public void setDatasource(DatasourceInfo datasource) {
        this.datasource = datasource;
    }

    public void setSourceId(DatasourceInfo datasource) {
        this.datasource = datasource;
    }

    public void setMeasurement(String measurement) {
        this.measurement = measurement;
    }

    public void setQuery(String query) {
        this.query = query;
    }

    public void setSyncMode(String syncMode) {
        this.syncMode = syncMode;
    }

    public String getSyncMode() {
        return syncMode;
    }

    public void setStart(String start) {
        // 允许显式清空起始时间；start、stop 均为空时表示同步所有数据
        this.start = start == null ? "" : start.trim();
    }

    public void setStop(String stop) {
        this.stop = stop == null ? "" : stop.trim();
    }

    public void setAllTime(boolean allTime) {
        this.allTime = allTime;
    }

    public void setAllTime(String allTime) {
        this.allTime = allTime != null && Boolean.parseBoolean(allTime.trim());
    }

    public void setIncrColumn(String incrColumn) {
        this.incrColumn = incrColumn;
    }

    public String getIncrColumn() {
        return incrColumn;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public void setBatchSize(String batchSize) {
        if (batchSize != null && !batchSize.trim().isEmpty()) {
            try {
                this.batchSize = Integer.parseInt(batchSize.trim());
            } catch (NumberFormatException ignored) {
                this.batchSize = 1000;
            }
        }
    }

    /**
     * 字段选择配置。
     * <p>兼容字符串数组、对象数组（{@code [{name: "..."}]}）、JSON 数组字符串与逗号分隔字符串。</p>
     */
    public void setFields(Object fields) {
        this.fields = fields;
        this.selectedFields = parseFieldNames(fields);
    }

    public Object getFields() {
        return fields;
    }

    List<String> getSelectedFieldNames() {
        return selectedFields;
    }

    /** 解析字段选择配置，保留首次出现的顺序并按原始大小写去重。 */
    static List<String> parseFieldNames(Object value) {
        List<String> names = new ArrayList<>();
        if (value == null) {
            return names;
        }
        Set<String> seen = new LinkedHashSet<>();
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                addFieldName(names, seen, extractFieldName(item));
            }
            return names;
        }
        if (value instanceof Object[] array) {
            for (Object item : array) {
                addFieldName(names, seen, extractFieldName(item));
            }
            return names;
        }
        String text = value.toString().trim();
        if (text.isEmpty()) {
            return names;
        }
        if (text.startsWith("[")) {
            try {
                JSONArray array = JSONArray.parseArray(text);
                if (array != null) {
                    for (Object item : array) {
                        addFieldName(names, seen, extractFieldName(item));
                    }
                    return names;
                }
            } catch (Exception ignored) {
                // 非合法 JSON 数组时回退为逗号分隔解析
            }
        }
        for (String part : text.split(",")) {
            addFieldName(names, seen, part);
        }
        return names;
    }

    private static String extractFieldName(Object item) {
        if (item == null) {
            return null;
        }
        if (item instanceof Map<?, ?> map) {
            for (String key : new String[] { "name", "field", "fieldName", "columnName" }) {
                Object value = map.get(key);
                if (value != null && !value.toString().trim().isEmpty()) {
                    return value.toString();
                }
            }
            return null;
        }
        return item.toString();
    }

    private static void addFieldName(List<String> names, Set<String> seen, String raw) {
        if (raw == null) {
            return;
        }
        String name = raw.trim();
        if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
            name = name.substring(1, name.length() - 1).trim();
        }
        if (!name.isEmpty() && seen.add(name)) {
            names.add(name);
        }
    }
}
