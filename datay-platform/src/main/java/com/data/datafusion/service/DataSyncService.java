package com.data.datafusion.service;

import cn.hutool.core.util.RandomUtil;
import cn.hutool.json.JSONUtil;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.datafusion.domain.DataSync;
import com.data.datafusion.domain.DataSyncTableConfig;
import com.data.datafusion.domain.Job;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.DataSyncRepository;
import com.data.datafusion.repository.DataSyncTableConfigRepository;
import com.data.datafusion.security.SecurityUtils;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.DataSyncDTO;
import com.data.datafusion.service.dto.DataSyncTableConfigDTO;
import com.data.datafusion.service.dto.MaterializeOptionDTO;
import com.data.datafusion.service.dto.MaterializeOptionsDTO;
import com.data.datafusion.service.mapper.DataSyncMapper;
import com.data.datafusion.service.mapper.DataSyncTableConfigMapper;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
import com.data.datasource.DataSourceConnection;
import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.provider.JdbcDataSourceProvider;
import com.data.datasource.provider.influxdb.InfluxDbDataSourceProvider;
import com.data.metadata.util.DBUtils;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.DBType;
import com.data.metadata.IdentifierCaseStrategy;
import com.data.metadata.TableMeta;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.ZonedDateTime;
import java.util.*;
import org.quartz.CronExpression;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service Implementation for managing {@link com.data.datafusion.domain.DataSync}.
 */
@Service
@Transactional
public class DataSyncService {

    private static final Logger LOG = LoggerFactory.getLogger(DataSyncService.class);

    private final DataSyncRepository dataSyncRepository;
    private final DataSourceService dataSourceService;

    private final DataSyncTableConfigMapper dataSyncTableConfigMapper;
    private final DataSyncMapper dataSyncMapper;

    private final DataSyncTableConfigRepository dataSyncTableConfigRepository;
    private final JobService jobService;
    private final MaterializeOptionsService materializeOptionsService;

    public DataSyncService(
        DataSyncRepository dataSyncRepository,
        DataSourceService dataSourceService,
        DataSyncTableConfigMapper dataSyncTableConfigMapper,
        DataSyncMapper dataSyncMapper,
        DataSyncTableConfigRepository dataSyncTableConfigRepository,
        JobService jobService,
        MaterializeOptionsService materializeOptionsService
    ) {
        this.dataSyncRepository = dataSyncRepository;
        this.dataSourceService = dataSourceService;
        this.dataSyncTableConfigMapper = dataSyncTableConfigMapper;
        this.dataSyncMapper = dataSyncMapper;
        this.dataSyncTableConfigRepository = dataSyncTableConfigRepository;
        this.jobService = jobService;
        this.materializeOptionsService = materializeOptionsService;
    }

    /**
     * 目标数据源在建表时支持的数据库特定高级配置项。
     */
    @Transactional(readOnly = true)
    public MaterializeOptionsDTO getTargetOptions(String targetDataSourceId) {
        MaterializeOptionsDTO response = new MaterializeOptionsDTO();
        response.setOptions(List.of());
        response.setValues(new LinkedHashMap<>());
        if (!hasText(targetDataSourceId)) {
            return response;
        }
        Optional<DataSourceDTO> targetOpt = dataSourceService.findOne(targetDataSourceId);
        if (targetOpt.isEmpty()) {
            return response;
        }
        DataSourceDTO target = targetOpt.get();
        String dbType = DBUtils.getDBType(target.getType(), target.getUrl());
        List<MaterializeOptionDTO> options = materializeOptionsService.describe(dbType);
        Map<String, String> values = new LinkedHashMap<>();
        for (MaterializeOptionDTO option : options) {
            values.put(option.getKey(), option.getDefaultValue() == null ? "" : option.getDefaultValue());
        }
        response.setDbType(dbType);
        response.setOptions(options);
        response.setValues(values);
        return response;
    }

    /**
     * Save a dataSync.
     *
     * @param dataSyncDTO the entity to save.
     * @return the persisted entity.
     */
    public DataSyncDTO save(DataSyncDTO dataSyncDTO) {
        LOG.debug("Request to save DataSync : {}", dataSyncDTO);
        DataSync dataSync = dataSyncMapper.toEntity(dataSyncDTO);
        dataSync = dataSyncRepository.save(dataSync);
        List<DataSyncTableConfig> dataSyncTableConfigs = persistTableConfigs(dataSync.getId().toString(), dataSyncDTO.getSelectedTables());
        DataSyncDTO newDataSyncDTO = dataSyncMapper.toDto(dataSync);
        newDataSyncDTO.setSelectedTables(dataSyncTableConfigMapper.toDto(dataSyncTableConfigs));
        return newDataSyncDTO;
    }

    /**
     * Update a dataSync.
     *
     * @param dataSyncDTO the entity to save.
     * @return the persisted entity.
     */
    public DataSyncDTO update(DataSyncDTO dataSyncDTO) {
        LOG.debug("Request to update DataSync : {}", dataSyncDTO);
        dataSyncRepository.findById(dataSyncDTO.getId()).ifPresent(existing -> {
            // 编辑任务不应改变上线状态，也不应因客户端未携带 Cron 而清空调度配置
            dataSyncDTO.setStatus(existing.getStatus());
            dataSyncDTO.setLastStatus(existing.getLastStatus());
            if (!hasText(dataSyncDTO.getCron())) {
                dataSyncDTO.setCron(existing.getCron());
            }
            if (!hasText(dataSyncDTO.getJobCode())) {
                dataSyncDTO.setJobCode(existing.getJobCode());
            }
        });
        DataSync dataSync = dataSyncMapper.toEntity(dataSyncDTO);
        dataSync = dataSyncRepository.save(dataSync);
        dataSyncTableConfigRepository.deleteAllBySyncTask(dataSync.getId().toString());
        List<DataSyncTableConfig> dataSyncTableConfigs = persistTableConfigs(dataSync.getId().toString(), dataSyncDTO.getSelectedTables());
        DataSyncDTO newDataSyncDTO = dataSyncMapper.toDto(dataSync);
        newDataSyncDTO.setSelectedTables(dataSyncTableConfigMapper.toDto(dataSyncTableConfigs));
        return newDataSyncDTO;
    }

