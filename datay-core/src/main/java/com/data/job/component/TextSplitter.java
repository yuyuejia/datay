package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.ComponentField;
import com.data.job.ComponentFieldOption;
import com.data.job.ComponentFieldType;
import com.data.job.ComponentRegister;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.TableMeta;
import com.data.metadata.util.JsonTableMetaUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文本切分组件。
 *
 * <p>把上游每行文本切分为多个 chunk，每个 chunk 输出一行，并生成确定性的
 * {@code chunk_id}、{@code chunk_index}、{@code chunk_total} 与 {@code content_hash}，
 * 便于下游 Embedding 与 Milvus UPSERT。
 *
 * <p>支持三种策略：
 * <ul>
 *   <li>{@code FIXED}：按固定字符窗口切分；</li>
 *   <li>{@code RECURSIVE}：按分隔符递归切分，再按 chunkSize 合并；</li>
 *   <li>{@code MARKDOWN}：先按 Markdown 标题分节，再递归切分，标题会带入每个 chunk。</li>
 * </ul>
 */
@ComponentRegister(
    value = "TextSplitter",
    name = "文本切分",
    group = "数据处理",
    desc = "将上游文本按固定窗口、递归分隔符或 Markdown 标题切分为 chunk，并生成确定性 chunk_id 与元数据。",
    order = 18
)
public class TextSplitter extends FlowComponent {

    private static final int DEBUG_SAMPLE_DOCUMENTS = 3;
    private static final int MAX_CHUNK_SIZE = 100000;
    private static final Pattern MARKDOWN_HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final String DEFAULT_SEPARATORS = "\\n\\n|\\n|。|！|？|.|!|?|;|；|，|,| ";

    @ComponentField(
        key = "textField",
        label = "文本字段",
        type = ComponentFieldType.INPUT,
        group = "基础配置",
        order = 10,
        defaultValue = "content",
        required = true,
        help = "上游记录中存放待切分文本的字段名"
    )
    private String textField = "content";

    @ComponentField(
        key = "outputField",
        label = "输出文本字段",
        type = ComponentFieldType.INPUT,
        group = "基础配置",
        order = 20,
        defaultValue = "content",
        required = true,
        help = "chunk 文本写入的字段名；与文本字段相同时直接替换"
    )
    private String outputField = "content";

    @ComponentField(
        key = "strategy",
        label = "切分策略",
        type = ComponentFieldType.SELECT,
        group = "切分配置",
        order = 10,
        defaultValue = "RECURSIVE",
        options = {
            @ComponentFieldOption(value = "RECURSIVE", label = "RECURSIVE - 递归分隔符"),
            @ComponentFieldOption(value = "FIXED", label = "FIXED - 固定字符窗口"),
            @ComponentFieldOption(value = "MARKDOWN", label = "MARKDOWN - 按标题分节")
        },
        help = "中文和英文均按字符数计算"
    )
    private String strategy = "RECURSIVE";

    @ComponentField(
        key = "chunkSize",
        label = "分块大小",
        type = ComponentFieldType.NUMBER,
        group = "切分配置",
        order = 20,
        defaultValue = "800",
        min = 20,
        max = MAX_CHUNK_SIZE,
        help = "每个 chunk 的最大字符数"
    )
    private int chunkSize = 800;

    @ComponentField(
        key = "chunkOverlap",
        label = "重叠字符数",
        type = ComponentFieldType.NUMBER,
        group = "切分配置",
        order = 30,
        defaultValue = "100",
        min = 0,
        max = MAX_CHUNK_SIZE,
        help = "相邻 chunk 的重叠字符数，必须小于分块大小"
    )
    private int chunkOverlap = 100;

    @ComponentField(
        key = "minChunkSize",
        label = "最小分块大小",
        type = ComponentFieldType.NUMBER,
        group = "切分配置",
        order = 40,
        defaultValue = "0",
        min = 0,
        max = MAX_CHUNK_SIZE,
        help = "小于该长度的尾块会合并到上一块；0 表示不限制"
    )
    private int minChunkSize = 0;

    @ComponentField(
        key = "separators",
        label = "递归分隔符",
        type = ComponentFieldType.INPUT,
        group = "高级配置",
        order = 10,
        defaultValue = DEFAULT_SEPARATORS,
        help = "使用 | 分隔；支持 \\n、\\t 等转义。仅 RECURSIVE 策略使用"
    )
    private String separators;

