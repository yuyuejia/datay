package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.ai.embedding.EmbeddingClient;
import com.data.ai.embedding.EmbeddingClientConfig;
import com.data.ai.embedding.OpenAiEmbeddingClient;
import com.data.job.ComponentField;
import com.data.job.ComponentFieldType;
import com.data.job.ComponentRegister;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.TableMeta;
import com.data.metadata.util.JsonTableMetaUtils;
import java.util.ArrayList;
import java.util.List;

/**
 * 文本向量化组件。
 *
 * <p>按批调用 OpenAI 兼容的 {@code /embeddings} 接口，将文本字段转换为向量字段。
 * 连接参数由平台服务配置注入，避免在任务 JSON 中暴露 API Key。
 *
 * <p>输出 FlowFile 会写入 {@code _embedding_dimension} / {@code _embedding_model} 属性，
 * 供 MilvusOutput 自动建集合时校验向量维度。
 */
@ComponentRegister(
    value = "EmbeddingComponent",
    name = "文本向量化",
    group = "数据处理",
    desc = "按批调用 OpenAI 兼容的 Embedding 接口，将文本字段转换为向量字段，并携带模型与维度信息。",
    order = 20
)
public class EmbeddingComponent extends FlowComponent {

    private static final int DEBUG_SAMPLE_ROWS = 3;

    @ComponentField(
        key = "textField",
        label = "文本字段",
        type = ComponentFieldType.INPUT,
        group = "基础配置",
        order = 10,
        defaultValue = "content",
        required = true,
        help = "上游记录中存放待向量化文本的字段名"
    )
    private String textField = "content";

    @ComponentField(
        key = "outputField",
        label = "向量字段",
        type = ComponentFieldType.INPUT,
        group = "基础配置",
        order = 20,
        defaultValue = "embedding",
        required = true,
        help = "向量写入的字段名，例如 Milvus 的 vector 字段名"
    )
    private String outputField = "embedding";

    @ComponentField(
        key = "batchSize",
        label = "每批条数",
        type = ComponentFieldType.NUMBER,
        group = "向量化配置",
        order = 10,
        defaultValue = "64",
        min = 1,
        max = 2048,
        help = "单次 Embedding 请求的最大文本条数"
    )
    private int batchSize = 64;

    @ComponentField(
        key = "normalize",
        label = "L2 归一化",
        type = ComponentFieldType.SWITCH,
        group = "向量化配置",
        order = 20,
        defaultValue = "false",
        help = "部分模型返回非归一化向量；使用 COSINE 度量时通常不需要开启"
    )
    private boolean normalize = false;

    @ComponentField(
        key = "skipEmpty",
        label = "跳过空文本",
        type = ComponentFieldType.SWITCH,
        group = "向量化配置",
        order = 30,
        defaultValue = "true",
        help = "开启后空文本记录不会输出，避免向 Milvus 写入空向量"
    )
    private boolean skipEmpty = true;

    private String baseUrl;
    private String apiKey;
    private String model = "text-embedding-3-small";
    private int timeoutSeconds = 60;
    private int retryCount = 2;
    private int retryIntervalMillis = 1000;
    private int dimensions = 0;

    private transient EmbeddingClient client;

    public EmbeddingComponent() {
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
        if (getContext() != null && getContext().isDebugMode() && limit > DEBUG_SAMPLE_ROWS) {
            limit = DEBUG_SAMPLE_ROWS;
            logInfo("调试模式：仅向量化前 " + limit + " 条记录（共 " + records.size() + " 条）");
        }

        List<JSONObject> accepted = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < limit; i++) {
            Object item = records.get(i);
            JSONObject record;
            if (item instanceof JSONObject object) {
                record = object;
            } else {
                record = new JSONObject();
                record.put(resolveTextField(), item == null ? "" : String.valueOf(item));
            }
            String text = stringValue(record.get(resolveTextField()));
            if (text.isBlank()) {
                if (skipEmpty) {
                    logInfo("文本向量化跳过空文本记录，row=" + (i + 1));
                    continue;
                }
                accepted.add(record);
                texts.add("");
                continue;
            }
            accepted.add(record);
            texts.add(text);
        }

        if (accepted.isEmpty()) {
            JSONArray empty = new JSONArray();
            FlowFile outFile = new FlowFile();
            outFile.getAttributeMap().putAll(flowFile.getAttributeMap());
            outFile.setJsonArray(empty);
            writeRecords(outFile);
            return;
        }

        List<float[]> vectors = getClient().embedAll(texts);
        int dimension = getClient().dimensions();
        for (float[] vector : vectors) {
            if (vector != null && vector.length > 0) {
                dimension = vector.length;
                break;
            }
        }

        JSONArray output = new JSONArray(accepted.size());
        for (int i = 0; i < accepted.size(); i++) {
            JSONObject record = accepted.get(i);
            if (i < vectors.size() && vectors.get(i) != null && vectors.get(i).length > 0) {
                JSONArray vector = new JSONArray(vectors.get(i).length);
                for (float value : vectors.get(i)) {
                    vector.add(value);
                }
                record.put(resolveOutputField(), vector);
            }
            output.add(record);
        }

        FlowFile outFile = new FlowFile();
        outFile.getAttributeMap().putAll(flowFile.getAttributeMap());
        outFile.setAttribute("_embedding_dimension", dimension);
        outFile.setAttribute("_embedding_model", model);
        outFile.setAttribute("_embedding_provider", "openai");
        outFile.setJsonArray(output);
        updateTableMeta(outFile, flowFile, output);
        writeRecords(outFile);
        logInfo(
            "文本向量化完成：rows=" + output.size() + "，batches=" + ((texts.size() + Math.max(1, batchSize) - 1) / Math.max(1, batchSize))
                + "，dimension=" + dimension + "，model=" + model
        );
    }

    private EmbeddingClient getClient() {
        if (client != null) {
            return client;
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("未配置 Embedding 服务地址，请在「服务配置 · 向量化」中设置 baseUrl");
        }
        EmbeddingClientConfig config = new EmbeddingClientConfig();
        config.setBaseUrl(baseUrl);
        config.setApiKey(apiKey);
        config.setModel(model);
        config.setTimeoutSeconds(timeoutSeconds);
        config.setBatchSize(batchSize);
        config.setRetryCount(retryCount);
        config.setRetryIntervalMillis(retryIntervalMillis);
        config.setDimensions(dimensions);
        config.setNormalize(normalize);
        client = new OpenAiEmbeddingClient(config);
        if (!client.available()) {
            throw new IllegalStateException("Embedding 服务不可用，请检查 baseUrl 配置");
        }
        return client;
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
        return outputField == null || outputField.isBlank() ? "embedding" : outputField.trim();
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    @Override
    public void stop() {
        super.stop();
        if (client instanceof OpenAiEmbeddingClient openAi) {
            openAi.close();
        }
        client = null;
    }

    public void setTextField(String textField) {
        this.textField = textField;
    }

    public void setOutputField(String outputField) {
        this.outputField = outputField;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public void setNormalize(boolean normalize) {
        this.normalize = normalize;
    }

    public void setSkipEmpty(boolean skipEmpty) {
        this.skipEmpty = skipEmpty;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public void setRetryCount(int retryCount) {
        this.retryCount = retryCount;
    }

    public void setRetryIntervalMillis(int retryIntervalMillis) {
        this.retryIntervalMillis = retryIntervalMillis;
    }

    public void setDimensions(int dimensions) {
        this.dimensions = dimensions;
    }
}