    /**
     * 保存任务的表配置。
     *
     * <p>表配置在更新时采用「先删后建」策略，主键需要重新生成。客户端回传的旧 ID 对应的记录
     * 此时已经从数据库删除，若继续携带旧 ID，{@code saveAll} 会走 merge 去数据库查找不存在的记录，
     * 从而抛出 {@code StaleObjectStateException}（409 Conflict）。因此这里统一清空 ID 并重新生成。</p>
     */
    private List<DataSyncTableConfig> persistTableConfigs(String syncTaskId, List<DataSyncTableConfigDTO> selectedTables) {
        if (selectedTables == null || selectedTables.isEmpty()) {
            return Collections.emptyList();
        }
        for (DataSyncTableConfigDTO tableConfigDTO : selectedTables) {
            tableConfigDTO.setSyncTask(syncTaskId);
            tableConfigDTO.setId(null);
        }
        return dataSyncTableConfigRepository.saveAll(dataSyncTableConfigMapper.toEntity(selectedTables));
    }

    /**
     * Partially update a dataSync.
     *
     * @param dataSyncDTO the entity to update partially.
     * @return the persisted entity.
     */
    public Optional<DataSyncDTO> partialUpdate(DataSyncDTO dataSyncDTO) {
        LOG.debug("Request to partially update DataSync : {}", dataSyncDTO);

        return dataSyncRepository
            .findById(dataSyncDTO.getId())
            .map(existingDataSync -> {
                dataSyncMapper.partialUpdate(existingDataSync, dataSyncDTO);

                return existingDataSync;
            })
            .map(dataSyncRepository::save)
            .map(dataSyncMapper::toDto);
    }

    /**
     * Get all the dataSyncs.
     *
     * @param pageable the pagination information.
     * @return the list of entities.
     */
    @Transactional(readOnly = true)
    public Page<DataSyncDTO> findAll(Pageable pageable) {
        LOG.debug("Request to get all DataSyncs");
        return dataSyncRepository.findAll(pageable).map(dataSyncMapper::toDto);
    }

    /**
     * Get one dataSync by id.
     *
     * @param id the id of the entity.
     * @return the entity.
     */
    @Transactional(readOnly = true)
    public Optional<DataSyncDTO> findOne(String id) {
        LOG.debug("Request to get DataSync : {}", id);
        Optional<DataSyncDTO> dataSyncDTO = dataSyncRepository.findById(id).map(dataSyncMapper::toDto);
        if (dataSyncDTO.isPresent()) {
            List<DataSyncTableConfig> dataSyncTableConfigs = dataSyncTableConfigRepository.findAllBySyncTask(id);
            dataSyncDTO.get().setSelectedTables(dataSyncTableConfigMapper.toDto(dataSyncTableConfigs));
        }
        return dataSyncDTO;
    }

    /**
     * Delete the dataSync by id.
     *
     * @param id the id of the entity.
     */
    public void delete(String id) {
        LOG.debug("Request to delete DataSync : {}", id);
        Optional<DataSyncDTO> dataSyncDTO = findOne(id);
        if (dataSyncDTO.isPresent()) {
            dataSyncRepository.deleteById(id);
            dataSyncTableConfigRepository.deleteAllBySyncTask(id);
            String jobCode = dataSyncDTO.get().getJobCode();
            if (jobCode != null && !jobCode.isEmpty()) {
                jobService.delete(jobCode);
            }
        }
    }

    public void createDataSyncTask(DataSyncDTO dataSyncDTO) {
        try {
            if (!("DATA_ONLY").equals(dataSyncDTO.getType())) {
                syncTablesDDL(dataSyncDTO);
            }
            if (!("SCHEMA_ONLY").equals(dataSyncDTO.getType())) {
                Job job = saveETLJob(dataSyncDTO);
                dataSyncDTO.setJobCode(job.getId().toString());
                if (TaskConstants.TASK_STATUS_ONLINE.equals(dataSyncDTO.getStatus())) {
                    // 已上线任务编辑保存后刷新调度器中的 Job 定义与 Cron 触发器
                    jobService.online(job, false);
                }
            }
            dataSyncRepository.save(dataSyncMapper.toEntity(dataSyncDTO));
        } catch (SQLException e) {
            dataSyncDTO.setStatus("FAILED");
            dataSyncRepository.save(dataSyncMapper.toEntity(dataSyncDTO));
            throw new RuntimeException(e);
        }
    }

    /**
     * 将数据迁移任务上线并按 Cron 周期调度。
     *
     * @param id   数据迁移任务 ID
     * @param cron 调度周期（Cron 表达式），为空时沿用任务已有配置
     * @return 更新后的任务
     */
    public DataSyncDTO online(String id, String cron) {
        LOG.debug("Request to online DataSync : {}, cron : {}", id, cron);
        DataSync dataSync = dataSyncRepository
            .findById(id)
            .orElseThrow(() -> new IllegalArgumentException("数据迁移任务不存在: " + id));
        if ("SCHEMA_ONLY".equals(dataSync.getType())) {
            throw new IllegalArgumentException("仅结构任务不生成执行 Job，不支持定时调度");
        }
        String normalizedCron = hasText(cron) ? cron.trim() : (dataSync.getCron() == null ? null : dataSync.getCron().trim());
        if (!hasText(normalizedCron)) {
            throw new IllegalArgumentException("请设置调度周期（Cron 表达式）");
        }
        if (!CronExpression.isValidExpression(normalizedCron)) {
            throw new IllegalArgumentException("调度周期（Cron 表达式）不合法: " + normalizedCron);
        }

        Job job = hasText(dataSync.getJobCode()) ? jobService.findOneJob(dataSync.getJobCode()).orElse(null) : null;
        if (job == null) {
            DataSyncDTO dto = dataSyncMapper.toDto(dataSync);
            dto.setSelectedTables(dataSyncTableConfigMapper.toDto(dataSyncTableConfigRepository.findAllBySyncTask(id)));
            job = saveETLJob(dto);
            dataSync.setJobCode(job.getId());
        }

        dataSync.setCron(normalizedCron);
        dataSync.setStatus(TaskConstants.TASK_STATUS_ONLINE);
        dataSync.setUpdateTime(ZonedDateTime.now());
        dataSync = dataSyncRepository.save(dataSync);

        job.setCron(normalizedCron);
        job.setStatus(TaskConstants.TASK_STATUS_ONLINE);
        job.setUpdateTime(ZonedDateTime.now());
        job = jobService.save(job);
        jobService.online(job, false);
        LOG.info("数据迁移任务已上线调度: id={}, cron={}", dataSync.getId(), normalizedCron);
        return toDtoWithTables(dataSync);
    }