    @ComponentField(
        key = "docIdField",
        label = "文档ID字段",
        type = ComponentFieldType.INPUT,
        group = "标识与元数据",
        order = 10,
        defaultValue = "doc_id",
        help = "优先读取上游该字段；缺失时依次回退 source/id/title，最后使用内容哈希"
    )
    private String docIdField = "doc_id";

    @ComponentField(
        key = "chunkIdField",
        label = "分块ID字段",
        type = ComponentFieldType.INPUT,
        group = "标识与元数据",
        order = 20,
        defaultValue = "chunk_id"
    )
    private String chunkIdField = "chunk_id";

    @ComponentField(
        key = "chunkIndexField",
        label = "分块序号字段",
        type = ComponentFieldType.INPUT,
        group = "标识与元数据",
        order = 30,
        defaultValue = "chunk_index"
    )
    private String chunkIndexField = "chunk_index";

    @ComponentField(
        key = "chunkIdType",
        label = "分块ID类型",
        type = ComponentFieldType.SELECT,
        group = "标识与元数据",
        order = 40,
        defaultValue = "STRING",
        options = {
            @ComponentFieldOption(value = "STRING", label = "STRING - 32 位十六进制"),
            @ComponentFieldOption(value = "INT64", label = "INT64 - 非负长整型")
        },
        help = "Milvus 主键为 Int64 时选择 INT64，VarChar 时选择 STRING"
    )
    private String chunkIdType = "STRING";

    @ComponentField(
        key = "chunkIdStrategy",
        label = "分块ID策略",
        type = ComponentFieldType.SELECT,
        group = "标识与元数据",
        order = 50,
        defaultValue = "DOC_INDEX",
        options = {
            @ComponentFieldOption(value = "DOC_INDEX", label = "DOC_INDEX - 文档ID + 分块序号"),
            @ComponentFieldOption(value = "CONTENT", label = "CONTENT - 文档ID + 序号 + 内容")
        },
        help = "DOC_INDEX 适合文档更新；CONTENT 对相同内容幂等"
    )
    private String chunkIdStrategy = "DOC_INDEX";

    @ComponentField(
        key = "keepSourceField",
        label = "保留原始文本字段",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 20,
        defaultValue = "false",
        help = "关闭时，若文本字段与输出字段不同，会从分块记录中移除原始全文字段"
    )
    private boolean keepSourceField = false;

    @ComponentField(
        key = "trim",
        label = "去除首尾空白",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 30,
        defaultValue = "true"
    )
    private boolean trim = true;

    @ComponentField(
        key = "skipEmpty",
        label = "跳过空分块",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 40,
        defaultValue = "true"
    )
    private boolean skipEmpty = true;

    public TextSplitter() {
        setType(ComponentType.OPERATOR);
    }

    @Override
    public void execute(FlowFile flowFile) {
        if (flowFile.getAttribute("_end") != null) {
            writeRecords(flowFile);
            return;
        }

        JSONArray records = flowFile.getJsonArray();
        if (records != null) {
            processArray(flowFile, records);
            return;
        }

        JSONObject single = flowFile.getJsonObject();
        if (single != null) {
            JSONArray input = new JSONArray();
            input.add(single);
            processArray(flowFile, input);
            return;
        }

        String text = flowFile.getTextData();
        if (text != null) {
            JSONObject record = new JSONObject();
            record.put(resolveTextField(), text);
            JSONArray input = new JSONArray();
            input.add(record);
            processArray(flowFile, input);
            return;
        }

        writeRecords(flowFile);
    }

    private void processArray(FlowFile flowFile, JSONArray records) {
        int limit = records.size();
        if (getContext() != null && getContext().isDebugMode() && limit > DEBUG_SAMPLE_DOCUMENTS) {
            limit = DEBUG_SAMPLE_DOCUMENTS;
            logInfo("调试模式：仅切分前 " + limit + " 条文档（共 " + records.size() + " 条）");
        }

        JSONArray output = new JSONArray();
        for (int i = 0; i < limit; i++) {
            Object item = records.get(i);
            JSONObject record;
            if (item instanceof JSONObject object) {
                record = object;
            } else {
                record = new JSONObject();
                record.put(resolveTextField(), item == null ? "" : String.valueOf(item));
            }
            output.addAll(splitRecord(record));
        }

        FlowFile outFile = new FlowFile();
        outFile.getAttributeMap().putAll(flowFile.getAttributeMap());
        outFile.setJsonArray(output);
        updateTableMeta(outFile, flowFile, output);
        writeRecords(outFile);
    }

