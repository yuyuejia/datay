package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.data.datasource.DataSourceConnection;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.provider.milvus.MilvusCollectionSpec;
import com.data.datasource.provider.milvus.MilvusConnection;
import com.data.job.ComponentField;
import com.data.job.ComponentFieldOption;
import com.data.job.ComponentFieldType;
import com.data.job.ComponentRegister;
import com.data.job.DatasourceInfo;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Milvus 数据输出组件（非 JDBC）。
 *
 * <p>将上游数据按批写入已存在的 Milvus collection：
 * <ul>
 *   <li>{@code APPEND}：insert；</li>
 *   <li>{@code UPSERT}：按 collection 主键覆盖写入（autoId collection 不支持）；</li>
 *   <li>{@code OVERWRITE}：首批写入前清空 collection（2.6+ 使用 truncate，2.4/2.5 退化为删除全部实体），再 insert。</li>
 * </ul>
 *
 * <p>目标 collection 默认必须已存在；开启「自动建集合」后会按上游元数据创建 collection、
 * 向量索引并 load，同时校验向量维度。autoId collection 会自动忽略输入中的主键字段；
 * 非动态字段 collection 会过滤掉 schema 之外的字段。
 */
@ComponentRegister(
    value = "MilvusOutput",
    name = "Milvus 输出",
    group = "数据输出",
    desc = "将上游数据流按批写入已存在的 Milvus collection（支持 append / upsert / overwrite）。",
    order = 15
)
public class MilvusOutput extends FlowComponent {

    @ComponentField(
        key = "sourceId",
        label = "Milvus 数据源",
        type = ComponentFieldType.DATASOURCE,
        dataSourceType = "MILVUS",
        required = true,
        group = "基础配置",
        order = 10
    )
    private DatasourceInfo sourceId;

    /**
     * Milvus database。由数据源选择器根据所选数据源的默认 Schema 自动写入，不在组件表单中单独展示。
     */
    private String schema;

    @ComponentField(
        label = "Collection",
        type = ComponentFieldType.TABLE,
        group = "基础配置",
        order = 30,
        required = true,
        dataSourceField = "sourceId",
        schemaField = "schema",
        placeholder = "选择已存在的 collection"
    )
    private String table;

    @ComponentField(
        label = "写入模式",
        type = ComponentFieldType.SELECT,
        group = "写入配置",
        order = 10,
        defaultValue = "APPEND",
        options = {
            @ComponentFieldOption(value = "APPEND", label = "APPEND - 追加写入"),
            @ComponentFieldOption(value = "UPSERT", label = "UPSERT - 按主键覆盖（autoId 不支持）"),
            @ComponentFieldOption(value = "OVERWRITE", label = "OVERWRITE - 首批前清空再写入")
        },
        help = "目标 collection 不存在时可开启「自动建集合」；autoId collection 不使用 UPSERT"
    )
    private String model = "APPEND";

    @ComponentField(
        label = "每批写入条数",
        type = ComponentFieldType.NUMBER,
        group = "写入配置",
        order = 20,
        defaultValue = "500",
        min = 1,
        max = 16384,
        help = "单个 Milvus insert/upsert 请求的最大实体数"
    )
    private int batchSize = 500;

    @ComponentField(
        key = "autoCreate",
        label = "自动建集合",
        type = ComponentFieldType.SWITCH,
        group = "自动建集合",
        order = 10,
        defaultValue = "false",
        help = "开启后目标 collection 不存在时，按上游字段自动创建 schema、向量索引并 load"
    )
    private boolean autoCreate = false;

    @ComponentField(
        key = "primaryKeyField",
        label = "主键字段",
        type = ComponentFieldType.INPUT,
        group = "自动建集合",
        order = 20,
        defaultValue = "chunk_id",
        dependsOn = "autoCreate",
        visibleWhen = { "true" },
        help = "TextSplitter 默认输出 chunk_id；如使用其它主键请修改"
    )
    private String primaryKeyField = "chunk_id";

    @ComponentField(
        key = "primaryKeyType",
        label = "主键类型",
        type = ComponentFieldType.SELECT,
        group = "自动建集合",
        order = 30,
        defaultValue = "VARCHAR",
        dependsOn = "autoCreate",
        visibleWhen = { "true" },
        options = {
            @ComponentFieldOption(value = "VARCHAR", label = "VARCHAR - 字符串主键"),
            @ComponentFieldOption(value = "INT64", label = "INT64 - 长整型主键")
        },
        help = "TextSplitter 的 chunk_id 类型需与这里保持一致"
    )
    private String primaryKeyType = "VARCHAR";