    /**
     * 将数据迁移任务下线并取消周期调度。
     *
     * @param id 数据迁移任务 ID
     * @return 更新后的任务
     */
    public DataSyncDTO offline(String id) {
        LOG.debug("Request to offline DataSync : {}", id);
        DataSync dataSync = dataSyncRepository
            .findById(id)
            .orElseThrow(() -> new IllegalArgumentException("数据迁移任务不存在: " + id));
        dataSync.setStatus(TaskConstants.TASK_STATUS_OFFLINE);
        dataSync.setUpdateTime(ZonedDateTime.now());
        dataSync = dataSyncRepository.save(dataSync);

        if (hasText(dataSync.getJobCode())) {
            jobService
                .findOneJob(dataSync.getJobCode())
                .ifPresent(job -> {
                    job.setUpdateTime(ZonedDateTime.now());
                    jobService.offline(job);
                });
        }
        LOG.info("数据迁移任务已下线调度: id={}", dataSync.getId());
        return toDtoWithTables(dataSync);
    }

    private DataSyncDTO toDtoWithTables(DataSync dataSync) {
        DataSyncDTO dto = dataSyncMapper.toDto(dataSync);
        dto.setSelectedTables(dataSyncTableConfigMapper.toDto(dataSyncTableConfigRepository.findAllBySyncTask(dataSync.getId())));
        return dto;
    }

