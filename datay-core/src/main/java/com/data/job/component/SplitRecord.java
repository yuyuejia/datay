package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.data.job.ComponentField;
import com.data.job.ComponentFieldType;
import com.data.job.ComponentRegister;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;

import java.util.ArrayList;
import java.util.List;

/**
 * 记录拆分组件。
 *
 * <p>把一个 FlowFile 中的多行记录按行拆分为多个 FlowFile：
 * <ul>
 *   <li>{@code TEXT} / {@code CSV}：按行拆分，默认兼容 {@code \n}、{@code \r\n}、{@code \r}，
 *       也支持自定义记录分隔符；</li>
 *   <li>{@code JSON_ARRAY}：按元素拆分，默认每个元素输出一个单元素 JSON 数组的 FlowFile；</li>
 *   <li>{@code JSON_OBJECT} / {@code BINARY} 等无法按行拆分的格式原样透传。</li>
 * </ul>
 *
 * <p>可通过 {@code batchSize} 控制每个输出 FlowFile 包含的记录数量，默认 {@code 1}。
 * 例如设置为 {@code 10} 时，每 10 条记录合并为一个 FlowFile 输出。</p>
 *
 * <p>每个输出 FlowFile 会复制上游属性，并写入 {@code _recordIndex}（当前 FlowFile
 * 第一条记录从 0 开始的序号）、{@code _recordTotal}（本次拆分的记录总数）和
 * {@code _recordCount}（当前 FlowFile 包含的记录数量）。</p>
 *
 * <p>配置示例：
 * <pre>
 * {
 *   ".name": "SplitRecord",
 *   "recordSeparator": "\\n",
 *   "trim": false,
 *   "skipEmpty": true,
 *   "batchSize": 1,
 *   "hasHeader": false
 * }
 * </pre>
 */
@ComponentRegister(
    value = "SplitRecord",
    name = "记录拆分",
    group = "数据处理",
    desc = "将一个 FlowFile 中的多行记录按行拆分为多个 FlowFile，支持文本、CSV 与 JSON 数组。",
    order = 23
)
public class SplitRecord extends FlowComponent {

    @ComponentField(
        key = "textFormatInfo",
        label = "TEXT 格式说明",
        type = ComponentFieldType.INFO,
        group = "基础配置",
        order = 5,
        help = "TEXT / CSV 数据按行拆分，并按每批记录数合并为输出 FlowFile；默认兼容 \\n、\\r\\n、\\r，也可以在下方配置自定义记录分隔符。"
    )
    private String textFormatInfo;

    /** 记录分隔符，默认按行拆分。 */
    @ComponentField(
        label = "记录分隔符",
        type = ComponentFieldType.INPUT,
        group = "基础配置",
        order = 20,
        defaultValue = "\\n",
        placeholder = "\\n",
        help = "默认按换行拆分并自动兼容 \\n、\\r\\n、\\r；支持输入 \\t 或自定义字符串（如 ~、||）。"
    )
    private String recordSeparator = "\\n";

    /** 是否去除每行首尾空白。 */
    @ComponentField(
        label = "去除首尾空白",
        type = ComponentFieldType.SWITCH,
        group = "基础配置",
        order = 30,
        defaultValue = "false",
        help = "开启后去除每条记录首尾空白；默认保留原始内容。"
    )
    private boolean trim = false;

    /** 是否跳过空行。 */
    @ComponentField(
        label = "跳过空行",
        type = ComponentFieldType.SWITCH,
        group = "基础配置",
        order = 40,
        defaultValue = "true",
        help = "开启后空行或仅包含空白的行不会输出。"
    )
    private boolean skipEmpty = true;

    /** 每个输出 FlowFile 包含的记录数量，默认 1。 */
    @ComponentField(
        label = "每批记录数",
        type = ComponentFieldType.NUMBER,
        group = "基础配置",
        order = 50,
        defaultValue = "1",
        min = 1,
        step = 1,
        help = "每个输出 FlowFile 包含的记录数量，默认为 1（每条记录一个 FlowFile）；例如设为 10，则每 10 条记录合并为一个 FlowFile。"
    )
    private int batchSize = 1;

    /** 仅 CSV 生效：首行作为表头并保留到每个输出 FlowFile。 */
    @ComponentField(
        label = "首行作为表头",
        type = ComponentFieldType.SWITCH,
        group = "CSV 配置",
        order = 60,
        defaultValue = "false",
        help = "仅 CSV 数据生效：开启后首行作为表头，不单独输出，并拼接到每个输出 FlowFile 中。"
    )
    private boolean hasHeader = false;

