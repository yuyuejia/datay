package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.datasource.provider.JdbcDataSourceProvider;
import com.data.job.ComponentRegister;
import com.data.job.DatasourceInfo;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.IdentifierCaseStrategy;
import com.data.metadata.TableMeta;
import com.data.metadata.TypeConverter;
import com.data.metadata.util.DBUtils;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@ComponentRegister(
    value = "StreamJdbcOutput",
    name = "数据源输出",
    group = "数据输出",
    desc = "将上游数据流按批写入关系型数据库，支持 append/update/replace 写入模式与字段映射。",
    order = 10
)
public class StreamJdbcOutput extends FlowComponent {

    // 对应job.json参数
    private String schema;
    private String table;
    private String model; // 写入模式：append, update, replace
    private Boolean skipIfTableExists; // 当目标表已存在时是否跳过数据导入
    private Boolean dropIfTableExists; // 当目标表已存在时是否先删除
    private Boolean ignoreError = false;

    /**
     * 使用 MERGE 实现 update 的方言：不依赖目标表的物理主键/唯一约束，
     * 仅凭上游主键即可按 {@code ON (t.pk = s.pk)} 匹配已有行。
     */
    private static final Set<String> MERGE_UPSERT_DB_TYPES = Set.of("ORACLE", "SQLSERVER", "DM");

    /** Quack 远端写入按多行 VALUES 合并提交，避免逐行 RPC 开销，同时限制单条 SQL 大小。 */
    private static final int QUACK_WRITE_BATCH_SIZE = 500;

    private static final DateTimeFormatter SQL_DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private List<Map<String, Object>> header_map; // 字段映射配置

    /**
     * 目标表名映射：key 为上游表名（通常是源表名），value 为目标表名。
     * 用于数据同步任务中「目标表重命名」的场景，未命中时沿用上游表名。
     */
    private Map<String, String> tableMapping;

    /**
     * 每张表的字段映射：key 为上游表名（通常是源表名），value 为该表的 header_map。
     * 未配置时回退全局 header_map，再回退按同名字段忽略大小写自动匹配。
     */
    private Map<String, List<Map<String, Object>>> tableHeaderMap;

    /**
     * 自动建表时表名/字段名命名策略：SOURCE/UPPER/LOWER。
     * 为空时保持历史行为（由 Provider 规范化表名，转换器默认大小写规则）。
     */
    private String namingStrategy;

    private DatasourceInfo datasource;

    private final Map<String, TableMeta> tableMetaMap = new ConcurrentHashMap<>();
    private final Map<String, Boolean> tableExistsCache = new ConcurrentHashMap<>(); // 表存在性缓存
    /**
     * 按表粒度的元数据初始化锁：schema.table -> 锁对象。
     * 不同表之间可并行初始化，同一张表仍互斥。锁对象不随 DDL 清理，避免并发等待期间
     * 锁对象被替换导致互斥失效。
     */
    private final ConcurrentHashMap<String, Object> tableLocks = new ConcurrentHashMap<>();

    /**
     * 目标字段 -> 源字段映射缓存：schema.table -> (目标字段实际名 -> 源数据实际 key)。
     * 配置了 header_map 时以配置为准；未配置时按同名忽略大小写自动匹配。
     */
    private final Map<String, Map<String, String>> columnMappingCache = new ConcurrentHashMap<>();

    public StreamJdbcOutput() {
        setType(ComponentType.SINK);  // 设置为Sink类型
    }

    @Override
    public void execute(FlowFile flowFile) {
        try {
            executeInternal(flowFile);
        } catch (RuntimeException e) {
            if (Boolean.TRUE.equals(this.ignoreError)) {
                // ignoreError=true 时，任何操作失败都不应导致任务退出。
                logWarn("组件执行失败，已按 ignoreError=true 忽略: " + e.getMessage());
                return;
            }
            // CDC 合并 FlowFile 默认带 _error_ignore，Sink 默认应让异常暴露出来，
            // 否则写入失败会被 FlowComponent 静默忽略，流任务继续运行并丢失该批次数据。
            flowFile.getAttributeMap().remove(FlowFile.ATTRIBUTE_ERROR_IGNORE);
            throw e;
        }
    }

    private void executeInternal(FlowFile flowFile) {
        // 调试模式：跳过实际写库，仅让数据流经组件以便上游采样
        if (getContext() != null && getContext().isDebugMode()) {
            logInfo("调试模式：跳过写入目标库");
            return;
        }
        if (flowFile.getData() == null) {
            return;
        }

        // 处理query事件类型, 执行DDL语句
        if ("auto".equals(this.model) &&("QUERY".equals(getEventType(flowFile)) || "DDL".equals(getEventType(flowFile)))) {
            try (Connection targetConn = DBUtils.getConnection(this.datasource)) {
                executeDDLSQL(targetConn, flowFile);
            } catch (Exception e) {
                if (!Boolean.TRUE.equals(this.ignoreError)) {
                    throw new RuntimeException("DDL执行失败", e);
                }
                // ignoreError=true 时忽略任何操作失败，包括 DDL。
                Object failedSql = flowFile.getAttribute(FlowFile.ATTRIBUTE_QUERY);
                logWarn("DDL执行失败，已忽略并继续运行，SQL: " + failedSql + "，原因: " + e.getMessage());
            }
            return;
        }

        // 获取目标表名和schema（优先使用配置的table，未配置时从flowfile属性获取）
        String targetTableName = getTargetTableName(flowFile);
        String targetSchema = getTargetSchema(flowFile);

        // 检查是否需要跳过数据导入
        if (Boolean.TRUE.equals(this.skipIfTableExists)) {
            String tableKey = targetSchema + "." + targetTableName;
            
            // 先从缓存中获取表存在性
            Boolean tableExists = tableExistsCache.get(tableKey);
            
            // 如果缓存中没有，再从数据库中查询
            if (tableExists == null) {
                try (Connection targetConn = DBUtils.getConnection(this.datasource)) {
                    tableExists = DBUtils.tableExists(targetConn, targetSchema, targetTableName);
                    // 将结果放入缓存
                    tableExistsCache.put(tableKey, tableExists);
                } catch (SQLException e) {
                    logError("检查表是否存在失败，" + e.getMessage());
                    if (Boolean.FALSE.equals(this.ignoreError)) {
                        throw new RuntimeException("数据迁移失败", e);
                    }
                    return;
                }
            }
            
            if (tableExists) {
                logInfo("表 " + tableKey + " 已存在，跳过数据导入");
                return;
            }
        }

        // 获取源表元数据
        TableMeta targetTable = getTableMeta(targetTableName, targetSchema, flowFile);
        if (flowFile.getJsonArray().isEmpty()) {
            handleEmptyOverwrite(targetTable, flowFile);
            return;
        }
        try (Connection targetConn = DBUtils.getConnection(this.datasource)) {
            // 流式数据迁移
            migrateData(targetConn, targetTable, flowFile);
        } catch (SQLException e) {
            logError("数据迁移失败，表名：" + targetTable.getTable() + "，" + e.getMessage());
            if (Boolean.FALSE.equals(this.ignoreError)) {
                throw new RuntimeException("数据迁移失败", e);
            }
        }
    }

    /**
     * 空批次 overwrite 的收尾处理。
     *
     * <p>多数数据源在准备目标表时已按 overwrite 模式清表，空批次直接返回即可。
     * Hive 等不使用通用清表的数据源由专用写入器完成覆盖语义（例如 Hive 使用
     * {@code TRUNCATE TABLE} 兜底）。</p>
     */
    private void handleEmptyOverwrite(TableMeta targetTable, FlowFile flowFile) {
        JdbcDataSourceProvider provider = jdbcProvider();
        if (!"overwrite".equals(this.model) || provider == null || !provider.handlesEmptyOverwrite()) {
            return;
        }
        try (Connection targetConn = DBUtils.getConnection(this.datasource)) {
            String writeMode = provider.writeTable(
                this.datasource,
                targetConn,
                targetTable,
                flowFile.getJsonArray(),
                "OVERWRITE",
                null
            );
            if (writeMode != null) {
                this.logInfo("空批次覆盖表 " + targetTable.getTable() + "：" + writeMode);
            }
        } catch (SQLException e) {
            logError("空批次覆盖目标表失败，表名：" + targetTable.getTable() + "，" + e.getMessage());
            if (Boolean.FALSE.equals(this.ignoreError)) {
                throw new RuntimeException("数据迁移失败", e);
            }
        }
    }

