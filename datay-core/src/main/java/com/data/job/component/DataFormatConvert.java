package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.ComponentField;
import com.data.job.ComponentFieldOption;
import com.data.job.ComponentFieldType;
import com.data.job.ComponentRegister;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.AllDataType;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.JsonTableMetaUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 数据格式转换组件。
 *
 * <p>用于把上游的 CSV 文本 / 文本数据转换为 JSON 数组，供下游组件继续处理。
 * 首版支持以下输入格式：
 * <ul>
 *   <li>{@code CSV}：按 CSV 规则解析，首行可作为字段名；</li>
 *   <li>{@code TEXT}：优先尝试解析为 JSON，失败后按 CSV 解析；</li>
 *   <li>{@code JSON_ARRAY}：直接透传；</li>
 *   <li>{@code JSON_OBJECT}：包装为单元素 JSON 数组。</li>
 * </ul>
 *
 * <p>输出统一为 {@link FlowFile.DataFormat#JSON_ARRAY}。解析 CSV 时支持引号字段、
 * 字段内逗号/换行、双引号转义、CRLF、UTF-8 BOM、自定义记录分隔符（如 {@code ~}）
 * 以及可选的记录结束标记（如 {@code ||}）。
 *
 * <p>配置示例：
 * <pre>
 * {
 *   "sourceFormat": "AUTO",
 *   "recordSeparator": "\\n",
 *   "delimiter": ",",
 *   "hasHeader": true,
 *   "trimFields": true,
 *   "skipEmptyLines": true,
 *   "inferTypes": false
 * }
 * </pre>
 */
@ComponentRegister(
    value = "DataFormatConvert",
    name = "数据格式转换",
    group = "数据处理",
    order = 22,
    desc = "将上游 CSV / 文本数据转换为 JSON 数组，支持表头、字段/记录分隔符、引号字段与类型推断，供下游组件继续处理。"
)
public class DataFormatConvert extends FlowComponent {

    /** 严格数字格式：不使用科学计数法时保持整数/小数类型，并避免把 00123 这类编码转成数字。 */
    private static final Pattern NUMBER_PATTERN = Pattern.compile("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?");

    /** 源数据格式。 */
    @ComponentField(
        label = "源数据格式",
        type = ComponentFieldType.SELECT,
        group = "基础配置",
        order = 10,
        defaultValue = "AUTO",
        options = {
            @ComponentFieldOption(value = "AUTO", label = "自动识别", description = "根据上游 FlowFile 的数据格式自动判断"),
            @ComponentFieldOption(value = "CSV", label = "CSV"),
            @ComponentFieldOption(value = "TEXT", label = "文本", description = "优先按 JSON 解析，失败后按 CSV 解析"),
            @ComponentFieldOption(value = "JSON_ARRAY", label = "JSON 数组"),
            @ComponentFieldOption(value = "JSON_OBJECT", label = "JSON 对象")
        },
        help = "自动识别时会根据上游 FlowFile 的数据格式选择处理方式。"
    )
    private String sourceFormat = "AUTO";

    /** 从上游 JSON 记录中提取文本的字段名。 */
    @ComponentField(
        label = "文本字段",
        type = ComponentFieldType.INPUT,
        group = "基础配置",
        order = 12,
        placeholder = "_value",
        help = "当上游是 JSON 数组/对象且文本存放在某个字段中时填写该字段名，例如 KafkaConsumer 的 _value；留空表示直接使用上游文本数据。"
    )
    private String sourceField;

    /** 记录分隔符。 */
    @ComponentField(
        label = "记录分隔符",
        type = ComponentFieldType.INPUT,
        group = "基础配置",
        order = 15,
        defaultValue = "\\n",
        placeholder = "\\n",
        help = "默认换行；支持输入 \\r\\n、\\n 或单个字符（如 ~）。"
    )
    private String recordSeparator = "\\n";

    /** CSV 分隔符。 */
    @ComponentField(
        label = "CSV 分隔符",
        type = ComponentFieldType.INPUT,
        group = "基础配置",
        order = 20,
        defaultValue = ",",
        placeholder = ",",
        help = "支持单个字符，也支持输入 \\t 表示制表符。"
    )
    private String delimiter = ",";

    /** 可选的记录结束标记。 */
    @ComponentField(
        label = "记录结束标记",
        type = ComponentFieldType.INPUT,
        group = "高级配置",
        order = 55,
        placeholder = "例如 ||",
        help = "可选。文本末尾如果带结束标记（如 ||），转换前会先移除，避免产生多余记录。"
    )
    private String recordTerminator;

    /** 是否把首行作为表头。 */
    @ComponentField(
        label = "首行作为表头",
        type = ComponentFieldType.SWITCH,
        group = "基础配置",
        order = 30,
        defaultValue = "true",
        help = "开启后使用首行字段名作为 JSON 字段名，关闭时使用下方列名或 col_1、col_2…。"
    )
    private boolean hasHeader = true;

    /** 无表头时使用的列名，逗号分隔。 */
    @ComponentField(
        label = "列名",
        type = ComponentFieldType.INPUT,
        group = "基础配置",
        order = 40,
        placeholder = "id,name,age",
        help = "仅在未开启「首行作为表头」时生效，多个列名用逗号分隔；未配置的列自动命名为 col_N。"
    )
    private String columnNames;

    /** 是否去除字段首尾空格。 */
    @ComponentField(
        label = "去除字段首尾空格",
        type = ComponentFieldType.SWITCH,
        group = "基础配置",
        order = 50,
        defaultValue = "true"
    )
    private boolean trimFields = true;

    /** 是否跳过空行。 */
    @ComponentField(
        label = "跳过空行",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 60,
        defaultValue = "true",
        help = "所有字段均为空的行会被忽略。"
    )
    private boolean skipEmptyLines = true;

    /** 是否推断数字 / 布尔类型。 */
    @ComponentField(
        label = "推断字段类型",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 70,
        defaultValue = "false",
        help = "开启后数字和布尔值会转换为 JSON 原生类型；为避免编码（如 00123）丢失前导零，默认关闭。"
    )
    private boolean inferTypes;

    public DataFormatConvert() {
        setType(ComponentType.OPERATOR);
    }

    @Override
    public void execute(FlowFile flowFile) {
        if (flowFile == null || flowFile.getAttribute("_end") != null) {
            return;
        }

        String field = resolveSourceField();
        if (!field.isEmpty()) {
            if (isJsonData(flowFile)) {
                convertFromJsonField(flowFile, field);
                return;
            }
            logWarn("DataFormatConvert: 文本字段 " + field + " 仅适用于 JSON 上游，已按普通文本处理");
        }

        String format = resolveSourceFormat(flowFile);
        if (format == null) {
            logWarn("DataFormatConvert: 上游没有可转换的数据，已跳过");
            return;
        }

        switch (format) {
            case "JSON_ARRAY":
                passThroughJsonArray(flowFile);
                break;
            case "JSON_OBJECT":
                wrapJsonObject(flowFile);
                break;
            case "CSV":
            case "TEXT":
                convertText(flowFile, format);
                break;
            default:
                throw new IllegalArgumentException("DataFormatConvert 不支持的源数据格式: " + format);
        }
    }

    /**
     * 解析实际使用的源格式。显式配置优先，AUTO 时根据 FlowFile 的数据格式判断。
     */
    private String resolveSourceFormat(FlowFile flowFile) {
        String configured = normalize(sourceFormat);
        if (!configured.isEmpty() && !"AUTO".equals(configured)) {
            if (
                "CSV".equals(configured) ||
                "TEXT".equals(configured) ||
                "JSON_ARRAY".equals(configured) ||
                "JSON_OBJECT".equals(configured)
            ) {
                return configured;
            }
            throw new IllegalArgumentException("DataFormatConvert 不支持的源数据格式: " + sourceFormat);
        }

        if (flowFile.getDataFormat() != null) {
            return flowFile.getDataFormat().name();
        }
        if (flowFile.getCsvData() != null) {
            return "CSV";
        }
        if (flowFile.getTextData() != null) {
            return "TEXT";
        }
        if (flowFile.getJsonArray() != null) {
            return "JSON_ARRAY";
        }
        if (flowFile.getJsonObject() != null) {
            return "JSON_OBJECT";
        }
        return null;
    }

    private boolean isJsonData(FlowFile flowFile) {
        return (
            flowFile.getDataFormat() == FlowFile.DataFormat.JSON_ARRAY ||
            flowFile.getDataFormat() == FlowFile.DataFormat.JSON_OBJECT ||
            flowFile.getJsonArray() != null ||
            flowFile.getJsonObject() != null
        );
    }

    private String resolveSourceField() {
        return sourceField == null ? "" : sourceField.trim();
    }

    /**
     * 从上游 JSON 记录的指定字段中提取文本并转换，适用于 Kafka 文本消息等场景。
     */
    private void convertFromJsonField(FlowFile source, String field) {
        List<String> texts = extractFieldTexts(source, field);
        if (texts.isEmpty()) {
            logWarn("DataFormatConvert: 上游 JSON 中未找到文本字段 " + field + "，已跳过");
            return;
        }

        String fieldFormat = resolveFieldFormat();
        List<JSONObject> records = new ArrayList<>();
        List<String> headers = new ArrayList<>();
        int parsedTexts = 0;
        for (String text : texts) {
            if (text == null || text.trim().isEmpty()) {
                continue;
            }
            String content = stripRecordTerminator(text);
            if (content.trim().isEmpty()) {
                continue;
            }
            if ("CSV".equals(fieldFormat)) {
                CsvResult result = parseCsvRecords(content);
                records.addAll(result.records());
                if (headers.isEmpty()) {
                    headers.addAll(result.headers());
                }
                parsedTexts++;
                continue;
            }

            Object parsed = tryParseJson(content);
            if (parsed != null) {
                records.addAll(toObjectRecords(toJsonArray(parsed)));
                parsedTexts++;
            } else {
                CsvResult result = parseCsvRecords(content);
                records.addAll(result.records());
                if (headers.isEmpty()) {
                    headers.addAll(result.headers());
                }
                parsedTexts++;
            }
        }

        if (parsedTexts == 0) {
            logWarn("DataFormatConvert: 文本字段 " + field + " 中没有可转换的数据，已跳过");
            return;
        }

        FlowFile output = buildOutput(source, new JSONArray(records));
        rebuildTableMeta(output, source, records, headers);
        logInfo(
            "DataFormatConvert: 从字段 " + field + " 转换完成，处理 " + parsedTexts + " 段文本，输出 " + records.size() + " 条记录"
        );
        writeRecords(output);
    }

    private String resolveFieldFormat() {
        String configured = normalize(sourceFormat);
        if (
            configured.isEmpty() ||
            "AUTO".equals(configured) ||
            "TEXT".equals(configured) ||
            "JSON_ARRAY".equals(configured) ||
            "JSON_OBJECT".equals(configured)
        ) {
            return "TEXT";
        }
        if ("CSV".equals(configured)) {
            return "CSV";
        }
        throw new IllegalArgumentException("DataFormatConvert 不支持的源数据格式: " + sourceFormat);
    }

    private List<String> extractFieldTexts(FlowFile source, String field) {
        List<String> texts = new ArrayList<>();
        JSONArray array = source.getJsonArray();
        if (array != null) {
            for (Object item : array) {
                addFieldText(texts, item, field);
            }
            return texts;
        }
        JSONObject object = source.getJsonObject();
        if (object != null) {
            addFieldText(texts, object, field);
        }
        return texts;
    }

    @SuppressWarnings("unchecked")
    private void addFieldText(List<String> texts, Object item, String field) {
        JSONObject record = null;
        if (item instanceof JSONObject) {
            record = (JSONObject) item;
        } else if (item instanceof Map) {
            record = new JSONObject((Map<String, Object>) item);
        }
        if (record == null) {
            return;
        }
        Object value = record.get(field);
        if (value == null) {
            return;
        }
        String text = value instanceof String ? (String) value : String.valueOf(value);
        if (!text.isEmpty()) {
            texts.add(text);
        }
    }

    /**
     * JSON 数组直接透传，保留原有的表元数据。
     */
    private void passThroughJsonArray(FlowFile source) {
        JSONArray records = source.getJsonArray();
        if (records == null) {
            Object parsed = parseTextJson(source);
            if (parsed != null) {
                records = toJsonArray(parsed);
            }
        }
        if (records == null) {
            logWarn("DataFormatConvert: 上游没有 JSON 数组数据，已跳过");
            return;
        }

        FlowFile output = buildOutput(source, records);
        if (source.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA) == null && !records.isEmpty()) {
            rebuildTableMeta(output, source, toObjectRecords(records), new ArrayList<>());
        }
        logInfo("DataFormatConvert: JSON 数组透传完成，共 " + records.size() + " 条记录");
        writeRecords(output);
    }

    /**
     * JSON 对象包装为单元素数组。
     */
    private void wrapJsonObject(FlowFile source) {
        JSONObject object = source.getJsonObject();
        if (object == null) {
            Object parsed = parseTextJson(source);
            if (parsed instanceof JSONObject) {
                object = (JSONObject) parsed;
            } else if (parsed instanceof JSONArray && ((JSONArray) parsed).size() == 1) {
                Object item = ((JSONArray) parsed).get(0);
                if (item instanceof JSONObject) {
                    object = (JSONObject) item;
                }
            }
        }
        if (object == null) {
            logWarn("DataFormatConvert: 上游没有 JSON 对象数据，已跳过");
            return;
        }

        JSONArray records = new JSONArray();
        records.add(object);
        FlowFile output = buildOutput(source, records);
        if (source.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA) == null) {
            rebuildTableMeta(output, source, List.of(object), new ArrayList<>());
        }
        logInfo("DataFormatConvert: JSON 对象已包装为数组");
        writeRecords(output);
    }

    /**
     * 转换 CSV / TEXT 文本。
     */
    private void convertText(FlowFile source, String format) {
        String text = "CSV".equals(format)
            ? firstNonBlank(source.getCsvData(), source.getTextData())
            : firstNonBlank(source.getTextData(), source.getCsvData());
        if (text == null || text.trim().isEmpty()) {
            logWarn("DataFormatConvert: 上游 " + format + " 数据为空，已跳过");
            return;
        }

        text = stripRecordTerminator(text);
        if (text.trim().isEmpty()) {
            logWarn("DataFormatConvert: 移除记录结束标记后数据为空，已跳过");
            return;
        }

        if ("TEXT".equals(format)) {
            Object parsed = tryParseJson(text);
            if (parsed != null) {
                JSONArray records = toJsonArray(parsed);
                FlowFile output = buildOutput(source, records);
                if (source.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA) == null && !records.isEmpty()) {
                    rebuildTableMeta(output, source, toObjectRecords(records), new ArrayList<>());
                }
                logInfo("DataFormatConvert: 文本 JSON 转换完成，共 " + records.size() + " 条记录");
                writeRecords(output);
                return;
            }
        }

        CsvResult result = parseCsvRecords(text);
        FlowFile output = buildOutput(source, new JSONArray(result.records()));
        rebuildTableMeta(output, source, result.records(), result.headers());
        logInfo("DataFormatConvert: CSV 转换完成，输出 " + result.records().size() + " 条记录");
        writeRecords(output);
    }

    /**
     * 解析 CSV 文本为 JSON 记录列表。
     */
    private CsvResult parseCsvRecords(String text) {
        List<List<String>> rows = splitCsv(text, resolveDelimiter(), resolveRecordSeparator());
        if (skipEmptyLines) {
            rows.removeIf(this::isEmptyRow);
        }
        if (rows.isEmpty()) {
            return new CsvResult(new ArrayList<>(), new ArrayList<>());
        }

        List<String> configuredNames = splitColumnNames();
        List<String> headerRow = hasHeader ? rows.get(0) : new ArrayList<>();
        int dataStart = hasHeader ? 1 : 0;
        int maxColumns = configuredNames.size();
        maxColumns = Math.max(maxColumns, headerRow.size());
        for (List<String> row : rows) {
            maxColumns = Math.max(maxColumns, row.size());
        }

        Set<String> used = new HashSet<>();
        List<String> headers = hasHeader
            ? buildHeadersFromRow(headerRow, maxColumns, used)
            : buildGeneratedHeaders(configuredNames, maxColumns, used);

        List<JSONObject> records = new ArrayList<>();
        for (int rowIndex = dataStart; rowIndex < rows.size(); rowIndex++) {
            List<String> row = rows.get(rowIndex);
            JSONObject record = new JSONObject();
            for (int columnIndex = 0; columnIndex < headers.size(); columnIndex++) {
                String value = columnIndex < row.size() ? row.get(columnIndex) : "";
                if (trimFields) {
                    value = value.trim();
                }
                record.put(headers.get(columnIndex), convertValue(value));
            }
            records.add(record);
        }
        return new CsvResult(records, headers);
    }

    /**
     * 按 RFC4180 的常见规则拆分 CSV：支持引号字段、字段内逗号/换行、双引号转义与自定义记录分隔符。
     */
    private List<List<String>> splitCsv(String text, char separator, String recordSeparator) {
        String content = text;
        if (!content.isEmpty() && content.charAt(0) == '\uFEFF') {
            content = content.substring(1);
        }

        boolean newlineSeparator = isNewlineSeparator(recordSeparator);
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        int index = 0;
        int length = content.length();

        while (index < length) {
            char current = content.charAt(index);
            if (inQuotes) {
                if (current == '"') {
                    if (index + 1 < length && content.charAt(index + 1) == '"') {
                        field.append('"');
                        index += 2;
                    } else {
                        inQuotes = false;
                        index++;
                    }
                } else {
                    field.append(current);
                    index++;
                }
                continue;
            }

            if (current == '"' && isBlank(field)) {
                field.setLength(0);
                inQuotes = true;
                index++;
                continue;
            }
            if (current == separator) {
                row.add(field.toString());
                field.setLength(0);
                index++;
                continue;
            }
            if (newlineSeparator) {
                if (current == '\r' || current == '\n') {
                    row.add(field.toString());
                    field.setLength(0);
                    rows.add(row);
                    row = new ArrayList<>();
                    if (current == '\r' && index + 1 < length && content.charAt(index + 1) == '\n') {
                        index += 2;
                    } else {
                        index++;
                    }
                    continue;
                }
            } else if (recordSeparator != null && !recordSeparator.isEmpty() && content.startsWith(recordSeparator, index)) {
                row.add(field.toString());
                field.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
                index += recordSeparator.length();
                continue;
            }
            field.append(current);
            index++;
        }

        if (inQuotes) {
            throw new IllegalArgumentException("CSV 格式错误：存在未闭合的引号");
        }
        if (field.length() > 0 || !row.isEmpty()) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }

    private boolean isNewlineSeparator(String separator) {
        return separator == null || separator.isEmpty() || "\n".equals(separator) || "\r".equals(separator) || "\r\n".equals(separator);
    }

    private List<String> buildHeadersFromRow(List<String> headerRow, int maxColumns, Set<String> used) {
        List<String> headers = new ArrayList<>(maxColumns);
        for (int index = 0; index < maxColumns; index++) {
            String raw = index < headerRow.size() ? headerRow.get(index) : "";
            if (trimFields) {
                raw = raw.trim();
            }
            String base = raw.isEmpty() ? "column_" + (index + 1) : raw;
            headers.add(uniqueName(base, used));
        }
        return headers;
    }

    private List<String> buildGeneratedHeaders(List<String> configuredNames, int maxColumns, Set<String> used) {
        List<String> headers = new ArrayList<>(maxColumns);
        for (int index = 0; index < maxColumns; index++) {
            String configured = index < configuredNames.size() ? configuredNames.get(index) : "";
            String base = configured == null || configured.isEmpty() ? "col_" + (index + 1) : configured;
            headers.add(uniqueName(base, used));
        }
        return headers;
    }

    private List<String> splitColumnNames() {
        List<String> names = new ArrayList<>();
        if (columnNames == null || columnNames.trim().isEmpty()) {
            return names;
        }
        for (String item : columnNames.split(",", -1)) {
            names.add(trimFields ? item.trim() : item);
        }
        return names;
    }

    private String uniqueName(String base, Set<String> used) {
        String candidate = base;
        int index = 2;
        while (!used.add(candidate)) {
            candidate = base + "_" + index;
            index++;
        }
        return candidate;
    }

    private boolean isEmptyRow(List<String> row) {
        if (row == null || row.isEmpty()) {
            return true;
        }
        for (String value : row) {
            if (value != null && !value.trim().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private boolean isBlank(StringBuilder value) {
        for (int index = 0; index < value.length(); index++) {
            if (!Character.isWhitespace(value.charAt(index))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 解析分隔符配置，支持单个字符与 \t / TAB。
     */
    private char resolveDelimiter() {
        String raw = delimiter;
        if (raw == null || raw.isEmpty()) {
            return ',';
        }
        if ("\\t".equals(raw) || "TAB".equalsIgnoreCase(raw) || "\t".equals(raw)) {
            return '\t';
        }
        if (raw.length() == 1) {
            char separator = raw.charAt(0);
            if (separator == '"') {
                throw new IllegalArgumentException("CSV 分隔符不能是双引号");
            }
            return separator;
        }
        String compact = raw.trim();
        if (compact.length() == 1) {
            return compact.charAt(0);
        }
        throw new IllegalArgumentException("CSV 分隔符必须是单个字符，当前为: " + raw);
    }

    /**
     * 解析记录分隔符配置，默认换行，支持 \r\n、\n、\r 或自定义字符/字符串。
     */
    private String resolveRecordSeparator() {
        String raw = recordSeparator;
        if (raw == null || raw.isEmpty()) {
            return "\n";
        }
        if ("\\n".equals(raw) || "LF".equalsIgnoreCase(raw)) {
            return "\n";
        }
        if ("\\r\\n".equals(raw) || "CRLF".equalsIgnoreCase(raw)) {
            return "\r\n";
        }
        if ("\\r".equals(raw) || "CR".equalsIgnoreCase(raw)) {
            return "\r";
        }
        return raw;
    }

    /**
     * 解析可选的记录结束标记，并移除文本末尾的结束标记。
     */
    private String stripRecordTerminator(String text) {
        String terminator = recordTerminator == null ? "" : recordTerminator.trim();
        if (terminator.isEmpty()) {
            return text;
        }
        String trimmed = text.stripTrailing();
        if (trimmed.endsWith(terminator)) {
            return trimmed.substring(0, trimmed.length() - terminator.length());
        }
        return text;
    }

    /**
     * 根据 inferTypes 开关转换字段值。
     */
    private Object convertValue(String value) {
        if (!inferTypes || value == null || value.isEmpty()) {
            return value;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return value;
        }
        if ("true".equalsIgnoreCase(trimmed)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return Boolean.FALSE;
        }
        if (NUMBER_PATTERN.matcher(trimmed).matches()) {
            if (trimmed.indexOf('.') >= 0 || trimmed.indexOf('e') >= 0 || trimmed.indexOf('E') >= 0) {
                try {
                    return new BigDecimal(trimmed);
                } catch (NumberFormatException e) {
                    return value;
                }
            }
            try {
                return Long.parseLong(trimmed);
            } catch (NumberFormatException e) {
                return value;
            }
        }
        return value;
    }

    /**
     * 构造输出 FlowFile，复制上游属性与状态，并设置统一的 JSON 数组数据格式。
     */
    private FlowFile buildOutput(FlowFile source, JSONArray records) {
        FlowFile output = new FlowFile();
        output.getAttributeMap().putAll(source.getAttributeMap());
        output.getStatusMap().putAll(source.getStatusMap());
        output.setJsonArray(records);
        output.setAttribute("_dataFormat", "JSON_ARRAY");
        return output;
    }

    /**
     * 按转换结果重建表元数据；无法推断列时移除旧元数据，避免下游按错误结构建表。
     */
    private void rebuildTableMeta(FlowFile output, FlowFile source, List<JSONObject> records, List<String> headers) {
        Object meta = source.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        TableMeta existing = meta instanceof TableMeta ? (TableMeta) meta : null;
        String dbType = existing != null && existing.getDbType() != null ? existing.getDbType() : "mysql";

        TableMeta tableMeta = JsonTableMetaUtils.build(records, dbType);
        if (tableMeta == null && !headers.isEmpty()) {
            tableMeta = buildEmptyTableMeta(headers, dbType);
        }
        if (tableMeta == null) {
            output.getAttributeMap().remove(FlowFile.ATTRIBUTE_TABLE_METADATA);
            return;
        }

        if (existing != null) {
            tableMeta.setCatalog(existing.getCatalog());
            tableMeta.setSchema(existing.getSchema());
            tableMeta.setTable(existing.getTable());
        } else {
            Object tableName = source.getAttribute(FlowFile.ATTRIBUTE_TABLE);
            if (tableName != null && !tableName.toString().isBlank()) {
                tableMeta.setTable(tableName.toString());
            }
        }
        output.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, tableMeta);
    }

    private TableMeta buildEmptyTableMeta(List<String> headers, String dbType) {
        TableMeta tableMeta = new TableMeta();
        tableMeta.setDbType(dbType);
        for (String header : headers) {
            ColumnMeta column = new ColumnMeta(header, AllDataType.VARCHAR.getName());
            column.setLength(JsonTableMetaUtils.DEFAULT_VARCHAR_LENGTH);
            tableMeta.addColumn(column);
        }
        return tableMeta;
    }

    private Object parseTextJson(FlowFile source) {
        String text = firstNonBlank(source.getTextData(), source.getCsvData());
        return text == null ? null : tryParseJson(text);
    }

    private Object tryParseJson(String text) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            if (trimmed.startsWith("[")) {
                return JSONArray.parseArray(trimmed);
            }
            if (trimmed.startsWith("{")) {
                return JSONObject.parseObject(trimmed);
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private JSONArray toJsonArray(Object data) {
        if (data instanceof JSONArray) {
            return (JSONArray) data;
        }
        if (data instanceof JSONObject) {
            JSONArray records = new JSONArray();
            records.add(data);
            return records;
        }
        if (data instanceof List) {
            return new JSONArray((List<?>) data);
        }
        if (data instanceof Map) {
            JSONArray records = new JSONArray();
            records.add(new JSONObject((Map<String, Object>) data));
            return records;
        }
        if (data == null) {
            return new JSONArray();
        }
        JSONArray records = new JSONArray();
        records.add(data);
        return records;
    }

    @SuppressWarnings("unchecked")
    private List<JSONObject> toObjectRecords(JSONArray records) {
        List<JSONObject> result = new ArrayList<>();
        for (Object item : records) {
            if (item instanceof JSONObject) {
                result.add((JSONObject) item);
            } else if (item instanceof Map) {
                result.add(new JSONObject((Map<String, Object>) item));
            }
        }
        return result;
    }

    private String firstNonBlank(String first, String second) {
        if (first != null && !first.trim().isEmpty()) {
            return first;
        }
        if (second != null && !second.trim().isEmpty()) {
            return second;
        }
        return null;
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    public String getSourceFormat() {
        return sourceFormat;
    }

    public void setSourceFormat(String sourceFormat) {
        this.sourceFormat = sourceFormat;
    }

    public String getSourceField() {
        return sourceField;
    }

    public void setSourceField(String sourceField) {
        this.sourceField = sourceField;
    }

    public String getDelimiter() {
        return delimiter;
    }

    public void setDelimiter(String delimiter) {
        this.delimiter = delimiter;
    }

    public String getRecordSeparator() {
        return recordSeparator;
    }

    public void setRecordSeparator(String recordSeparator) {
        this.recordSeparator = recordSeparator;
    }

    public String getRecordTerminator() {
        return recordTerminator;
    }

    public void setRecordTerminator(String recordTerminator) {
        this.recordTerminator = recordTerminator;
    }

    public boolean isHasHeader() {
        return hasHeader;
    }

    public void setHasHeader(boolean hasHeader) {
        this.hasHeader = hasHeader;
    }

    public String getColumnNames() {
        return columnNames;
    }

    public void setColumnNames(String columnNames) {
        this.columnNames = columnNames;
    }

    public boolean isTrimFields() {
        return trimFields;
    }

    public void setTrimFields(boolean trimFields) {
        this.trimFields = trimFields;
    }

    public boolean isSkipEmptyLines() {
        return skipEmptyLines;
    }

    public void setSkipEmptyLines(boolean skipEmptyLines) {
        this.skipEmptyLines = skipEmptyLines;
    }

    public boolean isInferTypes() {
        return inferTypes;
    }

    public void setInferTypes(boolean inferTypes) {
        this.inferTypes = inferTypes;
    }

    private record CsvResult(List<JSONObject> records, List<String> headers) {}
}