    @ComponentField(
        key = "jsonArrayFormatInfo",
        label = "JSON_ARRAY 格式说明",
        type = ComponentFieldType.INFO,
        group = "基础配置",
        order = 100,
        help = "JSON_ARRAY 数据按数组元素拆分，并按每批记录数合并为输出 FlowFile；不受记录分隔符、去除首尾空白与跳过空行配置影响。"
    )
    private String jsonArrayFormatInfo;

    public SplitRecord() {
        setType(ComponentType.OPERATOR);
    }

    @Override
    public void execute(FlowFile flowFile) {
        if (flowFile == null) {
            return;
        }
        if (flowFile.getAttribute("_end") != null) {
            writeRecords(flowFile);
            return;
        }

        if (isJsonData(flowFile)) {
            JSONArray array = flowFile.getJsonArray();
            if (array != null) {
                splitJsonArray(flowFile, array);
                return;
            }
            if (flowFile.getJsonObject() != null) {
                logWarn("SplitRecord: JSON_OBJECT 只有一条记录，原样透传");
                writeRecords(flowFile);
                return;
            }
        }

        String format = resolveTextFormat(flowFile);
        if (format != null) {
            String content = resolveTextContent(flowFile, format);
            if (content == null || content.isEmpty()) {
                logWarn("SplitRecord: 上游 " + format + " 数据为空，已跳过");
                return;
            }
            splitText(flowFile, content, format);
            return;
        }

        if (flowFile.getDataFormat() == FlowFile.DataFormat.BINARY || flowFile.getBinaryData() != null) {
            logWarn("SplitRecord: BINARY 数据不支持按行拆分，原样透传");
            writeRecords(flowFile);
            return;
        }

        logWarn("SplitRecord: 上游没有可拆分的数据，已跳过");
    }

    /**
     * JSON 数组按元素拆分并按 batchSize 合并输出。
     */
    private void splitJsonArray(FlowFile source, JSONArray records) {
        if (records.isEmpty()) {
            logWarn("SplitRecord: 上游 JSON 数组为空，已跳过");
            return;
        }
        int total = records.size();
        int batchSize = effectiveBatchSize();
        int outputCount = (total + batchSize - 1) / batchSize;
        for (int batchIndex = 0; batchIndex < outputCount; batchIndex++) {
            int start = batchIndex * batchSize;
            int end = Math.min(start + batchSize, total);
            JSONArray chunk = new JSONArray();
            for (int i = start; i < end; i++) {
                chunk.add(records.get(i));
            }
            FlowFile out = buildOutput(source, start, total, end - start);
            out.setJsonArray(chunk);
            out.setAttribute("_dataFormat", "JSON_ARRAY");
            writeRecords(out);
        }
        logInfo("SplitRecord: JSON 数组拆分完成，输出 " + outputCount + " 个 FlowFile，共 " + total + " 条记录");
    }

    /**
     * TEXT / CSV 按行拆分。
     */
    private void splitText(FlowFile source, String content, String format) {
        String separator = resolveRecordSeparator();
        boolean newlineSeparator = isNewlineSeparator(separator);
        List<String> lines = splitLines(stripBom(content), separator, newlineSeparator);

        String header = null;
        int startIndex = 0;
        if ("CSV".equals(format) && hasHeader && !lines.isEmpty()) {
            header = trim ? lines.get(0).trim() : lines.get(0);
            startIndex = 1;
        }

        List<String> records = new ArrayList<>();
        for (int i = startIndex; i < lines.size(); i++) {
            String value = trim ? lines.get(i).trim() : lines.get(i);
            if (skipEmpty && value.isBlank()) {
                continue;
            }
            records.add(value);
        }

        if (records.isEmpty()) {
            logWarn("SplitRecord: 拆分后没有可输出的记录，已跳过");
            return;
        }

        String joinSeparator = newlineSeparator ? "\n" : separator;
        int total = records.size();
        int batchSize = effectiveBatchSize();
        int outputCount = (total + batchSize - 1) / batchSize;
        for (int batchIndex = 0; batchIndex < outputCount; batchIndex++) {
            int start = batchIndex * batchSize;
            int end = Math.min(start + batchSize, total);
            String value = String.join(joinSeparator, records.subList(start, end));
            FlowFile out = buildOutput(source, start, total, end - start);
            if ("CSV".equals(format)) {
                String csv = header == null ? value : header + joinSeparator + value;
                out.setCsvData(csv);
                out.setAttribute("_dataFormat", "CSV");
            } else {
                out.setTextData(value);
                out.setAttribute("_dataFormat", "TEXT");
            }
            writeRecords(out);
        }
        logInfo("SplitRecord: " + format + " 拆分完成，输出 " + outputCount + " 个 FlowFile，共 " + total + " 条记录");
    }