    /**
     * 获取目标表名
     * 优先使用配置的table参数，未配置时从flowfile属性获取；
     * 之后按 tableMapping 做表名重命名（源表名 -> 目标表名）。
     */
    private String getTargetTableName(FlowFile flowFile) {
        String sourceTableName = null;
        if (this.table != null && !this.table.trim().isEmpty()) {
            sourceTableName = this.table;
        } else {
            // 从flowfile属性获取表名
            Object tableAttr = flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE);
            if (tableAttr != null) {
                sourceTableName = tableAttr.toString();
            } else {
                // 从表元数据获取表名
                TableMeta tableMeta = (TableMeta) flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
                if (tableMeta != null && tableMeta.getTable() != null) {
                    sourceTableName = tableMeta.getTable();
                }
            }
        }

        if (sourceTableName == null || sourceTableName.trim().isEmpty()) {
            throw new IllegalArgumentException("未配置目标表名，且无法从flowfile属性中获取表名");
        }

        String targetTableName = resolveMappedTableName(sourceTableName);
        if (hasNamingStrategy()) {
            // 配置命名策略时保留策略结果，跳过 Provider 的强制小写规范化
            targetTableName = IdentifierCaseStrategy.from(this.namingStrategy).apply(targetTableName);
        } else {
            JdbcDataSourceProvider provider = jdbcProvider();
            if (provider != null) {
                targetTableName = provider.normalizeTargetTableName(datasource, targetTableName);
            }
        }
        return targetTableName;
    }

    /**
     * 按 tableMapping 解析目标表名。
     * 未配置映射或未命中时返回原表名；同时兼容大小写不一致的表名（如 Oracle 大写、MySQL 小写）。
     */
    private String resolveMappedTableName(String tableName) {
        if (this.tableMapping == null || this.tableMapping.isEmpty()) {
            return tableName;
        }

        String mapped = this.tableMapping.get(tableName);
        if (mapped != null && !mapped.trim().isEmpty()) {
            return mapped;
        }

        for (Map.Entry<String, String> entry : this.tableMapping.entrySet()) {
            if (
                entry.getKey() != null &&
                entry.getKey().equalsIgnoreCase(tableName) &&
                entry.getValue() != null &&
                !entry.getValue().trim().isEmpty()
            ) {
                return entry.getValue();
            }
        }

        return tableName;
    }

    /**
     * 获取目标schema
     * 优先使用数据源的schema，未配置时从flowfile属性获取
     */
    private String getTargetSchema(FlowFile flowFile) {
        if (this.schema != null && !this.schema.trim().isEmpty()) {
            return this.schema;
        }

        if (
            this.datasource != null &&
            this.datasource.getDbschema() != null &&
            !this.datasource.getDbschema().trim().isEmpty()
        ) {
            return this.datasource.getDbschema();
        }

        // 从flowfile属性获取数据库名作为schema
        Object databaseAttr = flowFile.getAttribute(FlowFile.ATTRIBUTE_DATABASE);
        if (databaseAttr != null) {
            return databaseAttr.toString();
        }

        if (this.datasource != null && this.datasource.getDbschema() != null) {
            return this.datasource.getDbschema();
        }

        // 从表元数据获取schema
        TableMeta tableMeta = (TableMeta) flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        if (tableMeta != null && tableMeta.getSchema() != null) {
            return tableMeta.getSchema();
        }

        // 如果都没有设置，使用默认schema
        return this.datasource.getDbschema();
    }

    private TableMeta getTableMeta(String table, String schema, FlowFile flowFile) {
        String tableKey = schema + "." + table;
        TableMeta targetTable = this.tableMetaMap.get(tableKey);
        if (targetTable != null) {
            return targetTable;
        }
        Object lock = this.tableLocks.computeIfAbsent(tableKey, key -> new Object());
        synchronized (lock) {
            // 双重检查：同表并发进入时，先拿到锁的线程已完成初始化后直接复用
            targetTable = this.tableMetaMap.get(tableKey);
            if (targetTable != null) {
                return targetTable;
            }
            try (Connection targetConn = DBUtils.getConnection(datasource)) {
                // 先从缓存中获取表存在性
                Boolean tableExists = tableExistsCache.get(tableKey);
                
                // 如果缓存中没有，再从数据库中查询
                if (tableExists == null) {
                    tableExists = DBUtils.tableExists(targetConn, schema, table);
                    // 将结果放入缓存
                    tableExistsCache.put(tableKey, tableExists);
                }
                
                // 处理overwrite模式且dropIfTableExists为true的情况
                if ("overwrite".equals(this.model) && Boolean.TRUE.equals(this.dropIfTableExists) && tableExists) {
                    logInfo("模式为overwrite且dropIfTableExists为true，删除表 " + schema + "." + table);
                    DBUtils.execute(targetConn, String.format("DROP TABLE %s", qualifiedTableName(schema, table)));
                    tableExists = false; // 表已被删除
                    tableExistsCache.put(tableKey, false); // 更新缓存
                }
                
                String catalog = targetCatalog();
                if (!tableExists) {
                    String targetDbType = DBUtils.getDBType(this.datasource.getType(), this.datasource.getUrl());
                    if (flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA) != null) {
                        logInfo("表 " + schema + "." + table + " 不存在，从flowfile属性获取表元数据");
                        TableMeta sourceTable = (TableMeta) flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
                        targetTable = DatabaseConverter.convert(sourceTable.getDbType(), targetDbType, sourceTable);
                        targetTable.setDbType(targetDbType);
                        targetTable.setTable(table);
                        targetTable.setSchema(schema);
                        targetTable.setCatalog(catalog);
                        if (hasNamingStrategy()) {
                            IdentifierCaseStrategy.from(this.namingStrategy).apply(targetTable);
                            targetTable.setQuoteIdentifiers(true);
                        }
                    }
                    // 目标命名空间准备（如 Iceberg namespace 不存在时自动创建）
                    JdbcDataSourceProvider targetProvider = jdbcProvider();
                    if (targetProvider != null) {
                        targetProvider.prepareTableCreate(datasource, targetConn, catalog, schema);
                    }
                    logInfo("表 " + schema + "." + table + " 不存在，创建表");
                    String ddl = DatabaseConverter.generateTableDDL(targetDbType, targetTable);
                    DBUtils.execute(targetConn, ddl);
                    // 建表后回读实际元数据：部分数据库会规范化标识符大小写（如 PostgreSQL 统一小写），
                    // 后续 DML 必须按真实字段名生成，不能继续使用源表转换结果。
                    targetTable = refreshCreatedTableMeta(targetConn, schema, table, targetTable, catalog);
                } else {
                    logInfo("表 " + schema + "." + table + " 已存在");
                    targetTable = DBUtils.getTableMetaData(this.datasource, targetConn, schema, table);
                    // 目标表可能是历史任务或手工创建的，未声明主键；此时 update 模式会退化成普通 INSERT，
                    // 已有数据无法被更新。上游元数据若携带主键，则回填到目标表，保证 UPSERT / DELETE
                    // 能按主键定位到已有行。
                    applyUpstreamPrimaryKeys(targetTable, flowFile);
                }
                if (targetTable != null && catalog != null) {
                    // 需要显式 catalog 的数据源（由 Provider 决定）在建表后补上 catalog 限定
                    targetTable.setCatalog(catalog);
                }
                if (targetTable != null && hasNamingStrategy()) {
                    // DML 必须按目标表实际元数据引用标识符，保持与建表时的大小写/引号一致
                    targetTable.setQuoteIdentifiers(true);
                }

                // 处理overwrite模式（非dropIfTableExists为true的情况）
                // 本次新建（含 drop 后重建）的表本身为空，无需再执行清空操作。
                if (tableExists && "overwrite".equals(this.model) && !Boolean.TRUE.equals(this.dropIfTableExists)) {
                    String qualified = qualifiedTableName(schema, table);
                    JdbcDataSourceProvider provider = jdbcProvider();
                    // 清表语句由数据源 Provider 决定：默认 TRUNCATE，不支持的数据源回退 DELETE。
                    // Hive 返回空字符串表示由专用写入器执行 INSERT OVERWRITE，这里跳过通用清表。
                    String clearSql = provider != null ? provider.clearTableSql(qualified) : "DELETE FROM " + qualified;
                    if (clearSql != null && !clearSql.isBlank()) {
                        // 目标表原本已存在，清理属于破坏性操作。先完成字段映射、写入目标校验和
                        // 写入 SQL 生成（例如 IoTDB 树模型要求时间列），避免错误配置清空原数据后
                        // 才在写入阶段失败。
                        validateOverwriteBeforeClear(
                            targetConn,
                            targetTable,
                            flowFile,
                            DBUtils.getDBType(this.datasource.getType(), this.datasource.getUrl())
                        );
                        logInfo("清空表 " + schema + "." + table + "：" + clearSql);
                        DBUtils.execute(targetConn, clearSql);
                    }
                }
            } catch (SQLException e) {
                logError("获取表元数据失败，" + e.getMessage());
                throw new RuntimeException(e);
            }

            this.tableMetaMap.put(tableKey, targetTable);
            return targetTable;
        }
    }

    /**
     * 自动建表后回读目标表实际元数据，确保字段名大小写与数据库一致。
     * <p>读取失败时沿用建表前按源表转换出的元数据。</p>
     */
    private TableMeta refreshCreatedTableMeta(Connection targetConn, String schema, String table, TableMeta fallback,
                                              String catalog) {
        try {
            TableMeta actual = DBUtils.getTableMetaData(this.datasource, targetConn, schema, table);
            if (actual != null && actual.columns() != null && !actual.columns().isEmpty()) {
                if (catalog != null) {
                    actual.setCatalog(catalog);
                }
                // 目标库可能不返回主键元数据（如 Doris 的 UNIQUE KEY 表走 MySQL 协议时），
                // 但目标表是按上游元数据创建的，主键信息必须沿用上游，否则 DELETE / 主键变更
                // 会退化为按全部字段匹配，导致删除不到数据或误删。
                if (!hasPrimaryKey(actual) && fallback != null) {
                    DBUtils.applyPrimaryKeys(actual, fallback);
                }
                return actual;
            }
        } catch (SQLException e) {
            logDebug("读取新建表元数据失败，沿用源表转换结果：" + e.getMessage());
        }
        return fallback;
    }

    private boolean hasPrimaryKey(TableMeta table) {
        if (table == null || table.columns() == null) {
            return false;
        }
        for (ColumnMeta column : table.columns()) {
            if (column.isPrimaryKey()) {
                return true;
            }
        }
        return false;
    }

    /**
     * overwrite 清表前的写入配置预检。
     *
     * <p>覆盖写入会先清空目标表；这里提前解析字段映射、执行数据源写入前校验并生成写入 SQL，
     * 让缺少时间列等配置错误在清理前暴露，避免原有数据被误清空。</p>
     */
    private void validateOverwriteBeforeClear(
        Connection targetConn,
        TableMeta targetTable,
        FlowFile flowFile,
        String targetDbType
    ) throws SQLException {
        String eventType = resolveWriteEventType(flowFile);
        JdbcDataSourceProvider provider = jdbcProvider();
        if (provider != null) {
            provider.validateWriteTarget(datasource, targetConn, targetTable, eventType);
        }
        Map<String, String> columnMapping = resolveColumnMapping(targetTable, flowFile);
        TableMeta writeTable = resolveWriteTable(targetTable, columnMapping, eventType);
        DatabaseConverter.generateWriteSQL(targetDbType, writeTable, eventType);
    }

    /**
     * 解析本次写入使用的事件类型。
     */
    private String resolveWriteEventType(FlowFile flowFile) {
        if ("auto".equals(this.model)) {
            String eventType = getEventType(flowFile);
            if (eventType == null) {
                throw new IllegalArgumentException("无法从flowfile属性中获取事件类型");
            }
            return eventType;
        }
        return this.model.toUpperCase(Locale.ROOT);
    }

    /**
     * 目标表没有主键元数据时，用上游表元数据回填主键。
     *
     * <p>目标表可能是历史任务或手工创建的，没有声明主键；若继续沿用，Oracle/达梦/SQL Server
     * 的 MERGE 无法生成，update 模式会退化为普通 INSERT，已有数据不会被更新。上游表元数据
     * 携带主键时，按字段名（忽略大小写）回填后即可生成 MERGE 语句。</p>
     *
     * <p>DuckLake 没有物理主键约束，但上游主键可用于 UPDATE / DELETE 定位旧行，
     * 避免退化为全列匹配。</p>
     *
     * <p>MySQL/PostgreSQL 等方言的 UPSERT 依赖目标表真实的唯一约束（REPLACE / ON CONFLICT），
     * 不能仅凭上游主键推断，否则可能生成无法执行的 SQL，因此不做回填。</p>
     */
    private void applyUpstreamPrimaryKeys(TableMeta targetTable, FlowFile flowFile) {
        if (targetTable == null || hasPrimaryKey(targetTable) || flowFile == null) {
            return;
        }
        String targetDbType = DBUtils.getDBType(this.datasource.getType(), this.datasource.getUrl());
        if (!MERGE_UPSERT_DB_TYPES.contains(targetDbType) && !"DUCKLAKE".equals(targetDbType)) {
            return;
        }
        Object sourceMeta = flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        if (sourceMeta instanceof TableMeta sourceTable) {
            DBUtils.applyPrimaryKeys(targetTable, sourceTable);
            List<String> primaryKeys = new ArrayList<>();
            for (ColumnMeta column : targetTable.columns()) {
                if (column.isPrimaryKey()) {
                    primaryKeys.add(column.getName());
                }
            }
            if (!primaryKeys.isEmpty()) {
                logInfo("目标表 " + targetTable.getTable() + " 未声明主键，使用上游主键生成 UPSERT：" + primaryKeys);
            }
        }
    }

    private void migrateData(Connection targetConn, TableMeta targetTable, FlowFile flowFile) throws SQLException {
        String targetDbType = DBUtils.getDBType(this.datasource.getType(), this.datasource.getUrl());
        String eventType = resolveWriteEventType(flowFile);

        JdbcDataSourceProvider provider = jdbcProvider();
        if (provider != null) {
            // 写入前校验（如 TDengine 超级表不能直接普通写入）
            provider.validateWriteTarget(datasource, targetConn, targetTable, eventType);
        }
        Map<String, String> columnMapping = resolveColumnMapping(targetTable, flowFile);
        if (provider != null && provider.supportsTableWrite(datasource, targetTable, eventType)) {
            String writeMode = provider.writeTable(
                datasource,
                targetConn,
                targetTable,
                flowFile.getJsonArray(),
                eventType,
                columnMapping
            );
            if (writeMode != null) {
                this.logInfo(
                    "已成功通过 " + writeMode + " 写入 " + flowFile.getJsonArray().size() + " 条记录到表 " +
                    targetTable.getTable() + "，写入模式：" + eventType
                );
                return;
            }
            // 专用写入方式本次不可用（如 Appender 创建失败且尚未写入任何行），回退通用 JDBC 写入
            this.logDebug("专用写入方式不可用，回退通用 JDBC 写入，表：" + targetTable.getTable());
        }
        migrateDataWithJDBC(targetConn, targetTable, flowFile, targetDbType, eventType, columnMapping);
    }

    private JdbcDataSourceProvider jdbcProvider() {
        return DBUtils.resolveJdbcProvider(datasource);
    }

    private String targetCatalog() {
        JdbcDataSourceProvider provider = jdbcProvider();
        return provider == null ? null : provider.targetCatalog(datasource);
    }

    private String qualifiedTableName(String schema, String table) {
        JdbcDataSourceProvider provider = jdbcProvider();
        String qualified;
        if (provider == null) {
            qualified = schema == null || schema.isBlank() ? table : schema + "." + table;
        } else {
            qualified = provider.qualifiedTableName(datasource, schema, table);
        }
        if (hasNamingStrategy()) {
            // 命名策略保留了大小写，清表/删表也必须引用表名，避免被数据库折叠成不同名称
            String dbType = DBUtils.getDBType(this.datasource.getType(), this.datasource.getUrl());
            TypeConverter converter = DatabaseConverter.getConverter(dbType);
            if (converter != null) {
                String quotedTable = converter.quoteIdentifier(table);
                String quotedSchema = provider == null ? schema : provider.quoteSourceSchemaName(schema);
                String catalog = targetCatalog();
                if (catalog != null && !catalog.isBlank()) {
                    // DuckLake / Polaris 等必须保留 catalog，否则会误操作本地 scratch 库
                    qualified = schema == null || schema.isBlank()
                        ? catalog + "." + quotedTable
                        : catalog + "." + quotedSchema + "." + quotedTable;
                } else {
                    qualified = schema == null || schema.isBlank() ? quotedTable : quotedSchema + "." + quotedTable;
                }
            }
        }
        return qualified;
    }

    private void migrateDataWithJDBC(Connection targetConn, TableMeta targetTable, FlowFile flowFile,
                                      String targetDbType, String eventType, Map<String, String> columnMapping)
        throws SQLException {
        // 只写入源端确实提供的字段：目标表独有的字段不参与 DML，
        // 由数据库应用字段默认值，避免被显式写成 NULL。
        TableMeta writeTable = resolveWriteTable(targetTable, columnMapping, eventType);
        if (DBUtils.isQuackConnection(targetConn)) {
            migrateDataWithQuack(targetConn, targetTable, writeTable, flowFile, targetDbType, eventType, columnMapping);
            return;
        }
        // GBase 8s 的 MERGE 不支持 TEXT/BYTE/BLOB 参数：有 LOB 列时退化为逐行 UPDATE + INSERT
        if (
            "UPDATE".equals(eventType) &&
            !DatabaseConverter.supportsUpsertWithLobColumns(targetDbType, writeTable) &&
            !getPrimaryKeyColumns(writeTable).isEmpty() &&
            writeTable.columns().stream().anyMatch(column -> !column.isPrimaryKey())
        ) {
            migrateUpdateWithLobFallback(targetConn, targetTable, writeTable, flowFile, targetDbType, columnMapping);
            return;
        }
        String writeSQL = DatabaseConverter.generateWriteSQL(targetDbType, writeTable, eventType);
        if ("UPDATE".equals(eventType) && getPrimaryKeyColumns(targetTable).isEmpty()) {
            logWarn(
                "目标表 " + targetTable.getTable() +
                " 未找到主键，update 模式将退化为普通 INSERT，可能产生重复数据；" +
                "请为上游表或目标表设置主键"
            );
        }
        PreparedStatement deleteStmt = null;
        try {
            // 只有 UPDATE 才需要处理「主键变更」，避免 INSERT/DELETE 额外 prepared statement 开销
            if ("UPDATE".equals(eventType)) {
                deleteStmt = targetConn.prepareStatement(DatabaseConverter.generateWriteSQL(targetDbType, targetTable, "delete"));
            }
            try (PreparedStatement targetStmt = targetConn.prepareStatement(writeSQL)) {
                JSONArray records = flowFile.getJsonArray();
                boolean hasPendingBatch = false;

                for (Object o : records) {
                    JSONObject record = (JSONObject) o;
                    // UPDATE 修改主键时，after 镜像会落到新主键上；先按 before 镜像删除旧主键，
                    // 否则目标端会残留一条旧记录，导致结果集与源库不一致。
                    if (deleteStmt != null && primaryKeyChanged(targetTable, record, columnMapping)) {
                        if (hasPendingBatch) {
                            targetStmt.executeBatch();
                            hasPendingBatch = false;
                        }
                        setDeleteParameters(deleteStmt, targetTable, record.getJSONObject("__before"), targetDbType, columnMapping);
                        deleteStmt.executeUpdate();
                    }
                    setStatementParameters(targetStmt, writeTable, record, eventType, targetDbType, columnMapping);
                    targetStmt.addBatch();
                    hasPendingBatch = true;
                }

                targetStmt.executeBatch();
                this.logInfo("已成功写入 " + records.size() + " 条记录到表 " + targetTable.getTable() + "，写入模式：" + eventType);
            }
        } finally {
            if (deleteStmt != null) {
                deleteStmt.close();
            }
        }
    }

    /**
     * Quack 远程 catalog 写入。
     *
     * <p>Quack 本地挂载的 catalog 只支持读查询，直接通过 JDBC 执行
     * {@code UPDATE} / {@code DELETE} / {@code INSERT OR REPLACE} 会分别报
     * “Can only delete from base table”、“Can only update base table”或
     * “GetStorageInfo not implemented yet”。因此这里按目标表方言生成参数化 DML，
     * 绑定值后渲染为字面量 SQL，再通过 {@code quack.query()} 交给远端服务执行。</p>
     *
     * <p>与普通 JDBC 写入保持相同的语义：多个连续 INSERT / UPDATE 合并为多行
     * {@code VALUES} 提交；UPDATE 修改主键时先按 {@code __before} 删除旧主键，再写入新行。</p>
     */
    private void migrateDataWithQuack(Connection targetConn, TableMeta targetTable, TableMeta writeTable,
                                      FlowFile flowFile, String targetDbType, String eventType,
                                      Map<String, String> columnMapping) throws SQLException {
        JSONArray records = flowFile.getJsonArray();
        if ("DELETE".equals(eventType)) {
            String deleteSQL = DatabaseConverter.generateWriteSQL(targetDbType, targetTable, "delete");
            for (Object item : records) {
                JSONObject record = (JSONObject) item;
                List<Object> values = collectDeleteParameters(targetTable, record, columnMapping);
                DBUtils.executeQuack(targetConn, renderSqlWithParameters(deleteSQL, values));
            }
            logInfo("已成功写入 " + records.size() + " 条记录到表 " + targetTable.getTable() + "，写入模式：" + eventType);
            return;
        }

        String writeSQL = DatabaseConverter.generateWriteSQL(targetDbType, writeTable, eventType);
        int valuesStart = findInsertValuesStart(writeSQL);
        if (valuesStart < 0) {
            throw new SQLException("无法解析 Quack 写入 SQL 的 VALUES 子句: " + writeSQL);
        }
        boolean updateEvent = "UPDATE".equals(eventType);
        String deleteSQL = updateEvent
            ? DatabaseConverter.generateWriteSQL(targetDbType, targetTable, "delete")
            : null;
        StringBuilder batch = new StringBuilder();
        int batchRows = 0;
        try {
            for (Object item : records) {
                JSONObject record = (JSONObject) item;
                if (updateEvent && primaryKeyChanged(targetTable, record, columnMapping)) {
                    flushQuackBatch(targetConn, batch, batchRows);
                    batchRows = 0;
                    List<Object> beforeValues = collectDeleteParameters(
                        targetTable,
                        record.getJSONObject("__before"),
                        columnMapping
                    );
                    DBUtils.executeQuack(targetConn, renderSqlWithParameters(deleteSQL, beforeValues));
                }

                List<Object> values = collectInsertUpdateParameters(writeTable, record, columnMapping);
                if (batchRows == 0) {
                    batch.append(writeSQL, 0, valuesStart);
                } else {
                    batch.append(", ");
                }
                appendSqlValueTuple(batch, values);
                batchRows++;
                if (batchRows >= QUACK_WRITE_BATCH_SIZE) {
                    flushQuackBatch(targetConn, batch, batchRows);
                    batchRows = 0;
                }
            }
            flushQuackBatch(targetConn, batch, batchRows);
        } finally {
            batch.setLength(0);
        }
        logInfo("已成功写入 " + records.size() + " 条记录到表 " + targetTable.getTable() + "，写入模式：" + eventType);
    }

    private void flushQuackBatch(Connection targetConn, StringBuilder batch, int batchRows) throws SQLException {
        if (batchRows <= 0) {
            return;
        }
        try {
            DBUtils.executeQuack(targetConn, batch.toString());
        } finally {
            batch.setLength(0);
        }
    }

    /**
     * 定位 {@code INSERT ... VALUES (} 中 VALUES 后第一个左括号，供多行 VALUES 拼接复用前缀。
     */
    private static int findInsertValuesStart(String sql) {
        int valuesIndex = sql.toUpperCase(Locale.ROOT).indexOf(" VALUES ");
        if (valuesIndex < 0) {
            return -1;
        }
        return sql.indexOf('(', valuesIndex + " VALUES ".length());
    }

    private void appendSqlValueTuple(StringBuilder sql, List<Object> values) throws SQLException {
        sql.append('(');
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(formatSqlLiteral(values.get(i)));
        }
        sql.append(')');
    }

    private List<Object> collectDeleteParameters(TableMeta tableMeta, JSONObject record,
                                                 Map<String, String> columnMapping) {
        List<ColumnMeta> keys = getPrimaryKeyColumns(tableMeta);
        if (keys.isEmpty()) {
            keys = tableMeta.columns();
        }
        List<Object> values = new ArrayList<>(keys.size());
        DBUtils.RecordLookup lookup = DBUtils.recordLookup(record);
        for (ColumnMeta column : keys) {
            Object value = getMappedValue(lookup, column, columnMapping);
            values.add(normalizeQuackParameter(column, value));
        }
        return values;
    }

    private List<Object> collectInsertUpdateParameters(TableMeta tableMeta, JSONObject record,
                                                       Map<String, String> columnMapping) {
        List<Object> values = new ArrayList<>(tableMeta.columns().size());
        DBUtils.RecordLookup lookup = DBUtils.recordLookup(record);
        for (ColumnMeta column : tableMeta.columns()) {
            Object value = getMappedValue(lookup, column, columnMapping);
            values.add(normalizeQuackParameter(column, value));
        }
        return values;
    }

    /**
     * 与 DuckDB 默认参数绑定保持一致：先处理可空 ENUM 空串，再按目标列类型归一化参数值。
     */
    private Object normalizeQuackParameter(ColumnMeta column, Object value) {
        Object normalized = normalizeParameterValue(column, value);
        return column == null ? normalized : DBUtils.normalizeParameter(column.getType(), normalized);
    }

    /**
     * 将参数化 SQL 渲染为可直接交给 quack.query() 的字面量 SQL。
     * 只替换字符串和引用标识符之外的 {@code ?}，并对字符串中的单引号做标准 SQL 转义。
     */
    static String renderSqlWithParameters(String sql, List<Object> values) throws SQLException {
        StringBuilder rendered = new StringBuilder(sql.length() + 64);
        int parameterIndex = 0;
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (inSingleQuote) {
                rendered.append(ch);
                if (ch == '\'') {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                        rendered.append(sql.charAt(++i));
                    } else {
                        inSingleQuote = false;
                    }
                }
                continue;
            }
            if (inDoubleQuote) {
                rendered.append(ch);
                if (ch == '"') {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == '"') {
                        rendered.append(sql.charAt(++i));
                    } else {
                        inDoubleQuote = false;
                    }
                }
                continue;
            }
            if (ch == '\'') {
                inSingleQuote = true;
                rendered.append(ch);
            } else if (ch == '"') {
                inDoubleQuote = true;
                rendered.append(ch);
            } else if (ch == '?') {
                if (parameterIndex >= values.size()) {
                    throw new SQLException("SQL 占位符数量多于参数数量");
                }
                rendered.append(formatSqlLiteral(values.get(parameterIndex++)));
            } else {
                rendered.append(ch);
            }
        }
        if (parameterIndex != values.size()) {
            throw new SQLException(
                "SQL 占位符数量与参数数量不一致: 占位符=" + parameterIndex + ", 参数=" + values.size()
            );
        }
        return rendered.toString();
    }

    /**
     * 将 JDBC 参数值渲染为 DuckDB/Quack 支持的 SQL 字面量。
     */
    static String formatSqlLiteral(Object value) throws SQLException {
        if (value == null) {
            return "NULL";
        }
        if (value instanceof String || value instanceof Character || value instanceof CharSequence) {
            return "'" + value.toString().replace("'", "''") + "'";
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? "TRUE" : "FALSE";
        }
        if (value instanceof BigDecimal) {
            return ((BigDecimal) value).toPlainString();
        }
        if (value instanceof BigInteger) {
            return value.toString();
        }
        if (value instanceof Number) {
            if (value instanceof Double || value instanceof Float) {
                double number = ((Number) value).doubleValue();
                if (Double.isNaN(number)) {
                    return "CAST('NaN' AS DOUBLE)";
                }
                if (Double.isInfinite(number)) {
                    return number > 0 ? "CAST('Infinity' AS DOUBLE)" : "CAST('-Infinity' AS DOUBLE)";
                }
            }
            return value.toString();
        }
        if (value instanceof byte[]) {
            byte[] bytes = (byte[]) value;
            char[] hexChars = "0123456789ABCDEF".toCharArray();
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                int unsigned = b & 0xFF;
                hex.append(hexChars[unsigned >>> 4]).append(hexChars[unsigned & 0x0F]);
            }
            return "from_hex('" + hex + "')";
        }
        if (value instanceof LocalDateTime) {
            return "TIMESTAMP '" + formatLocalDateTime((LocalDateTime) value) + "'";
        }
        if (value instanceof java.sql.Timestamp) {
            return "TIMESTAMP '" + formatLocalDateTime(((java.sql.Timestamp) value).toLocalDateTime()) + "'";
        }
        if (value instanceof OffsetDateTime) {
            OffsetDateTime offsetDateTime = (OffsetDateTime) value;
            return "TIMESTAMPTZ '" + formatLocalDateTime(offsetDateTime.toLocalDateTime()) +
                offsetDateTime.getOffset().getId() + "'";
        }
        if (value instanceof ZonedDateTime) {
            ZonedDateTime zonedDateTime = (ZonedDateTime) value;
            return "TIMESTAMPTZ '" + formatLocalDateTime(zonedDateTime.toLocalDateTime()) +
                zonedDateTime.getOffset().getId() + "'";
        }
        if (value instanceof LocalDate) {
            return "DATE '" + value + "'";
        }
        if (value instanceof java.sql.Date) {
            return "DATE '" + ((java.sql.Date) value).toLocalDate() + "'";
        }
        if (value instanceof LocalTime) {
            return "TIME '" + formatLocalTime((LocalTime) value) + "'";
        }
        if (value instanceof java.sql.Time) {
            return "TIME '" + formatLocalTime(((java.sql.Time) value).toLocalTime()) + "'";
        }
        if (value instanceof java.util.Date) {
            LocalDateTime dateTime = new java.sql.Timestamp(((java.util.Date) value).getTime()).toLocalDateTime();
            return "TIMESTAMP '" + formatLocalDateTime(dateTime) + "'";
        }
        if (value instanceof java.sql.Blob) {
            java.sql.Blob blob = (java.sql.Blob) value;
            return formatSqlLiteral(blob.getBytes(1, (int) blob.length()));
        }
        // 兜底按字符串处理，避免自定义类型直接 toString 后拼出非法 SQL
        return "'" + value.toString().replace("'", "''") + "'";
    }

    private static String formatLocalDateTime(LocalDateTime value) {
        StringBuilder text = new StringBuilder(value.format(SQL_DATE_TIME_FORMATTER));
        appendFraction(text, value.getNano());
        return text.toString();
    }

    private static String formatLocalTime(LocalTime value) {
        StringBuilder text = new StringBuilder(value.format(DateTimeFormatter.ofPattern("HH:mm:ss")));
        appendFraction(text, value.getNano());
        return text.toString();
    }

    private static void appendFraction(StringBuilder text, int nano) {
        if (nano == 0) {
            return;
        }
        char[] digits = String.format(Locale.ROOT, "%09d", nano).toCharArray();
        int end = digits.length;
        while (end > 0 && digits[end - 1] == '0') {
            end--;
        }
        text.append('.');
        for (int i = 0; i < end; i++) {
            text.append(digits[i]);
        }
    }

    /**
     * 不支持 LOB UPSERT 的方言（目前为 GBase 8s）使用逐行 UPDATE，未命中时回退 INSERT。
     */
    private void migrateUpdateWithLobFallback(Connection targetConn, TableMeta targetTable, TableMeta writeTable,
                                               FlowFile flowFile, String targetDbType,
                                               Map<String, String> columnMapping) throws SQLException {
        String updateSQL = DatabaseConverter.generateUpdateSQL(targetDbType, writeTable);
        String insertSQL = DatabaseConverter.generateInsertSQL(writeTable);
        PreparedStatement deleteStmt = targetConn.prepareStatement(
            DatabaseConverter.generateWriteSQL(targetDbType, targetTable, "delete")
        );
        try (
            PreparedStatement updateStmt = targetConn.prepareStatement(updateSQL);
            PreparedStatement insertStmt = targetConn.prepareStatement(insertSQL)
        ) {
            JSONArray records = flowFile.getJsonArray();
            for (Object o : records) {
                JSONObject record = (JSONObject) o;
                if (primaryKeyChanged(targetTable, record, columnMapping)) {
                    setDeleteParameters(
                        deleteStmt,
                        targetTable,
                        record.getJSONObject("__before"),
                        targetDbType,
                        columnMapping
                    );
                    deleteStmt.executeUpdate();
                }
                setUpdateParameters(updateStmt, writeTable, record, targetDbType, columnMapping);
                if (updateStmt.executeUpdate() == 0) {
                    setInsertUpdateParameters(insertStmt, writeTable, record, targetDbType, columnMapping);
                    insertStmt.executeUpdate();
                }
            }
            this.logInfo(
                "已成功写入 " + records.size() + " 条记录到表 " + targetTable.getTable() + "，写入模式：UPDATE（逐行 UPDATE + INSERT）"
            );
        } finally {
            deleteStmt.close();
        }
    }

    /**
     * 设置 UPDATE 参数：先绑定非主键 SET 列，再绑定主键 WHERE 列。
     */
    private void setUpdateParameters(PreparedStatement stmt, TableMeta tableMeta, JSONObject record,
                                      String targetDbType, Map<String, String> columnMapping) throws SQLException {
        DBUtils.RecordLookup lookup = DBUtils.recordLookup(record);
        int index = 1;
        for (ColumnMeta column : tableMeta.columns()) {
            if (!column.isPrimaryKey()) {
                Object value = getMappedValue(lookup, column, columnMapping);
                setParameter(stmt, index++, column, value, targetDbType);
            }
        }
        for (ColumnMeta column : tableMeta.columns()) {
            if (column.isPrimaryKey()) {
                Object value = getMappedValue(lookup, column, columnMapping);
                setParameter(stmt, index++, column, value, targetDbType);
            }
        }
    }

    /**
     * 构造实际参与写入的目标字段集合。
     * <p>源表没有、目标表独有的字段（例如带默认值的 archive_flag）不参与 INSERT/UPDATE，
     * 这样 INSERT 时数据库会应用字段默认值，而不是被绑定为 NULL。</p>
     * <p>DELETE、没有任何可写字段、以及 UPDATE 缺少主键字段时保持原表结构，避免生成非法 SQL。</p>
     */
    private TableMeta resolveWriteTable(TableMeta targetTable, Map<String, String> columnMapping, String eventType) {
        if ("DELETE".equals(eventType) || columnMapping == null || columnMapping.isEmpty()) {
            return targetTable;
        }

        List<ColumnMeta> writableColumns = new ArrayList<>();
        for (ColumnMeta column : targetTable.columns()) {
            if (columnMapping.containsKey(column.getName())) {
                writableColumns.add(column);
            }
        }
        if (writableColumns.isEmpty() || writableColumns.size() == targetTable.columns().size()) {
            return targetTable;
        }
        // UPDATE 生成 ON CONFLICT / 主键匹配条件时需要主键字段，缺失时退回完整字段集合
        if ("UPDATE".equals(eventType) && !containsAllPrimaryKeys(writableColumns, targetTable)) {
            return targetTable;
        }

        TableMeta writeTable = new TableMeta(targetTable.getTable(), writableColumns);
        writeTable.setSchema(targetTable.getSchema());
        writeTable.setCatalog(targetTable.getCatalog());
        writeTable.setDbType(targetTable.getDbType());
        writeTable.setTableType(targetTable.getTableType());
        writeTable.setComment(targetTable.getComment());
        writeTable.setOptions(targetTable.getOptions());
        writeTable.setIndexes(targetTable.getIndexes());
        writeTable.setQuoteIdentifiers(targetTable.isQuoteIdentifiers());
        return writeTable;
    }

    private boolean containsAllPrimaryKeys(List<ColumnMeta> columns, TableMeta table) {
        for (ColumnMeta primaryKey : getPrimaryKeyColumns(table)) {
            boolean found = false;
            for (ColumnMeta column : columns) {
                if (column.getName() != null && column.getName().equals(primaryKey.getName())) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    /**
     * 解析目标字段 -> 源字段映射（忽略大小写）。
     * <p>配置了 header_map 时以配置为准；未配置时按上下游同名字段自动匹配。
     * 映射结果按目标表缓存，后续批次直接复用。</p>
     */
    private Map<String, String> resolveColumnMapping(TableMeta targetTable, FlowFile flowFile) {
        String tableKey = joinTableKey(targetTable.getCatalog(), targetTable.getSchema(), targetTable.getTable());
        Map<String, String> cached = this.columnMappingCache.get(tableKey);
        if (cached != null) {
            return cached;
        }
        Map<String, String> columnMapping = buildColumnMapping(targetTable, flowFile);
        this.columnMappingCache.put(tableKey, columnMapping);
        if (resolveHeaderMap(resolveSourceTableName(flowFile)).isEmpty()) {
            this.logDebug("未配置字段映射，按字段名忽略大小写自动匹配，表：" + tableKey + "，映射：" + columnMapping);
        }
        return columnMapping;
    }

    /**
     * 组合 catalog/schema/table，自动跳过空值，避免 ClickHouse 这类把 schema 回读为 catalog 时
     * 生成 {@code db.db.table} 的重复限定名。
     */
    private String joinTableKey(String catalog, String schema, String table) {
        StringBuilder key = new StringBuilder();
        String previous = null;
        for (String part : new String[] { catalog, schema, table }) {
            if (part == null || part.isBlank() || part.equals(previous)) {
                continue;
            }
            if (key.length() > 0) {
                key.append('.');
            }
            key.append(part);
            previous = part;
        }
        return key.toString();
    }

    /**
     * 构造目标字段 -> 源字段映射。
     * <p>header_map 中配置的字段名、目标表字段名、源数据字段名均忽略大小写匹配；
     * header_map 未配置映射的目标字段，回退为按同名字段（忽略大小写）自动匹配。</p>
     * <p>只保留源端确实存在对应字段的映射：目标表独有字段（例如带默认值的 archive_flag）
     * 不进入映射，写入时既不绑定参数、也不参与 SQL，从而让数据库使用字段默认值。</p>
     */
    private Map<String, String> buildColumnMapping(TableMeta targetTable, FlowFile flowFile) {
        Map<String, String> sourceColumns = resolveSourceColumns(flowFile);
        Map<String, String> configuredByTarget = configuredSourceByTarget(resolveSourceTableName(flowFile));

        Map<String, String> columnMapping = new HashMap<>();
        for (ColumnMeta targetColumn : targetTable.columns()) {
            String targetColumnName = targetColumn.getName();
            String sourceColumnName = configuredByTarget.get(normalizeColumnName(targetColumnName));
            if (sourceColumnName == null) {
                // 未配置映射时按目标字段名查找同名源字段
                sourceColumnName = targetColumnName;
            }
            String actualSourceColumn = sourceColumns.get(normalizeColumnName(sourceColumnName));
            if (actualSourceColumn == null) {
                // 源端没有该字段：跳过映射，避免写入时把它显式置为 NULL 覆盖目标端默认值
                continue;
            }
            columnMapping.put(targetColumnName, actualSourceColumn);
        }
        return columnMapping;
    }

    /**
     * 解析当前流文件对应的上游表名，用于选择表级字段映射。
     */
    private String resolveSourceTableName(FlowFile flowFile) {
        if (this.table != null && !this.table.trim().isEmpty()) {
            return this.table;
        }
        if (flowFile == null) {
            return null;
        }
        Object tableAttr = flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE);
        if (tableAttr != null) {
            return tableAttr.toString();
        }
        Object meta = flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        if (meta instanceof TableMeta tableMeta) {
            return tableMeta.getTable();
        }
        return null;
    }

    /**
     * 取当前表的字段映射；未配置表级映射时回退全局 header_map。
     */
    private List<Map<String, Object>> resolveHeaderMap(String sourceTableName) {
        if (tableHeaderMap != null && !tableHeaderMap.isEmpty() && sourceTableName != null) {
            List<Map<String, Object>> perTable = tableHeaderMap.get(sourceTableName);
            if (perTable == null) {
                for (Map.Entry<String, List<Map<String, Object>>> entry : tableHeaderMap.entrySet()) {
                    if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(sourceTableName)) {
                        perTable = entry.getValue();
                        break;
                    }
                }
            }
            if (perTable != null) {
                return perTable;
            }
        }
        return header_map == null ? List.of() : header_map;
    }

    /**
     * header_map 配置：目标字段（小写） -> 源字段。
     */
    private Map<String, String> configuredSourceByTarget(String sourceTableName) {
        Map<String, String> mapping = new HashMap<>();
        List<Map<String, Object>> headerMap = resolveHeaderMap(sourceTableName);
        if (headerMap.isEmpty()) {
            return mapping;
        }
        for (Map<String, Object> entry : headerMap) {
            if (entry == null) {
                continue;
            }
            Object source = entry.get("source");
            Object target = entry.get("target");
            if (source == null || target == null) {
                continue;
            }
            String sourceColumn = source.toString().trim();
            String targetColumn = target.toString().trim();
            if (sourceColumn.isEmpty() || targetColumn.isEmpty()) {
                continue;
            }
            mapping.put(normalizeColumnName(targetColumn), sourceColumn);
        }
        return mapping;
    }

    /**
     * 源字段索引：小写字段名 -> 实际字段名。
     * <p>优先使用记录中的实际 key（保证大小写与数据一致），再补充源表元数据。</p>
     */
    private Map<String, String> resolveSourceColumns(FlowFile flowFile) {
        Map<String, String> sourceColumns = new LinkedHashMap<>();
        JSONArray records = flowFile == null ? null : flowFile.getJsonArray();
        if (records != null && !records.isEmpty() && records.get(0) instanceof JSONObject) {
            for (String key : ((JSONObject) records.get(0)).keySet()) {
                // CDC 内部字段（如 __before）不参与源字段匹配
                if (!key.startsWith("__")) {
                    sourceColumns.put(normalizeColumnName(key), key);
                }
            }
        }

        Object meta = flowFile == null ? null : flowFile.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        if (meta instanceof TableMeta) {
            for (ColumnMeta column : ((TableMeta) meta).columns()) {
                if (column.getName() != null) {
                    sourceColumns.putIfAbsent(normalizeColumnName(column.getName()), column.getName());
                }
            }
        }
        return sourceColumns;
    }

    private String normalizeColumnName(String columnName) {
        return columnName == null ? "" : columnName.toLowerCase(Locale.ROOT);
    }

    /**
     * 读取目标字段对应的源字段值。
     */
    private Object getMappedValue(JSONObject record, ColumnMeta targetColumn, Map<String, String> columnMapping) {
        String sourceColumnName = columnMapping == null
            ? targetColumn.getName()
            : columnMapping.getOrDefault(targetColumn.getName(), targetColumn.getName());
        return DBUtils.getRecordValue(record, sourceColumnName);
    }

    /**
     * 使用已构建的记录访问器读取目标字段对应的源字段值，避免每列重复扫描记录字段。
     */
    private Object getMappedValue(DBUtils.RecordLookup lookup, ColumnMeta targetColumn,
                                  Map<String, String> columnMapping) {
        String sourceColumnName = columnMapping == null
            ? targetColumn.getName()
            : columnMapping.getOrDefault(targetColumn.getName(), targetColumn.getName());
        return lookup.get(sourceColumnName);
    }

    private void executeDDLSQL(Connection targetConn, FlowFile flowFile) throws SQLException {
        // 从flowfile属性获取SQL语句
        Object sqlAttr = flowFile.getAttribute(FlowFile.ATTRIBUTE_QUERY);
        if (sqlAttr == null) {
            throw new IllegalArgumentException("query事件类型需要提供_query属性");
        }

        String originalSql = sqlAttr.toString();
        String targetDbType = DBUtils.getDBType(this.datasource.getType(), this.datasource.getUrl());
        Object sourceSchemaAttr = flowFile.getAttribute(FlowFile.ATTRIBUTE_DATABASE);
        String sourceSchema = sourceSchemaAttr == null ? null : sourceSchemaAttr.toString();
        String targetSchema = getTargetSchema(flowFile);
        String sql = originalSql;
        try {
            sql = DatabaseConverter.translateDDL(targetDbType, originalSql, sourceSchema, targetSchema);
            DatabaseConverter.prepareDDLConnection(targetDbType, targetConn, targetSchema);

            // 如果没有记录数据，直接执行SQL
            try (Statement stmt = targetConn.createStatement()) {
                stmt.execute(sql);
                int updateCount = stmt.getUpdateCount();
                this.logInfo("已成功执行DDL语句，影响行数：" + updateCount);
            }
        } catch (SQLException e) {
            logDdlFailure(targetDbType, targetSchema, originalSql, sql, e);
            throw e;
        } catch (RuntimeException e) {
            logDdlFailure(targetDbType, targetSchema, originalSql, sql, e);
            throw e;
        }
        // DDL 会改变目标表结构，清空元数据缓存，让后续数据事件按新结构绑定参数
        this.tableMetaMap.clear();
        this.tableExistsCache.clear();
        this.columnMappingCache.clear();
    }

    private void logDdlFailure(
        String targetDbType, String targetSchema, String originalSql, String translatedSql, Exception e) {
        StringBuilder message = new StringBuilder("执行DDL失败")
            .append("，目标类型: ").append(targetDbType)
            .append("，目标Schema: ").append(targetSchema)
            .append("，SQL: ").append(translatedSql);
        if (translatedSql != null && !translatedSql.equals(originalSql)) {
            message.append("；原始SQL: ").append(originalSql);
        }
        message.append("；原因: ").append(e.getMessage());
        this.logError(message.toString());
    }

    /**
     * 从FlowFile中获取事件类型
     */
    private String getEventType(FlowFile flowFile) {
        Object eventTypeAttr = flowFile.getAttribute(FlowFile.ATTRIBUTE_EVENT_TYPE);
        if (eventTypeAttr != null) {
            return eventTypeAttr.toString().toUpperCase();
        }
        return null;
    }

    /**
     * 根据事件类型设置PreparedStatement参数
     */
    private void setStatementParameters(PreparedStatement stmt, TableMeta tableMeta, JSONObject record, String eventType,
                                        String targetDbType, Map<String, String> columnMapping) throws SQLException {
        if ("DELETE".equals(eventType)) {
            // DELETE语句只需要设置WHERE条件中的参数（通常是主键）
            setDeleteParameters(stmt, tableMeta, record, targetDbType, columnMapping);
        } else {
            // INSERT/UPDATE/REPLACE语句需要设置所有列的值
            setInsertUpdateParameters(stmt, tableMeta, record, targetDbType, columnMapping);
        }
    }

    /**
     * 设置DELETE语句的参数（只设置WHERE条件中的列）
     */
    private void setDeleteParameters(PreparedStatement stmt, TableMeta tableMeta, JSONObject record, String targetDbType,
                                     Map<String, String> columnMapping) throws SQLException {
        List<ColumnMeta> primaryKeys = getPrimaryKeyColumns(tableMeta);
        if (primaryKeys.isEmpty()) {
            // 如果没有主键，使用所有列作为WHERE条件
            primaryKeys = tableMeta.columns();
        }

        DBUtils.RecordLookup lookup = DBUtils.recordLookup(record);
        for (int i = 0; i < primaryKeys.size(); i++) {
            ColumnMeta column = primaryKeys.get(i);
            Object value = getMappedValue(lookup, column, columnMapping);
            setParameter(stmt, i + 1, column, value, targetDbType);
        }
    }

    /**
     * 设置INSERT/UPDATE/REPLACE语句的参数（设置所有列的值）
     */
    private void setInsertUpdateParameters(PreparedStatement stmt, TableMeta tableMeta, JSONObject record, String targetDbType,
                                           Map<String, String> columnMapping) throws SQLException {
        DBUtils.RecordLookup lookup = DBUtils.recordLookup(record);
        for (int i = 0; i < tableMeta.columns().size(); i++) {
            ColumnMeta column = tableMeta.columns().get(i);
            Object value = getMappedValue(lookup, column, columnMapping);
            setParameter(stmt, i + 1, column, value, targetDbType);
        }
    }

    /**
     * 按目标库方言绑定单个参数，具体差异下沉到数据源方言实现。
     * <p>绑定前先处理源库非严格模式可能产生的非法 ENUM 空串值。</p>
     */
    private void setParameter(PreparedStatement stmt, int index, ColumnMeta column, Object value, String targetDbType)
        throws SQLException {
        DatabaseConverter.bindParameter(targetDbType, stmt, index, column, normalizeParameterValue(column, value));
    }

    /**
     * 归一化写入参数值，兼容源库非严格模式下的非法 ENUM 空串。
     *
     * <p>MySQL 等源库在非严格模式（{@code sql_mode=''}）下允许向 ENUM 列写入不在枚举列表中的值，
     * MySQL 会把它保存为特殊的空字符串 {@code ''}。目标库开启严格模式时，直接写入空串会触发
     * {@code Data truncated for column}。当目标字段为可空 ENUM 且源值为空字符串时，将其转换为
     * {@code NULL} 后再绑定，既兼容源库语义，也避免同步任务因单条非法枚举值中断。</p>
     */
    static Object normalizeParameterValue(ColumnMeta column, Object value) {
        if (column == null || !column.isNullable() || !isEnumColumn(column)) {
            return value;
        }
        if (value instanceof String && ((String) value).isEmpty()) {
            return null;
        }
        return value;
    }

    /**
     * 判断目标字段是否为 ENUM 类型。
     * <p>部分驱动在 {@code TYPE_NAME} 中直接返回 {@code ENUM}，MySQL 元数据补充后的
     * {@code typeDefinition} 则为完整的 {@code enum('a','b')} 定义，两者都需要识别。</p>
     */
    private static boolean isEnumColumn(ColumnMeta column) {
        if (isEnumTypeName(column.getType())) {
            return true;
        }
        return isEnumTypeName(column.getTypeDefinition());
    }

    private static boolean isEnumTypeName(String typeName) {
        if (typeName == null) {
            return false;
        }
        String upper = typeName.trim().toUpperCase(Locale.ROOT);
        return "ENUM".equals(upper) || upper.startsWith("ENUM(") || upper.startsWith("ENUM ");
    }

    /**
     * UPDATE 事件的主键是否发生变化。
     * <p>CDC 的 UPDATE 事件会把变更前镜像放在 {@code __before} 中。</p>
     */
    private boolean primaryKeyChanged(TableMeta tableMeta, JSONObject record, Map<String, String> columnMapping) {
        JSONObject before = record.getJSONObject("__before");
        if (before == null) {
            return false;
        }
        for (ColumnMeta column : getPrimaryKeyColumns(tableMeta)) {
            String oldValue = stringValue(getMappedValue(before, column, columnMapping));
            String newValue = stringValue(getMappedValue(record, column, columnMapping));
            if (!java.util.Objects.equals(oldValue, newValue)) {
                return true;
            }
        }
        return false;
    }

    private String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        return value.toString();
    }

    /**
     * 获取表的主键列
     */
    private List<ColumnMeta> getPrimaryKeyColumns(TableMeta tableMeta) {
        List<ColumnMeta> primaryKeys = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            if (column.isPrimaryKey()) {
                primaryKeys.add(column);
            }
        }
        return primaryKeys;
    }

    // 自动注入方法
    public void setTable(String table) {
        this.table = table;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public void setDatasource(DatasourceInfo datasource) {
        this.datasource = datasource;
    }

    public String getSchema() {
        return schema;
    }

    public void setSchema(String schema) {
        this.schema = schema;
    }

    public void setSkipIfTableExists(Boolean skipIfTableExists) {
        this.skipIfTableExists = skipIfTableExists;
    }

    public Boolean getDropIfTableExists() {
        return dropIfTableExists;
    }

    public void setDropIfTableExists(Boolean dropIfTableExists) {
        this.dropIfTableExists = dropIfTableExists;
    }

    public void setIgnoreError(Boolean ignoreError) {
        this.ignoreError = ignoreError;
    }

    public void setHeader_map(List<Map<String, Object>> header_map) {
        this.header_map = header_map;
        this.columnMappingCache.clear();
    }

    public List<Map<String, Object>> getHeader_map() {
        return header_map;
    }

    public void setTableMapping(Map<String, String> tableMapping) {
        this.tableMapping = tableMapping;
    }

    public Map<String, String> getTableMapping() {
        return tableMapping;
    }

    public void setTableHeaderMap(Map<String, List<Map<String, Object>>> tableHeaderMap) {
        this.tableHeaderMap = tableHeaderMap;
        this.columnMappingCache.clear();
    }

    public String getNamingStrategy() {
        return namingStrategy;
    }

    public void setNamingStrategy(String namingStrategy) {
        this.namingStrategy = namingStrategy;
    }

    private boolean hasNamingStrategy() {
        return namingStrategy != null && !namingStrategy.trim().isEmpty();
    }

    public Map<String, List<Map<String, Object>>> getTableHeaderMap() {
        return tableHeaderMap;
    }
}