    public void executeDataSyncNow(String id) {
        Optional<DataSyncDTO> dataSyncOpt = findOne(id);
        if (!dataSyncOpt.isPresent()) {
            throw new RuntimeException("DataSync not found: " + id);
        }
        DataSyncDTO dataSyncDTO = dataSyncOpt.get();
        if ("SCHEMA_ONLY".equals(dataSyncDTO.getType())) {
            try {
                syncTablesDDL(dataSyncDTO);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        } else {
            String jobCode = dataSyncDTO.getJobCode();
            if (jobCode != null && !jobCode.isEmpty()) {
                jobService.findOneJob(jobCode).ifPresent(jobService::executeOnce);
            }
        }
    }

    public void syncTablesDDL(DataSyncDTO dataSyncDTO) throws SQLException {
        Optional<DataSourceDTO> sourceOpt = dataSourceService.findOne(dataSyncDTO.getSource());
        Optional<DataSourceDTO> targetOpt = dataSourceService.findOne(dataSyncDTO.getTarget());
        if (sourceOpt.isEmpty() || targetOpt.isEmpty()) {
            return;
        }
        DataSourceDTO source = sourceOpt.get();
        DataSourceDTO target = targetOpt.get();
        if (!isJdbcDatasource(target)) {
            // Elasticsearch 等非 JDBC 目标无建表概念，跳过 DDL，写入时按需创建索引
            LOG.debug("目标数据源 {} 为非 JDBC 类型，跳过建表 DDL", target.getType());
            return;
        }
        DatasourceInfo sourceInfo = DataSourceQueryService.toDatasourceInfo(source);
        DatasourceInfo targetInfo = DataSourceQueryService.toDatasourceInfo(target);
        boolean quackTarget = targetInfo.getUrl() != null && targetInfo.getUrl().startsWith("quack:");
        if (isJdbcDatasource(source)) {
            try (
                Connection sConnection = DBUtils.getConnection(sourceInfo);
                Connection tConnection = DBUtils.getConnection(targetInfo)
            ) {
                syncTablesDDLFromJdbc(sConnection, tConnection, dataSyncDTO, source, target, quackTarget);
            }
            return;
        }
        // InfluxDB 等非 JDBC 源端：通过统一连接抽象读取元数据，再转换生成目标表 DDL
        try (
            DataSourceConnection sConnection = DataSourceProviderFactory.connect(sourceInfo);
            Connection tConnection = DBUtils.getConnection(targetInfo)
        ) {
            syncTablesDDLFromConnection(sConnection, tConnection, dataSyncDTO, source, target, quackTarget);
        } catch (SQLException e) {
            throw e;
        } catch (Exception e) {
            throw new SQLException("同步源表结构失败: " + e.getMessage(), e);
        }
    }

    private void syncTablesDDLFromJdbc(
        Connection sConnection,
        Connection tConnection,
        DataSyncDTO dataSyncDTO,
        DataSourceDTO source,
        DataSourceDTO target,
        boolean quackTarget
    ) throws SQLException {
        List<DataSyncTableConfigDTO> selectedTables = dataSyncDTO.getSelectedTables();
        if (selectedTables == null || selectedTables.stream().noneMatch(table -> hasText(table.getSrcTableName()))) {
            // 未选择表时按全库同步处理：创建源 schema 下所有表的目标表结构
            String srcSchema = resolveSourceSchema(dataSyncDTO, source);
            String desSchema = resolveTargetSchema(dataSyncDTO, target);
            IdentifierCaseStrategy namingStrategy = IdentifierCaseStrategy.from(dataSyncDTO.getNamingStrategy());
            for (TableMeta tableMeta : DBUtils.getBaseTableList(sConnection, srcSchema)) {
                String tableName = tableMeta.getTable();
                if (!hasText(tableName) || tableName.endsWith("_backup") || tableName.endsWith("_tmp")) {
                    continue;
                }
                String tableSchema = hasText(tableMeta.getSchema()) ? tableMeta.getSchema() : srcSchema;
                createTargetTable(
                    sConnection,
                    tConnection,
                    source,
                    target,
                    tableSchema,
                    tableName,
                    desSchema,
                    tableName,
                    null,
                    null,
                    namingStrategy,
                    quackTarget
                );
            }
            return;
        }
        IdentifierCaseStrategy namingStrategy = IdentifierCaseStrategy.from(dataSyncDTO.getNamingStrategy());
        for (DataSyncTableConfigDTO tableConfigDTO : selectedTables) {
            if (!hasText(tableConfigDTO.getSrcTableName())) {
                continue;
            }
            createTargetTable(
                sConnection,
                tConnection,
                source,
                target,
                tableConfigDTO.getSrcSchemaName(),
                tableConfigDTO.getSrcTableName(),
                tableConfigDTO.getDesSchemaName(),
                tableConfigDTO.getDesTableName(),
                firstNonBlank(tableConfigDTO.getDesColPks(), tableConfigDTO.getSrcColPks()),
                tableConfigDTO.getColumeConfig(),
                namingStrategy,
                quackTarget
            );
        }
    }

    private void syncTablesDDLFromConnection(
        DataSourceConnection sConnection,
        Connection tConnection,
        DataSyncDTO dataSyncDTO,
        DataSourceDTO source,
        DataSourceDTO target,
        boolean quackTarget
    ) throws Exception {
        List<DataSyncTableConfigDTO> selectedTables = dataSyncDTO.getSelectedTables();
        if (selectedTables == null || selectedTables.stream().noneMatch(table -> hasText(table.getSrcTableName()))) {
            String srcSchema = resolveSourceSchema(dataSyncDTO, source);
            String desSchema = resolveTargetSchema(dataSyncDTO, target);
            IdentifierCaseStrategy namingStrategy = IdentifierCaseStrategy.from(dataSyncDTO.getNamingStrategy());
            for (TableMeta tableMeta : sConnection.getTables(srcSchema, null, null)) {
                String tableName = tableMeta.getTable();
                if (!hasText(tableName) || tableName.endsWith("_backup") || tableName.endsWith("_tmp")) {
                    continue;
                }
                String tableSchema = hasText(tableMeta.getSchema()) ? tableMeta.getSchema() : srcSchema;
                createTargetTable(
                    sConnection,
                    tConnection,
                    source,
                    target,
                    tableSchema,
                    tableName,
                    desSchema,
                    tableName,
                    null,
                    null,
                    namingStrategy,
                    quackTarget
                );
            }
            return;
        }
        IdentifierCaseStrategy namingStrategy = IdentifierCaseStrategy.from(dataSyncDTO.getNamingStrategy());
        for (DataSyncTableConfigDTO tableConfigDTO : selectedTables) {
            if (!hasText(tableConfigDTO.getSrcTableName())) {
                continue;
            }
            createTargetTable(
                sConnection,
                tConnection,
                source,
                target,
                tableConfigDTO.getSrcSchemaName(),
                tableConfigDTO.getSrcTableName(),
                tableConfigDTO.getDesSchemaName(),
                tableConfigDTO.getDesTableName(),
                firstNonBlank(tableConfigDTO.getDesColPks(), tableConfigDTO.getSrcColPks()),
                tableConfigDTO.getColumeConfig(),
                namingStrategy,
                quackTarget
            );
        }
    }

    private void createTargetTable(
        Connection sConnection,
        Connection tConnection,
        DataSourceDTO source,
        DataSourceDTO target,
        String srcSchema,
        String srcTableName,
        String desSchema,
        String desTableName,
        String desColPks,
        String tableConfigJson,
        IdentifierCaseStrategy namingStrategy,
        boolean quackTarget
    ) throws SQLException {
        String targetSchema = hasText(desSchema) ? desSchema : target.getSchemaName();
        String targetTableName = namingStrategy.apply(hasText(desTableName) ? desTableName : srcTableName);
        if (DBUtils.tableExists(tConnection, targetSchema, targetTableName)) {
            return;
        }
        String sourceSchema = hasText(srcSchema) ? srcSchema : source.getSchemaName();
        TableMeta srcTable = DBUtils.getTableMetaData(sConnection, sourceSchema, srcTableName);
        // 表结构元数据不包含表注释，单独读取，保证迁移后表注释也能落到目标库
        String sourceTableComment = DBUtils.getTableComment(sConnection, null, sourceSchema, srcTableName);
        if (hasText(sourceTableComment)) {
            srcTable.setComment(sourceTableComment);
        }
        // DuckDB 等无界字符串源：建目标表前按实际数据推断字段长度，避免全部落成 TEXT/CLOB
        DataSourceProvider sourceProvider = DataSourceProviderFactory.provider(source.getType());
        if (sourceProvider instanceof JdbcDataSourceProvider jdbcSourceProvider) {
            jdbcSourceProvider.enrichTableMetaForSync(sConnection, sourceSchema, srcTableName, srcTable);
        }
        createTargetTableFromMeta(
            srcTable,
            tConnection,
            source,
            target,
            targetSchema,
            targetTableName,
            desColPks,
            tableConfigJson,
            namingStrategy,
            quackTarget
        );
    }

    private void createTargetTable(
        DataSourceConnection sConnection,
        Connection tConnection,
        DataSourceDTO source,
        DataSourceDTO target,
        String srcSchema,
        String srcTableName,
        String desSchema,
        String desTableName,
        String desColPks,
        String tableConfigJson,
        IdentifierCaseStrategy namingStrategy,
        boolean quackTarget
    ) throws Exception {
        String targetSchema = hasText(desSchema) ? desSchema : target.getSchemaName();
        String targetTableName = namingStrategy.apply(hasText(desTableName) ? desTableName : srcTableName);
        if (DBUtils.tableExists(tConnection, targetSchema, targetTableName)) {
            return;
        }
        String sourceSchema = hasText(srcSchema) ? srcSchema : source.getSchemaName();
        TableMeta srcTable = sConnection.getTableMeta(sourceSchema, srcTableName);
        if (srcTable == null || srcTable.columns() == null || srcTable.columns().isEmpty()) {
            throw new SQLException("无法读取源表结构: " + srcTableName);
        }
        if (!hasText(srcTable.getDbType())) {
            srcTable.setDbType(DBUtils.getDBType(source.getType(), source.getUrl()));
        }
        createTargetTableFromMeta(
            srcTable,
            tConnection,
            source,
            target,
            targetSchema,
            targetTableName,
            desColPks,
            tableConfigJson,
            namingStrategy,
            quackTarget
        );
    }

    private void createTargetTableFromMeta(
        TableMeta srcTable,
        Connection tConnection,
        DataSourceDTO source,
        DataSourceDTO target,
        String targetSchema,
        String targetTableName,
        String desColPks,
        String tableConfigJson,
        IdentifierCaseStrategy namingStrategy,
        boolean quackTarget
    ) throws SQLException {
        String targetDbType = DBUtils.getDBType(target.getType(), target.getUrl());
        // 转换并创建目标表
        TableMeta targetTable = DatabaseConverter.convert(
            DBUtils.getDBType(source.getType(), source.getUrl()),
            targetDbType,
            srcTable
        );
        // 先按任务级命名策略转换表名与字段名，再开启标识符引用；已有目标表不会走到这里，因此不会被重命名。
        namingStrategy.apply(targetTable);
        targetTable.setTable(targetTableName);
        targetTable.setQuoteIdentifiers(true);
        targetTable.setSchema(targetSchema);
        String targetCatalog = resolveTargetCatalog(targetDbType, quackTarget);
        if (targetCatalog != null) {
            targetTable.setCatalog(targetCatalog);
        }
        // 同步任务里配置的目标主键需要落到目标表：ClickHouse 依赖它生成 ORDER BY，
        // MySQL 等关系库也依赖它生成主键，否则建表会退化成无主键表。
        applyPrimaryKeys(targetTable, firstNonBlank(desColPks, sourcePrimaryKeys(srcTable)));
        // 每张表可配置目标数据库特定的建表选项（Doris 表模型/分桶、ClickHouse 引擎等）
        targetTable.setDbType(targetDbType);
        applyTableOptions(targetDbType, targetTable, tableConfigJson);
        // 目标命名空间准备（如 Iceberg namespace 不存在时自动创建）
        DataSourceProvider targetProvider = DataSourceProviderFactory.provider(target.getType());
        if (targetProvider instanceof JdbcDataSourceProvider jdbcProvider) {
            jdbcProvider.prepareTableCreate(
                DataSourceQueryService.toDatasourceInfo(target),
                tConnection,
                targetCatalog,
                targetSchema
            );
        }
        String ddl = DatabaseConverter.generateTableDDL(targetDbType, targetTable);
        DBUtils.execute(tConnection, ddl);
        // 部分数据库（如 DuckLake）的表级选项需要在建表后执行附加语句
        for (String statement : DatabaseConverter.generatePostCreateStatements(targetDbType, targetTable)) {
            DBUtils.execute(tConnection, statement);
        }
    }

    /**
     * 将同步配置里的目标主键应用到目标表元数据，并同步去掉主键列的可空标记。
     */
    private static void applyPrimaryKeys(TableMeta targetTable, String primaryKeys) {
        if (targetTable == null || !hasText(primaryKeys)) {
            return;
        }
        Set<String> keys = new LinkedHashSet<>();
        for (String part : primaryKeys.split(",")) {
            String key = stripIdentifier(part);
            if (!key.isEmpty()) {
                keys.add(key);
            }
        }
        if (keys.isEmpty()) {
            return;
        }
        for (ColumnMeta column : targetTable.columns()) {
            column.setPrimaryKey(false);
        }
        for (ColumnMeta column : targetTable.columns()) {
            if (containsKeyIgnoreCase(keys, column.getName())) {
                column.setPrimaryKey(true);
                column.setNullable(false);
            }
        }
    }

    /**
     * 应用目标库特定的建表选项；未配置或目标库不支持时保持原有建表行为。
     */
    private void applyTableOptions(String targetDbType, TableMeta targetTable, String tableConfigJson) {
        Map<String, String> options = extractDbOptions(tableConfigJson);
        if (!options.isEmpty()) {
            materializeOptionsService.apply(targetDbType, targetTable, options);
        }
    }

    /**
     * 从表级 columeConfig 中提取数据库建表高级选项。
     */
    static Map<String, String> extractDbOptions(String tableConfigJson) {
        Map<String, String> options = new LinkedHashMap<>();
        JSONObject config = parseTableConfig(tableConfigJson);
        if (config == null) {
            return options;
        }
        JSONObject dbOptions = config.getJSONObject("dbOptions");
        if (dbOptions == null) {
            return options;
        }
        for (Map.Entry<String, Object> entry : dbOptions.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            options.put(entry.getKey(), entry.getValue() == null ? "" : String.valueOf(entry.getValue()));
        }
        return options;
    }

    /**
     * 从表级 columeConfig 中提取字段映射（源字段 -> 目标字段）。
     */
    static List<Map<String, Object>> extractFieldMapping(String tableConfigJson) {
        List<Map<String, Object>> mapping = new ArrayList<>();
        JSONObject config = parseTableConfig(tableConfigJson);
        if (config == null) {
            return mapping;
        }
        JSONArray entries = config.getJSONArray("fieldMapping");
        if (entries == null) {
            return mapping;
        }
        for (int i = 0; i < entries.size(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            if (entry == null) {
                continue;
            }
            String source = entry.getString("source");
            String target = entry.getString("target");
            if (!hasText(source) || !hasText(target)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("source", source);
            item.put("target", target);
            mapping.add(item);
        }
        return mapping;
    }

    /**
     * 从表级 columeConfig 中提取读取分区字段；未配置时返回 {@code null}。
     */
    static String extractPartitionColumn(String tableConfigJson) {
        JSONObject config = parseTableConfig(tableConfigJson);
        if (config == null) {
            return null;
        }
        String column = config.getString("partitionColumn");
        return hasText(column) ? column.trim() : null;
    }

    private static JSONObject parseTableConfig(String tableConfigJson) {
        if (!hasText(tableConfigJson)) {
            return null;
        }
        try {
            return JSONObject.parseObject(tableConfigJson);
        } catch (Exception e) {
            LOG.warn("解析表配置失败，已忽略：{}", e.getMessage());
            return null;
        }
    }

    private static String sourcePrimaryKeys(TableMeta sourceTable) {
        if (sourceTable == null) {
            return null;
        }
        List<String> keys = new ArrayList<>();
        for (ColumnMeta column : sourceTable.columns()) {
            if (column.isPrimaryKey()) {
                keys.add(column.getName());
            }
        }
        return keys.isEmpty() ? null : String.join(",", keys);
    }

    private static String firstNonBlank(String first, String second) {
        return hasText(first) ? first : second;
    }

    private static boolean containsKeyIgnoreCase(Set<String> keys, String name) {
        if (name == null) {
            return false;
        }
        for (String key : keys) {
            if (key.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    private static String stripIdentifier(String value) {
        if (value == null) {
            return "";
        }
        String result = value.trim();
        while (result.length() >= 2) {
            char first = result.charAt(0);
            char last = result.charAt(result.length() - 1);
            if ((first == '`' && last == '`') || (first == '"' && last == '"') || (first == '\'' && last == '\'') ||
                (first == '[' && last == ']')) {
                result = result.substring(1, result.length() - 1).trim();
                continue;
            }
            break;
        }
        return result;
    }

    /**
     * 解析同步建表时目标表需要携带的 catalog。
     *
     * <p>Quack / DuckLake / Polaris 连接底层都是本地 DuckDB 库，只有显式指定 catalog 才能把表建到远端，
     * 否则会落到本地 scratch 库。</p>
     */
    static String resolveTargetCatalog(String targetDbType, boolean quackTarget) {
        if (quackTarget) {
            return DBUtils.QUACK_CATALOG;
        }
        if (DBType.DUCKLAKE.name().equalsIgnoreCase(targetDbType)) {
            return DBUtils.DUCKLAKE_CATALOG;
        }
        if (DBType.POLARIS.name().equalsIgnoreCase(targetDbType)) {
            return DBUtils.POLARIS_CATALOG;
        }
        return null;
    }

    /**
     * 解析源端 schema：优先取表配置中的 schema，未选表时回退到数据源配置的 schema。
     */
    private static String resolveSourceSchema(DataSyncDTO dataSyncDTO, DataSourceDTO source) {
        if (dataSyncDTO.getSelectedTables() != null) {
            return dataSyncDTO
                .getSelectedTables()
                .stream()
                .map(DataSyncTableConfigDTO::getSrcSchemaName)
                .filter(DataSyncService::hasText)
                .findFirst()
                .orElseGet(() -> source == null ? null : source.getSchemaName());
        }
        return source == null ? null : source.getSchemaName();
    }

    /**
     * 解析目标端 schema：优先取表配置中的 schema，未选表时回退到数据源配置的 schema。
     */
    private static String resolveTargetSchema(DataSyncDTO dataSyncDTO, DataSourceDTO target) {
        if (dataSyncDTO.getSelectedTables() != null) {
            return dataSyncDTO
                .getSelectedTables()
                .stream()
                .map(DataSyncTableConfigDTO::getDesSchemaName)
                .filter(DataSyncService::hasText)
                .findFirst()
                .orElseGet(() -> target == null ? null : target.getSchemaName());
        }
        return target == null ? null : target.getSchemaName();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 归一化数据迁移并发数：未配置或非法值回退为 1。
     */
    static int normalizeParallelism(Integer parallelism) {
        return parallelism == null || parallelism < 1 ? 1 : parallelism;
    }

    /**
     * 是否为 JDBC 数据源。缺省（无类型）按 JDBC 处理，保持历史行为。
     */
    private static boolean isJdbcDatasource(DataSourceDTO dto) {
        if (dto == null || dto.getType() == null || dto.getType().isBlank()) {
            return true;
        }
        return DataSourceProviderFactory.provider(dto.getType()) instanceof JdbcDataSourceProvider;
    }

    public Job saveETLJob(DataSyncDTO dataSyncDTO) {
        Job job = new Job();
        if (dataSyncDTO.getJobCode() != null) {
            job.setId(dataSyncDTO.getJobCode());
        }
        job.setJobName(dataSyncDTO.getJobName());
        job.setType(TaskConstants.TASK_TYPE_ETL);
        job.setStatus(dataSyncDTO.getStatus());
        job.setCron(dataSyncDTO.getCron());
        job.setUpdateTime(ZonedDateTime.now());
        job.setCreateTime(ZonedDateTime.now());
        job.setJobContext(generateETLJobJson(dataSyncDTO));
        // 设置租户ID，防止更新时merge操作覆盖tenant_id为空
        String tenantId = dataSyncDTO.getTenantId();
        job.setTenantId(
            tenantId != null && !tenantId.isBlank() ? tenantId : SecurityUtils.getCurrentTenantIdString().orElse(null)
        );
        return jobService.save(job);
    }

    public String generateETLJobJson(DataSyncDTO dataSyncDTO) {
        // 获取源和目标数据源
        Optional<DataSourceDTO> sourceOptional = dataSourceService.findOne(dataSyncDTO.getSource());
        Optional<DataSourceDTO> targetOptional = dataSourceService.findOne(dataSyncDTO.getTarget());

        DataSourceDTO source = sourceOptional.orElse(null);
        DataSourceDTO target = targetOptional.orElse(null);

        Map<String, Object> etlJobJson = new LinkedHashMap<>();
        List<Map<String, Object>> units = new ArrayList<>();
        List<Map<String, Object>> connections = new ArrayList<>();

        List<DataSyncTableConfigDTO> selectedTables = dataSyncDTO.getSelectedTables() == null
            ? Collections.emptyList()
            : dataSyncDTO.getSelectedTables();
        String srcSchema = resolveSourceSchema(dataSyncDTO, source);
        String desSchema = resolveTargetSchema(dataSyncDTO, target);
        int readParallelism = normalizeParallelism(dataSyncDTO.getReadParallelism());
        int writeParallelism = normalizeParallelism(dataSyncDTO.getWriteParallelism());

        StringBuilder tableList = new StringBuilder();
        JSONObject incrColumn = new JSONObject();
        JSONObject partitionColumn = new JSONObject();
        Map<String, String> tableMapping = new LinkedHashMap<>();
        Map<String, List<Map<String, Object>>> tableHeaderMap = new LinkedHashMap<>();
        IdentifierCaseStrategy namingStrategy = IdentifierCaseStrategy.from(dataSyncDTO.getNamingStrategy());
        boolean dataOnly = "DATA_ONLY".equals(dataSyncDTO.getType());
        boolean overwrite = "FULL_SYNC".equals(dataSyncDTO.getType()) || dataOnly;
        for (DataSyncTableConfigDTO tableConfigDTO : selectedTables) {
            if (!hasText(tableConfigDTO.getSrcTableName())) {
                continue;
            }
            tableList.append(tableConfigDTO.getSrcTableName()).append(",");
            List<Map<String, Object>> fieldMapping = extractFieldMapping(tableConfigDTO.getColumeConfig());
            if (!fieldMapping.isEmpty()) {
                tableHeaderMap.put(tableConfigDTO.getSrcTableName(), fieldMapping);
            }
            // 目标表重命名：仅登记确实发生变化的映射，未配置时沿用源表名；映射值也应用任务级命名策略
            String mappedTableName = namingStrategy.apply(
                hasText(tableConfigDTO.getDesTableName()) ? tableConfigDTO.getDesTableName() : tableConfigDTO.getSrcTableName()
            );
            if (!tableConfigDTO.getSrcTableName().equals(mappedTableName)) {
                tableMapping.put(tableConfigDTO.getSrcTableName(), mappedTableName);
            }
            // OVERWRITE 模式下不使用增量列，避免「增量输入 + OVERWRITE 输出」导致的覆盖丢失
            if (!overwrite) {
                incrColumn.put(tableConfigDTO.getSrcTableName(), tableConfigDTO.getSrcColPks());
            }
            // 每张表可指定读取分区字段，未配置时 StreamJdbcInput 回退单列主键
            String configuredPartitionColumn = extractPartitionColumn(tableConfigDTO.getColumeConfig());
            if (hasText(configuredPartitionColumn)) {
                partitionColumn.put(tableConfigDTO.getSrcTableName(), configuredPartitionColumn);
            }
        }

        List<Map<String, Object>> inputNodes = new ArrayList<>();
        if (isInfluxDbDatasource(source)) {
            // InfluxDB 为非 JDBC 源端：每个 measurement 生成一个 InfluxDBInput 节点，全量读取（不附加默认时间窗口）
            List<Map<String, String>> influxTables = resolveInfluxInputTables(source, selectedTables, srcSchema);
            if (influxTables.isEmpty()) {
                throw new IllegalArgumentException(
                    "未找到可同步的 InfluxDB measurement，请选择表或为数据源配置 Schema（Bucket/Database）"
                );
            }
            for (Map<String, String> tableInfo : influxTables) {
                Map<String, Object> inputNode = new LinkedHashMap<>();
                inputNode.put(".id", RandomUtil.randomString(8));
                inputNode.put(".name", "InfluxDBInput");
                if (source != null) {
                    inputNode.put("sourceId", buildSourceId(source, tableInfo.get("schema")));
                }
                inputNode.put("measurement", tableInfo.get("table"));
                inputNode.put("start", "");
                inputNode.put("allTime", true);
                inputNode.put("batchSize", 1000);
                inputNodes.add(inputNode);
            }
        } else {
            // 生成 JdbcInput 组件
            Map<String, Object> jdbcInput = new LinkedHashMap<>();
            jdbcInput.put(".id", RandomUtil.randomString(8));
            jdbcInput.put(".name", "StreamJdbcInput");
            if (source != null) {
                jdbcInput.put("sourceId", buildSourceId(source, srcSchema));
            }
            // 未选择表时 table 为空，StreamJdbcInput 会自动同步 schema 下的所有表
            jdbcInput.put("schema", srcSchema);
            jdbcInput.put("table", tableList.length() > 0 ? tableList.substring(0, tableList.length() - 1) : "");
            jdbcInput.put("incrColumn", incrColumn);
            if (!partitionColumn.isEmpty()) {
                jdbcInput.put("partitionColumn", partitionColumn);
            }
            jdbcInput.put("maxRowsPerPartition", "10000");
            jdbcInput.put("where", ""); // 假设 DataSyncDTO 有 getWhereClause 方法
            // 源端按主键分区并发读取
            jdbcInput.put("parallelism", readParallelism);
            inputNodes.add(jdbcInput);
        }
        units.addAll(inputNodes);

        // 生成输出组件：JDBC 目标用 StreamJdbcOutput，非 JDBC 目标（如 Elasticsearch）用 ElasticsearchOutput
        boolean jdbcTarget = isJdbcDatasource(target);
        Map<String, Object> outputNode = new LinkedHashMap<>();
        outputNode.put(".id", RandomUtil.randomString(8));
        outputNode.put(".name", jdbcTarget ? "StreamJdbcOutput" : "ElasticsearchOutput");

        if (target != null) {
            Map<String, Object> sourceIdOutput = new LinkedHashMap<>();
            sourceIdOutput.put("url", target.getUrl());
            sourceIdOutput.put("driver", DBUtils.getDriverClassName(target.getUrl()));
            sourceIdOutput.put("username", target.getUsername());
            sourceIdOutput.put("password", target.getPassword());
            sourceIdOutput.put("dbschema", desSchema);
            sourceIdOutput.put("type", target.getType());
            sourceIdOutput.put("version", target.getVersion());
            sourceIdOutput.put("hostname", target.getHostname());
            sourceIdOutput.put("port", target.getPort());
            sourceIdOutput.put("extraParams", target.getExtraParams());
            outputNode.put("sourceId", sourceIdOutput);
        }

        DataSyncTableConfigDTO firstTable = selectedTables.isEmpty() ? null : selectedTables.get(0);
        if (jdbcTarget) {
            outputNode.put("schema", desSchema);
            outputNode.put("table", ""); // 目标表由上游 FlowFile 表名属性决定
            outputNode.put("namingStrategy", namingStrategy.name());
            // 目标端并发写入（仅 JDBC 目标；ElasticsearchOutput 内部状态非线程安全，保持单线程）
            outputNode.put("parallelism", writeParallelism);
            if (!tableMapping.isEmpty()) {
                // 目标表重命名映射：StreamJdbcOutput 按上游表名查表，未命中时沿用原表名
                outputNode.put("tableMapping", tableMapping);
            }
            if (!tableHeaderMap.isEmpty()) {
                // 每张表的字段映射：StreamJdbcOutput 按上游表名取对应映射，未配置时回退同名匹配
                outputNode.put("tableHeaderMap", tableHeaderMap);
            }
            if (overwrite) {
                outputNode.put("model", "overwrite");
            }
            if (dataOnly) {
                // 仅同步数据时不自动建表，目标表必须已存在
                outputNode.put("createIfTableNotExists", false);
            }
        } else {
            // 非 JDBC 目标：显式配置的目标表名作为索引名，缺省回退到上游表名
            outputNode.put(
                "table",
                firstTable == null || firstTable.getDesTableName() == null ? "" : firstTable.getDesTableName()
            );
            outputNode.put("model", overwrite ? "overwrite" : "append");
            if (firstTable != null && firstTable.getSrcColPks() != null && !firstTable.getSrcColPks().isBlank()) {
                outputNode.put("idField", firstTable.getSrcColPks().split(",")[0].trim());
            }
        }
        units.add(outputNode);

        // 生成连接信息：每个输入节点都连接到目标输出节点
        for (Map<String, Object> inputNode : inputNodes) {
            Map<String, Object> connection = new LinkedHashMap<>();
            connection.put("sourceId", inputNode.get(".id"));
            connection.put("sourcePort", 0);
            connection.put("targetId", outputNode.get(".id"));
            connections.add(connection);
        }
        // 生成最终的 JSON 结构
        etlJobJson.put("units", units);
        etlJobJson.put("connections", connections);
        etlJobJson.put("version", "1.0.0");

        return JSONUtil.toJsonStr(etlJobJson);
    }

    /**
     * 构造组件内的数据源连接信息（DAGParser 会把 sourceId 转成组件的 datasource 属性）。
     */
    private static Map<String, Object> buildSourceId(DataSourceDTO source, String schema) {
        Map<String, Object> sourceId = new LinkedHashMap<>();
        sourceId.put("url", source.getUrl());
        sourceId.put("driver", DBUtils.getDriverClassName(source.getUrl()));
        sourceId.put("username", source.getUsername());
        sourceId.put("password", source.getPassword());
        sourceId.put("dbschema", schema);
        sourceId.put("type", source.getType());
        sourceId.put("version", source.getVersion());
        sourceId.put("hostname", source.getHostname());
        sourceId.put("port", source.getPort());
        sourceId.put("extraParams", source.getExtraParams());
        return sourceId;
    }

    /**
     * 解析 InfluxDB 源端要同步的 measurement 列表：优先使用已选择的表，
     * 未选择表时按数据源 Schema（Database）读取全部 measurement。
     */
    private List<Map<String, String>> resolveInfluxInputTables(
        DataSourceDTO source,
        List<DataSyncTableConfigDTO> selectedTables,
        String srcSchema
    ) {
        List<Map<String, String>> result = new ArrayList<>();
        boolean hasSelected = selectedTables.stream().anyMatch(table -> hasText(table.getSrcTableName()));
        if (hasSelected) {
            for (DataSyncTableConfigDTO tableConfigDTO : selectedTables) {
                if (!hasText(tableConfigDTO.getSrcTableName())) {
                    continue;
                }
                Map<String, String> item = new LinkedHashMap<>();
                item.put(
                    "schema",
                    hasText(tableConfigDTO.getSrcSchemaName()) ? tableConfigDTO.getSrcSchemaName() : srcSchema
                );
                item.put("table", tableConfigDTO.getSrcTableName());
                result.add(item);
            }
            return result;
        }
        if (source == null) {
            return result;
        }
        try (DataSourceConnection connection = DataSourceProviderFactory.connect(DataSourceQueryService.toDatasourceInfo(source))) {
            for (TableMeta tableMeta : connection.getTables(srcSchema, null, null)) {
                String tableName = tableMeta.getTable();
                if (!hasText(tableName) || tableName.endsWith("_backup") || tableName.endsWith("_tmp")) {
                    continue;
                }
                Map<String, String> item = new LinkedHashMap<>();
                item.put("schema", hasText(tableMeta.getSchema()) ? tableMeta.getSchema() : srcSchema);
                item.put("table", tableName);
                result.add(item);
            }
        } catch (Exception e) {
            throw new RuntimeException("读取 InfluxDB measurement 列表失败: " + e.getMessage(), e);
        }
        return result;
    }

    private static boolean isInfluxDbDatasource(DataSourceDTO dto) {
        return dto != null && dto.getType() != null && InfluxDbDataSourceProvider.TYPE.equalsIgnoreCase(dto.getType().trim());
    }
}