    private int effectiveBatchSize() {
        return batchSize > 0 ? batchSize : 1;
    }

    private FlowFile buildOutput(FlowFile source, int index, int total, int count) {
        FlowFile output = new FlowFile();
        output.getAttributeMap().putAll(source.getAttributeMap());
        output.getStatusMap().putAll(source.getStatusMap());
        output.setAttribute("_recordIndex", index);
        output.setAttribute("_recordTotal", total);
        output.setAttribute("_recordCount", count);
        return output;
    }

    private boolean isJsonData(FlowFile flowFile) {
        return flowFile.getDataFormat() == FlowFile.DataFormat.JSON_ARRAY
            || flowFile.getDataFormat() == FlowFile.DataFormat.JSON_OBJECT
            || flowFile.getJsonArray() != null
            || flowFile.getJsonObject() != null;
    }

    private String resolveTextFormat(FlowFile flowFile) {
        if (flowFile.getDataFormat() == FlowFile.DataFormat.CSV) {
            return "CSV";
        }
        if (flowFile.getDataFormat() == FlowFile.DataFormat.TEXT) {
            return "TEXT";
        }
        if (flowFile.getDataFormat() == null) {
            if (flowFile.getTextData() != null) {
                return "TEXT";
            }
            if (flowFile.getCsvData() != null) {
                return "CSV";
            }
        }
        return null;
    }

    private String resolveTextContent(FlowFile flowFile, String format) {
        if ("CSV".equals(format)) {
            return firstNonEmpty(flowFile.getCsvData(), flowFile.getTextData());
        }
        return firstNonEmpty(flowFile.getTextData(), flowFile.getCsvData());
    }

    private String firstNonEmpty(String first, String second) {
        if (first != null && !first.isEmpty()) {
            return first;
        }
        if (second != null && !second.isEmpty()) {
            return second;
        }
        return null;
    }

    /**
     * 解析记录分隔符配置，默认换行，支持 \r\n、\n、\r、\t 或自定义字符串。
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
        if ("\\t".equals(raw) || "TAB".equalsIgnoreCase(raw) || "\t".equals(raw)) {
            return "\t";
        }
        return raw;
    }

    private boolean isNewlineSeparator(String separator) {
        return "\n".equals(separator) || "\r\n".equals(separator) || "\r".equals(separator);
    }

    private String stripBom(String text) {
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            return text.substring(1);
        }
        return text;
    }

    /**
     * 拆分文本。换行模式兼容 \r\n、\n、\r；自定义分隔符按字面量拆分。
     * 文本末尾的分隔符不会产生多余的空记录。
     */
    private List<String> splitLines(String text, String separator, boolean newlineSeparator) {
        List<String> lines = new ArrayList<>();
        if (text.isEmpty()) {
            return lines;
        }
        if (newlineSeparator) {
            StringBuilder current = new StringBuilder();
            int index = 0;
            int length = text.length();
            while (index < length) {
                char ch = text.charAt(index);
                if (ch == '\r' || ch == '\n') {
                    lines.add(current.toString());
                    current.setLength(0);
                    if (ch == '\r' && index + 1 < length && text.charAt(index + 1) == '\n') {
                        index += 2;
                    } else {
                        index++;
                    }
                    continue;
                }
                current.append(ch);
                index++;
            }
            if (current.length() > 0) {
                lines.add(current.toString());
            }
            return lines;
        }

        if (separator == null || separator.isEmpty()) {
            lines.add(text);
            return lines;
        }
        int start = 0;
        int index;
        while ((index = text.indexOf(separator, start)) >= 0) {
            lines.add(text.substring(start, index));
            start = index + separator.length();
        }
        if (start < text.length()) {
            lines.add(text.substring(start));
        }
        return lines;
    }

    public String getRecordSeparator() {
        return recordSeparator;
    }

    public void setRecordSeparator(String recordSeparator) {
        this.recordSeparator = recordSeparator;
    }

    public boolean isTrim() {
        return trim;
    }

    public void setTrim(boolean trim) {
        this.trim = trim;
    }

    public boolean isSkipEmpty() {
        return skipEmpty;
    }

    public void setSkipEmpty(boolean skipEmpty) {
        this.skipEmpty = skipEmpty;
    }

    public boolean isHasHeader() {
        return hasHeader;
    }

    public void setHasHeader(boolean hasHeader) {
        this.hasHeader = hasHeader;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = Math.max(batchSize, 1);
    }

    public void setBatchSize(String batchSize) {
        if (batchSize == null || batchSize.trim().isEmpty()) {
            return;
        }
        try {
            setBatchSize(Integer.parseInt(batchSize.trim()));
        } catch (NumberFormatException e) {
            this.batchSize = 1;
        }
    }
}