    private List<JSONObject> splitRecord(JSONObject record) {
        String text = stringValue(record.get(resolveTextField()));
        if (trim) {
            text = text.trim();
        }
        if (text.isEmpty()) {
            if (skipEmpty) {
                logInfo("文本切分跳过空文本记录");
                return List.of();
            }
            return List.of(new JSONObject(record));
        }

        List<String> chunks = splitText(text);
        List<String> filtered = new ArrayList<>(chunks.size());
        for (String chunk : chunks) {
            String value = trim ? chunk.trim() : chunk;
            if (value.isEmpty() && skipEmpty) {
                continue;
            }
            filtered.add(value);
        }
        if (filtered.isEmpty()) {
            return List.of();
        }

        String docId = resolveDocId(record, text);
        List<JSONObject> result = new ArrayList<>(filtered.size());
        for (int i = 0; i < filtered.size(); i++) {
            String chunk = filtered.get(i);
            JSONObject out = new JSONObject(record);
            out.put(resolveOutputField(), chunk);
            if (!resolveTextField().equals(resolveOutputField()) && !keepSourceField) {
                out.remove(resolveTextField());
            }
            out.put(resolveDocIdField(), docId);
            out.put(resolveChunkIndexField(), i);
            out.put("chunk_total", filtered.size());
            out.put("content_hash", sha256Hex(chunk));
            out.put(resolveChunkIdField(), buildChunkId(docId, i, chunk));
            result.add(out);
        }
        logInfo("文本切分完成：doc_id=" + docId + "，chunks=" + result.size());
        return result;
    }

    private List<String> splitText(String text) {
        int size = Math.max(1, Math.min(chunkSize, MAX_CHUNK_SIZE));
        int overlap = Math.max(0, Math.min(chunkOverlap, size - 1));
        String mode = strategy == null ? "RECURSIVE" : strategy.trim().toUpperCase(Locale.ROOT);
        if ("FIXED".equals(mode)) {
            return fixedSplit(text, size, overlap);
        }
        if ("MARKDOWN".equals(mode)) {
            return markdownSplit(text, size, overlap);
        }
        return recursiveSplit(text, size, overlap);
    }

    private List<String> recursiveSplit(String text, int size, int overlap) {
        List<String> atoms = new ArrayList<>();
        collectRecursiveAtoms(text, size, parseSeparators(), 0, atoms);
        return mergeAtoms(atoms, size, overlap);
    }

    private void collectRecursiveAtoms(String text, int size, List<String> separators, int separatorIndex, List<String> atoms) {
        if (text == null || text.isEmpty()) {
            return;
        }
        if (text.length() <= size) {
            atoms.add(text);
            return;
        }
        if (separatorIndex >= separators.size()) {
            atoms.addAll(fixedSplit(text, size, 0));
            return;
        }
        String separator = separators.get(separatorIndex);
        List<String> pieces = splitKeepingSeparator(text, separator);
        if (pieces.size() <= 1) {
            collectRecursiveAtoms(text, size, separators, separatorIndex + 1, atoms);
            return;
        }
        for (String piece : pieces) {
            if (piece.isEmpty()) {
                continue;
            }
            if (piece.length() <= size) {
                atoms.add(piece);
            } else {
                collectRecursiveAtoms(piece, size, separators, separatorIndex + 1, atoms);
            }
        }
    }