    @ComponentField(
        key = "autoId",
        label = "autoId 主键",
        type = ComponentFieldType.SWITCH,
        group = "自动建集合",
        order = 40,
        defaultValue = "false",
        dependsOn = "autoCreate",
        visibleWhen = { "true" },
        help = "autoId collection 不支持 UPSERT；需要幂等写入时请关闭"
    )
    private boolean autoId = false;

    @ComponentField(
        key = "vectorField",
        label = "向量字段",
        type = ComponentFieldType.INPUT,
        group = "自动建集合",
        order = 50,
        defaultValue = "embedding",
        dependsOn = "autoCreate",
        visibleWhen = { "true" }
    )
    private String vectorField = "embedding";

    @ComponentField(
        key = "dimension",
        label = "向量维度",
        type = ComponentFieldType.NUMBER,
        group = "自动建集合",
        order = 60,
        defaultValue = "0",
        min = 0,
        max = 32768,
        dependsOn = "autoCreate",
        visibleWhen = { "true" },
        help = "0 表示读取上游 _embedding_dimension 属性；EmbeddingComponent 会自动写入该属性"
    )
    private int dimension = 0;

    @ComponentField(
        key = "metricType",
        label = "度量方式",
        type = ComponentFieldType.SELECT,
        group = "自动建集合",
        order = 70,
        defaultValue = "COSINE",
        dependsOn = "autoCreate",
        visibleWhen = { "true" },
        options = {
            @ComponentFieldOption(value = "COSINE", label = "COSINE"),
            @ComponentFieldOption(value = "IP", label = "IP"),
            @ComponentFieldOption(value = "L2", label = "L2")
        }
    )
    private String metricType = "COSINE";

    @ComponentField(
        key = "indexType",
        label = "索引类型",
        type = ComponentFieldType.SELECT,
        group = "自动建集合",
        order = 80,
        defaultValue = "AUTOINDEX",
        dependsOn = "autoCreate",
        visibleWhen = { "true" },
        options = {
            @ComponentFieldOption(value = "AUTOINDEX", label = "AUTOINDEX"),
            @ComponentFieldOption(value = "HNSW", label = "HNSW"),
            @ComponentFieldOption(value = "IVF_FLAT", label = "IVF_FLAT")
        }
    )
    private String indexType = "AUTOINDEX";

    @ComponentField(
        key = "enableDynamicField",
        label = "启用动态字段",
        type = ComponentFieldType.SWITCH,
        group = "自动建集合",
        order = 90,
        defaultValue = "true",
        dependsOn = "autoCreate",
        visibleWhen = { "true" }
    )
    private boolean enableDynamicField = true;

    @ComponentField(
        key = "varcharMaxLength",
        label = "VarChar 最大长度",
        type = ComponentFieldType.NUMBER,
        group = "自动建集合",
        order = 100,
        defaultValue = "65535",
        min = 1,
        max = 65535,
        dependsOn = "autoCreate",
        visibleWhen = { "true" }
    )
    private int varcharMaxLength = 65535;

    private final Set<String> preparedCollections = new HashSet<>();

    public MilvusOutput() {
        setType(ComponentType.SINK);
    }

