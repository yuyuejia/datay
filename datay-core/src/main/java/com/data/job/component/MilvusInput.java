package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.datasource.DataSourceConnection;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.QueryResult;
import com.data.datasource.provider.milvus.MilvusConnection;
import com.data.job.ComponentField;
import com.data.job.ComponentFieldType;
import com.data.job.ComponentRegister;
import com.data.job.DatasourceInfo;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Milvus 数据输入组件（非 JDBC）。
 *
 * <p>从指定 collection 读取标量数据（可选 filter），按 {@code batchSize} 分批向下游传递。
 * 为规避 Milvus {@code limit + offset <= 16384} 的限制，分页使用主键游标：
 * 每批查询 {@code pk > 上一批最大主键}，并把主键加入 outputFields。
 * 主键默认为 collection 的 primary key，也可以手动指定。
 *
 * <p>本组件只读取已存在的 collection，不负责自动创建集合。
 */
@ComponentRegister(
    value = "MilvusInput",
    name = "Milvus 输入",
    group = "数据输入",
    desc = "从 Milvus collection 分批读取标量数据（主键游标分页），并携带表元数据供下游使用。",
    order = 73
)
public class MilvusInput extends FlowComponent {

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
        placeholder = "选择或输入已存在的 collection"
    )
    private String table;

    @ComponentField(
        label = "过滤条件",
        type = ComponentFieldType.TEXTAREA,
        group = "读取配置",
        order = 10,
        placeholder = "例如 age > 18 and city == \"上海\"",
        help = "Milvus 标量过滤表达式，留空表示读取全部数据"
    )
    private String filter;

    @ComponentField(
        label = "输出字段",
        type = ComponentFieldType.INPUT,
        group = "读取配置",
        order = 20,
        placeholder = "例如 id,title,embedding；留空或 * 表示全部字段",
        help = "Comma separated field names. 主键字段会自动加入"
    )
    private String outputFields;

    @ComponentField(
        label = "主键字段",
        type = ComponentFieldType.INPUT,
        group = "读取配置",
        order = 30,
        placeholder = "留空自动识别 collection 主键",
        help = "主键必须是 Int64 或 VarChar，用于游标分页避免 offset 上限"
    )
    private String primaryKeyField;

    @ComponentField(
        label = "每批读取条数",
        type = ComponentFieldType.NUMBER,
        group = "读取配置",
        order = 40,
        defaultValue = "1000",
        min = 1,
        max = 16384
    )
    private int batchSize = 1000;

    @ComponentField(
        label = "读取总条数上限",
        type = ComponentFieldType.NUMBER,
        group = "读取配置",
        order = 50,
        defaultValue = "0",
        min = 0,
        help = "0 表示不限制，按游标读取全部数据"
    )
    private long limit = 0;

    @ComponentField(
        label = "自动 Load",
        type = ComponentFieldType.SWITCH,
        group = "读取配置",
        order = 60,
        defaultValue = "true",
        help = "查询前若 collection 未加载则自动执行 load"
    )
    private boolean autoLoad = true;

    public MilvusInput() {
        setType(ComponentType.SOURCE);
    }

    @Override
    public void execute(FlowFile flowFile) {
        if (flowFile.getAttribute("_end") != null) {
            return;
        }
        if (sourceId == null) {
            throw new IllegalArgumentException("MilvusInput 未配置数据源");
        }
        if (table == null || table.trim().isEmpty()) {
            throw new IllegalArgumentException("MilvusInput 未配置 Collection");
        }
        String collection = table.trim();
        String database = schema != null && !schema.trim().isEmpty()
            ? schema.trim()
            : sourceId.getDbschema();
        int effectiveBatch = (int) Math.max(1, Math.min(batchSize, 16384));

        try (DataSourceConnection connection = DataSourceProviderFactory.connect(sourceId)) {
            if (!(connection instanceof MilvusConnection milvus)) {
                throw new IllegalStateException(
                    "MilvusInput 需要 Milvus 数据源，实际类型: " + sourceId.getType()
                );
            }
            if (autoLoad) {
                milvus.ensureLoaded(database, collection);
            }

            TableMeta tableMeta = null;
            try {
                tableMeta = milvus.getTableMeta(database, collection);
            } catch (Exception e) {
                logInfo("读取 Milvus collection 元数据失败（忽略）：" + e.getMessage());
            }

            String primaryKey = firstNonBlank(primaryKeyField, tableMeta == null ? null : primaryKeyOf(tableMeta));
            if (primaryKey == null) {
                primaryKey = milvus.getPrimaryKeyField(database, collection);
            }
            if (primaryKey == null) {
                throw new IllegalArgumentException(
                    "无法识别 Milvus collection 主键字段，请手动配置「主键字段」"
                );
            }
            String primaryKeyType = tableMeta == null ? null : columnTypeOf(tableMeta, primaryKey);
            List<String> fields = resolveOutputFields(primaryKey);
            String baseFilter = filter == null || filter.trim().isEmpty() ? null : filter.trim();

            long total = 0;
            int batchCount = 0;
            Object cursor = null;
            boolean orderSupported = true;

            while (limit <= 0 || total < limit) {
                int currentLimit = limit <= 0 ? effectiveBatch : (int) Math.min(effectiveBatch, limit - total);
                if (currentLimit <= 0) {
                    break;
                }
                JSONObject envelope = new JSONObject();
                if (database != null && !database.isBlank()) {
                    envelope.put("database", database);
                }
                envelope.put("collection", collection);
                envelope.put("filter", combineFilter(baseFilter, primaryKey, primaryKeyType, cursor));
                envelope.put("outputFields", fields);
                envelope.put("limit", currentLimit);
                if (orderSupported) {
                    // Milvus 2.6+ 支持 orderByFields；2.4/2.5 不支持时自动回退到普通查询。
                    envelope.put("orderByFields", List.of(primaryKey + ":asc"));
                }

                QueryResult result;
                try {
                    result = milvus.executeQuery(envelope.toJSONString(), null, currentLimit);
                } catch (Exception e) {
                    if (orderSupported) {
                        // 2.4 / 2.5 不支持 orderByFields；无论错误信息如何，先去掉该参数重试一次。
                        orderSupported = false;
                        envelope.remove("orderByFields");
                        logInfo("Milvus 查询携带 orderByFields 失败，回退为主键游标分页：" + e.getMessage());
                        result = milvus.executeQuery(envelope.toJSONString(), null, currentLimit);
                    } else {
                        throw e;
                    }
                }

                List<Map<String, Object>> rows = result.getRows();
                if (rows.isEmpty()) {
                    break;
                }
                sendRecords(rows, collection, tableMeta, flowFile);
                total += rows.size();
                batchCount++;

                Object maxKey = maxPrimaryKey(rows, primaryKey);
                if (maxKey == null || sameValue(maxKey, cursor)) {
                    break;
                }
                cursor = maxKey;
                if (rows.size() < currentLimit) {
                    break;
                }
            }

            if (total == 0) {
                sendRecords(new ArrayList<>(), collection, tableMeta, flowFile);
            }
            logInfo("读取到 " + total + " 条 Milvus 数据，collection: " + collection + "，共发送 " + batchCount + " 批");
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            logError("读取 Milvus 失败，collection：" + collection + "，" + e.getMessage());
            throw new RuntimeException("读取 Milvus 失败", e);
        }
    }

    private List<String> resolveOutputFields(String primaryKey) {
        Set<String> fields = new LinkedHashSet<>();
        if (outputFields != null && !outputFields.trim().isEmpty()) {
            String text = outputFields.trim();
            if (!"*".equals(text)) {
                for (String field : text.split(",")) {
                    if (field != null && !field.trim().isEmpty()) {
                        fields.add(field.trim());
                    }
                }
            }
        }
        if (fields.isEmpty()) {
            fields.add("*");
        }
        if (fields.contains("*")) {
            return List.of("*");
        }
        if (!fields.contains(primaryKey)) {
            fields.add(primaryKey);
        }
        return new ArrayList<>(fields);
    }

    private void sendRecords(
        List<Map<String, Object>> rows,
        String collection,
        TableMeta tableMeta,
        FlowFile sourceFlowFile
    ) {
        JSONArray array = new JSONArray();
        for (Map<String, Object> row : rows) {
            array.add(new JSONObject(row));
        }
        FlowFile out = new FlowFile();
        out.setJsonArray(array);
        out.setAttribute(FlowFile.ATTRIBUTE_TABLE, collection);
        if (tableMeta != null) {
            out.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, tableMeta);
        }
        if (sourceFlowFile != null && !sourceFlowFile.getStatusMap().isEmpty()) {
            out.getStatusMap().putAll(sourceFlowFile.getStatusMap());
        }
        writeRecords(out);
    }

    private static String combineFilter(String baseFilter, String primaryKey, String primaryKeyType, Object cursor) {
        if (cursor == null) {
            return baseFilter == null ? "" : baseFilter;
        }
        String cursorFilter = primaryKey + " > " + filterLiteral(cursor, primaryKeyType);
        return baseFilter == null ? cursorFilter : "(" + baseFilter + ") and " + cursorFilter;
    }

    private static String filterLiteral(Object value, String columnType) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Number) {
            return String.valueOf(value);
        }
        if (isNumericType(columnType) && isNumericText(value)) {
            return String.valueOf(value);
        }
        return "\"" + escapeFilterString(String.valueOf(value)) + "\"";
    }

    private static String escapeFilterString(String value) {
        return value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t");
    }

    private static boolean isNumericType(String columnType) {
        if (columnType == null) {
            return false;
        }
        String upper = columnType.toUpperCase(Locale.ROOT);
        return upper.contains("INT") || "FLOAT".equals(upper) || "DOUBLE".equals(upper) || "DECIMAL".equals(upper);
    }

    private static boolean isNumericText(Object value) {
        try {
            new BigDecimal(String.valueOf(value).trim());
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static Object maxPrimaryKey(List<Map<String, Object>> rows, String primaryKey) {
        Object max = null;
        for (Map<String, Object> row : rows) {
            Object value = row.get(primaryKey);
            if (value == null) {
                continue;
            }
            if (max == null || compareValues(value, max) > 0) {
                max = value;
            }
        }
        return max;
    }

    private static int compareValues(Object left, Object right) {
        if (left instanceof Number || right instanceof Number) {
            try {
                return new BigDecimal(String.valueOf(left)).compareTo(new BigDecimal(String.valueOf(right)));
            } catch (NumberFormatException ignored) {
                // 回退到字符串比较
            }
        }
        return String.valueOf(left).compareTo(String.valueOf(right));
    }

    private static boolean sameValue(Object left, Object right) {
        if (left == null || right == null) {
            return left == right;
        }
        return String.valueOf(left).equals(String.valueOf(right));
    }

    private static String primaryKeyOf(TableMeta tableMeta) {
        for (ColumnMeta column : tableMeta.columns()) {
            if (column.isPrimaryKey()) {
                return column.getName();
            }
        }
        return null;
    }

    private static String columnTypeOf(TableMeta tableMeta, String columnName) {
        for (ColumnMeta column : tableMeta.columns()) {
            if (columnName.equals(column.getName())) {
                return column.getType();
            }
        }
        return null;
    }

    

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return null;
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

    public void setFilter(String filter) {
        this.filter = filter;
    }

    public void setOutputFields(String outputFields) {
        this.outputFields = outputFields;
    }

    public void setPrimaryKeyField(String primaryKeyField) {
        this.primaryKeyField = primaryKeyField;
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
                this.batchSize = 1000;
            }
        }
    }

    public void setLimit(long limit) {
        this.limit = limit;
    }

    public void setLimit(String limit) {
        if (limit != null && !limit.trim().isEmpty()) {
            try {
                this.limit = Long.parseLong(limit.trim());
            } catch (NumberFormatException ignored) {
                this.limit = 0;
            }
        }
    }

    public void setAutoLoad(boolean autoLoad) {
        this.autoLoad = autoLoad;
    }

    public void setAutoLoad(String autoLoad) {
        if (autoLoad != null && !autoLoad.trim().isEmpty()) {
            this.autoLoad = Boolean.parseBoolean(autoLoad.trim());
        }
    }
}