    private List<String> mergeAtoms(List<String> atoms, int size, int overlap) {
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String atom : atoms) {
            if (atom == null || atom.isEmpty()) {
                continue;
            }
            if (current.length() + atom.length() <= size) {
                current.append(atom);
                continue;
            }
            if (current.length() > 0) {
                chunks.add(current.toString());
                String tail = tail(current.toString(), overlap);
                if (tail.length() + atom.length() > size) {
                    tail = tail(tail, Math.max(0, size - atom.length()));
                }
                current.setLength(0);
                current.append(tail);
            }
            if (atom.length() > size) {
                if (current.length() > 0) {
                    chunks.add(current.toString());
                    current.setLength(0);
                }
                chunks.addAll(fixedSplit(atom, size, 0));
            } else {
                current.append(atom);
            }
        }
        if (current.length() > 0) {
            chunks.add(current.toString());
        }
        if (minChunkSize > 0 && chunks.size() > 1) {
            String last = chunks.get(chunks.size() - 1);
            if (last.length() < minChunkSize) {
                int previous = chunks.size() - 2;
                chunks.set(previous, chunks.get(previous) + last);
                chunks.remove(chunks.size() - 1);
            }
        }
        return chunks;
    }

    private List<String> markdownSplit(String text, int size, int overlap) {
        List<Section> sections = splitMarkdownSections(text);
        if (sections.isEmpty()) {
            return recursiveSplit(text, size, overlap);
        }
        List<String> chunks = new ArrayList<>();
        for (Section section : sections) {
            String heading = section.heading == null ? "" : section.heading + "\n";
            String body = section.body;
            if (body.isEmpty()) {
                if (!heading.isEmpty()) {
                    chunks.add(heading.trim());
                }
                continue;
            }
            int bodySize = Math.max(20, size - heading.length());
            List<String> bodyChunks = body.length() <= bodySize
                ? List.of(body)
                : recursiveSplit(body, bodySize, overlap);
            for (String bodyChunk : bodyChunks) {
                String chunk = heading + bodyChunk;
                if (!chunk.trim().isEmpty()) {
                    chunks.add(chunk);
                }
            }
        }
        return chunks;
    }

    private List<Section> splitMarkdownSections(String text) {
        List<Section> sections = new ArrayList<>();
        String[] lines = text.split("\\n", -1);
        String currentHeading = null;
        StringBuilder body = new StringBuilder();
        for (String line : lines) {
            Matcher matcher = MARKDOWN_HEADING.matcher(line);
            if (matcher.matches()) {
                if (currentHeading != null || body.length() > 0) {
                    sections.add(new Section(currentHeading, trimBody(body)));
                }
                currentHeading = line;
                body.setLength(0);
            } else {
                if (body.length() > 0) {
                    body.append('\n');
                }
                body.append(line);
            }
        }
        if (currentHeading != null || body.length() > 0) {
            sections.add(new Section(currentHeading, trimBody(body)));
        }
        return sections;
    }

    private String trimBody(StringBuilder body) {
        String value = body.toString();
        return value.trim().isEmpty() ? "" : value;
    }

    private List<String> fixedSplit(String text, int size, int overlap) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        int[] codePoints = text.codePoints().toArray();
        int step = Math.max(1, size - overlap);
        List<String> chunks = new ArrayList<>();
        for (int start = 0; start < codePoints.length; start += step) {
            int end = Math.min(codePoints.length, start + size);
            chunks.add(new String(codePoints, start, end - start));
            if (end == codePoints.length) {
                break;
            }
        }
        return chunks;
    }

    private List<String> splitKeepingSeparator(String text, String separator) {
        if (separator == null || separator.isEmpty()) {
            return List.of(text);
        }
        List<String> pieces = new ArrayList<>();
        int start = 0;
        int index;
        while ((index = text.indexOf(separator, start)) >= 0) {
            int end = index + separator.length();
            pieces.add(text.substring(start, end));
            start = end;
        }
        if (start < text.length()) {
            pieces.add(text.substring(start));
        }
        return pieces;
    }

    private List<String> parseSeparators() {
        String raw = separators;
        if (raw == null || raw.isBlank()) {
            raw = DEFAULT_SEPARATORS;
        }
        List<String> result = new ArrayList<>();
        for (String item : raw.split("\\|", -1)) {
            String value = unescape(item);
            if (!value.isEmpty()) {
                result.add(value);
            }
        }
        return result.isEmpty() ? List.of("\n\n", "\n", "。", ".", " ") : result;
    }

    private static String unescape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(++i);
                switch (next) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case '\\' -> sb.append('\\');
                    default -> sb.append(next);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 从尾部截取最多 maxChars 个字符，并避免从代理对中间截断。
     */
    static String tail(String text, int maxChars) {
        if (text == null || text.isEmpty() || maxChars <= 0) {
            return "";
        }
        int start = Math.max(0, text.length() - maxChars);
        if (start > 0 && start < text.length() && Character.isLowSurrogate(text.charAt(start))) {
            start--;
        }
        return text.substring(start);
    }

    private String resolveDocId(JSONObject record, String text) {
        for (String field : new String[] { resolveDocIdField(), "source", "id", "title" }) {
            String value = stringValue(record.get(field));
            if (!value.isBlank()) {
                return value.trim();
            }
        }
        return "doc-" + sha256Hex(text).substring(0, 16);
    }

    private Object buildChunkId(String docId, int index, String chunk) {
        String seed = docId + ":" + index;
        if ("CONTENT".equalsIgnoreCase(chunkIdStrategy)) {
            seed += ":" + chunk;
        }
        String hex = sha256Hex(seed);
        if ("INT64".equalsIgnoreCase(chunkIdType)) {
            long value = Long.parseUnsignedLong(hex.substring(0, 16), 16) & Long.MAX_VALUE;
            return value == 0 ? 1L : value;
        }
        return hex.substring(0, 32);
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >>> 4) & 0x0f, 16));
                sb.append(Character.forDigit(b & 0x0f, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JVM 不支持 SHA-256", e);
        }
    }

    private void updateTableMeta(FlowFile outFile, FlowFile inFile, JSONArray output) {
        Object meta = inFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        TableMeta existing = meta instanceof TableMeta ? (TableMeta) meta : null;
        String dbType = existing != null && existing.getDbType() != null ? existing.getDbType() : "mysql";
        TableMeta tableMeta = JsonTableMetaUtils.build(output, dbType);
        if (tableMeta != null) {
            if (existing != null) {
                tableMeta.setTable(existing.getTable());
                tableMeta.setSchema(existing.getSchema());
                tableMeta.setCatalog(existing.getCatalog());
            }
            outFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, tableMeta);
        } else if (existing != null) {
            outFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, existing);
        }
    }

    private String resolveTextField() {
        return textField == null || textField.isBlank() ? "content" : textField.trim();
    }

    private String resolveOutputField() {
        return outputField == null || outputField.isBlank() ? resolveTextField() : outputField.trim();
    }

    private String resolveDocIdField() {
        return docIdField == null || docIdField.isBlank() ? "doc_id" : docIdField.trim();
    }

    private String resolveChunkIdField() {
        return chunkIdField == null || chunkIdField.isBlank() ? "chunk_id" : chunkIdField.trim();
    }

    private String resolveChunkIndexField() {
        return chunkIndexField == null || chunkIndexField.isBlank() ? "chunk_index" : chunkIndexField.trim();
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private record Section(String heading, String body) {}

    public void setTextField(String textField) {
        this.textField = textField;
    }

    public void setOutputField(String outputField) {
        this.outputField = outputField;
    }

    public void setStrategy(String strategy) {
        this.strategy = strategy;
    }

    public void setChunkSize(int chunkSize) {
        this.chunkSize = chunkSize;
    }

    public void setChunkOverlap(int chunkOverlap) {
        this.chunkOverlap = chunkOverlap;
    }

    public void setMinChunkSize(int minChunkSize) {
        this.minChunkSize = minChunkSize;
    }

    public void setSeparators(String separators) {
        this.separators = separators;
    }

    public void setDocIdField(String docIdField) {
        this.docIdField = docIdField;
    }

    public void setChunkIdField(String chunkIdField) {
        this.chunkIdField = chunkIdField;
    }

    public void setChunkIndexField(String chunkIndexField) {
        this.chunkIndexField = chunkIndexField;
    }

    public void setChunkIdType(String chunkIdType) {
        this.chunkIdType = chunkIdType;
    }

    public void setChunkIdStrategy(String chunkIdStrategy) {
        this.chunkIdStrategy = chunkIdStrategy;
    }

    public void setKeepSourceField(boolean keepSourceField) {
        this.keepSourceField = keepSourceField;
    }

    public void setTrim(boolean trim) {
        this.trim = trim;
    }

    public void setSkipEmpty(boolean skipEmpty) {
        this.skipEmpty = skipEmpty;
    }
}