    @Override
    public void execute(FlowFile flowFile) {
        if (flowFile == null || flowFile.getAttribute("_end") != null) {
            return;
        }
        if (getContext() != null && getContext().isDebugMode()) {
            logInfo("调试模式：跳过写入 Milvus");
            return;
        }
        if (sourceId == null) {
            throw new IllegalArgumentException("MilvusOutput 未配置数据源");
        }

        JSONArray records = flowFile.getJsonArray();
        if (records == null || records.isEmpty()) {
            return;
        }

        String collection = resolveCollection(flowFile);
        String database = schema != null && !schema.trim().isEmpty()
            ? schema.trim()
            : sourceId.getDbschema();
        String writeMode = model == null ? "APPEND" : model.trim().toUpperCase();
        int effectiveBatch = (int) Math.max(1, Math.min(batchSize, 16384));

        List<Map<String, Object>> rows = new ArrayList<>(records.size());
        for (Object item : records) {
            Map<String, Object> row = new LinkedHashMap<>();
            if (item instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    row.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            } else {
                row.put("value", item);
            }
            rows.add(row);
        }

        try (DataSourceConnection connection = DataSourceProviderFactory.connect(sourceId)) {
            if (!(connection instanceof MilvusConnection milvus)) {
                throw new IllegalStateException(
                    "MilvusOutput 需要 Milvus 数据源，实际类型: " + sourceId.getType()
                );
            }

            String preparedKey = database + "\u0000" + collection;
            if (preparedCollections.add(preparedKey)) {
                prepareCollection(milvus, flowFile, database, collection, rows);
                if ("OVERWRITE".equals(writeMode)) {
                    milvus.truncateCollection(database, collection);
                    logInfo("已清空 Milvus collection " + collection + "（OVERWRITE 模式）");
                }
            }

            String insertMode = "UPSERT".equals(writeMode) ? "UPSERT" : "INSERT";
            int written = 0;
            for (int offset = 0; offset < rows.size(); offset += effectiveBatch) {
                List<Map<String, Object>> batch = rows.subList(offset, Math.min(offset + effectiveBatch, rows.size()));
                written += milvus.insertEntities(database, collection, batch, insertMode);
            }
            logInfo("已写入 " + written + " 条记录到 Milvus collection " + collection + "，写入模式：" + writeMode);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            logError("写入 Milvus 失败，collection：" + collection + "，" + e.getMessage());
            throw new RuntimeException("写入 Milvus 失败", e);
        }
    }

    private void prepareCollection(
        MilvusConnection milvus,
        FlowFile flowFile,
        String database,
        String collection,
        List<Map<String, Object>> rows
    ) throws Exception {
        if (autoCreate) {
            MilvusCollectionSpec spec = buildCollectionSpec(flowFile, rows);
            milvus.ensureCollection(database, collection, spec);
            logInfo("Milvus collection 已就绪: " + collection + "，dimension=" + spec.getDimension());
        } else if (!milvus.hasCollection(database, collection)) {
            throw new IllegalArgumentException("Milvus collection 不存在: " + collection + "，请先创建或开启「自动建集合」");
        }
        milvus.validateVectorDimensions(database, collection, rows, resolveVectorField());
    }

    private MilvusCollectionSpec buildCollectionSpec(FlowFile flowFile, List<Map<String, Object>> rows) {
        MilvusCollectionSpec spec = new MilvusCollectionSpec();
        spec.setPrimaryKeyField(resolvePrimaryKeyField());
        spec.setPrimaryKeyType(primaryKeyType == null ? "VARCHAR" : primaryKeyType);
        spec.setAutoId(autoId);
        spec.setVectorField(resolveVectorField());
        spec.setDimension(resolveDimension(flowFile));
        spec.setMetricType(metricType);
        spec.setIndexType(indexType);
        spec.setEnableDynamicField(enableDynamicField);
        spec.setVarcharMaxLength(varcharMaxLength);
        spec.setScalarFields(inferScalarFields(flowFile, rows));
        return spec;
    }

    private int resolveDimension(FlowFile flowFile) {
        if (dimension > 0) {
            return dimension;
        }
        Object value = flowFile.getAttribute("_embedding_dimension");
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                // ignore
            }
        }
        return 0;
    }

    private Map<String, String> inferScalarFields(FlowFile flowFile, List<Map<String, Object>> rows) {
        Map<String, String> fields = new LinkedHashMap<>();
        String primaryKey = resolvePrimaryKeyField();
        String vector = resolveVectorField();
        Object meta = flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        if (meta instanceof TableMeta tableMeta) {
            for (ColumnMeta column : tableMeta.columns()) {
                String name = column.getName();
                if (skipScalarField(name, primaryKey, vector)) {
                    continue;
                }
                String type = column.getType();
                if (type != null && type.toUpperCase(Locale.ROOT).contains("VECTOR")) {
                    continue;
                }
                fields.put(name, mapScalarType(type));
            }
        }
        for (Map<String, Object> row : rows) {
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                String name = entry.getKey();
                if (skipScalarField(name, primaryKey, vector) || fields.containsKey(name)) {
                    continue;
                }
                fields.put(name, mapValueType(entry.getValue()));
            }
        }
        return fields;
    }

    private static boolean skipScalarField(String name, String primaryKey, String vector) {
        return name == null
            || name.isBlank()
            || name.equals(primaryKey)
            || name.equals(vector)
            || "$meta".equals(name);
    }

    private static String mapScalarType(String type) {
        if (type == null || type.isBlank()) {
            return "VarChar";
        }
        String value = type.toUpperCase(Locale.ROOT);
        if (value.contains("INT") || value.contains("LONG")) {
            return "Int64";
        }
        if (value.contains("DOUBLE") || value.contains("FLOAT") || value.contains("DECIMAL") || value.contains("NUMERIC")) {
            return "Double";
        }
        if (value.contains("BOOL")) {
            return "Bool";
        }
        if (value.contains("JSON") || value.contains("ARRAY") || value.contains("MAP") || value.contains("OBJECT")) {
            return "JSON";
        }
        return "VarChar";
    }

    private static String mapValueType(Object value) {
        if (value instanceof Boolean) {
            return "Bool";
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.scale() > 0 ? "Double" : "Int64";
        }
        if (value instanceof Float || value instanceof Double) {
            return "Double";
        }
        if (value instanceof Number) {
            return "Int64";
        }
        if (value instanceof Map || value instanceof Collection || (value != null && value.getClass().isArray())) {
            return "JSON";
        }
        return "VarChar";
    }

    private String resolvePrimaryKeyField() {
        return primaryKeyField == null || primaryKeyField.isBlank() ? "chunk_id" : primaryKeyField.trim();
    }

    private String resolveVectorField() {
        return vectorField == null || vectorField.isBlank() ? "embedding" : vectorField.trim();
    }

    private String resolveCollection(FlowFile flowFile) {
        if (this.table != null && !this.table.trim().isEmpty()) {
            return this.table.trim();
        }
        Object tableAttr = flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE);
        if (tableAttr != null) {
            return tableAttr.toString();
        }
        TableMeta tableMeta = (TableMeta) flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        if (tableMeta != null && tableMeta.getTable() != null) {
            return tableMeta.getTable();
        }
        throw new IllegalArgumentException("未配置目标 collection，且无法从 flowfile 属性获取表名");
    }

    public void setSourceId(DatasourceInfo sourceId) {
        this.sourceId = sourceId;
    }

    public void setDatasource(DatasourceInfo datasource) {
        this.sourceId = datasource;
    }

    public void setSchema(String schema) {
        this.schema = schema;
    }

    public void setTable(String table) {
        this.table = table;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public void setBatchSize(String batchSize) {
        if (batchSize != null && !batchSize.trim().isEmpty()) {
            try {
                this.batchSize = Integer.parseInt(batchSize.trim());
            } catch (NumberFormatException ignored) {
                this.batchSize = 500;
            }
        }
    }

    public void setAutoCreate(boolean autoCreate) {
        this.autoCreate = autoCreate;
    }

    public void setPrimaryKeyField(String primaryKeyField) {
        this.primaryKeyField = primaryKeyField;
    }

    public void setPrimaryKeyType(String primaryKeyType) {
        this.primaryKeyType = primaryKeyType;
    }

    public void setAutoId(boolean autoId) {
        this.autoId = autoId;
    }

    public void setVectorField(String vectorField) {
        this.vectorField = vectorField;
    }

    public void setDimension(int dimension) {
        this.dimension = dimension;
    }

    public void setDimension(String dimension) {
        if (dimension != null && !dimension.trim().isEmpty()) {
            try {
                this.dimension = Integer.parseInt(dimension.trim());
            } catch (NumberFormatException ignored) {
                this.dimension = 0;
            }
        }
    }

    public void setMetricType(String metricType) {
        this.metricType = metricType;
    }

    public void setIndexType(String indexType) {
        this.indexType = indexType;
    }

    public void setEnableDynamicField(boolean enableDynamicField) {
        this.enableDynamicField = enableDynamicField;
    }

    public void setVarcharMaxLength(int varcharMaxLength) {
        this.varcharMaxLength = varcharMaxLength;
    }

    public void setVarcharMaxLength(String varcharMaxLength) {
        if (varcharMaxLength != null && !varcharMaxLength.trim().isEmpty()) {
            try {
                this.varcharMaxLength = Integer.parseInt(varcharMaxLength.trim());
            } catch (NumberFormatException ignored) {
                this.varcharMaxLength = 65535;
            }
        }
    }
}