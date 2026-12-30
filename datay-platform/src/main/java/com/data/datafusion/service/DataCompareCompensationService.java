package com.data.datafusion.service;

import cn.hutool.json.JSONUtil;
import com.alibaba.fastjson2.JSON;
import com.data.datafusion.domain.DataCompareCompensation;
import com.data.datafusion.domain.DataCompareTask;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.DataCompareCompensationRepository;
import com.data.datafusion.repository.DataCompareTaskRepository;
import com.data.datafusion.config.SkipTenantFilter;
import com.data.datafusion.security.SecurityUtils;
import com.data.datafusion.security.TenantContext;
import com.data.datafusion.service.dto.DataCompareCompensationDTO;
import com.data.datafusion.service.dto.DataCompareCompensationPreviewDTO;
import com.data.datafusion.service.dto.DataCompareCompensationRequest;
import com.data.datafusion.service.dto.DataCompareResultDTO;
import com.data.datafusion.service.dto.DataCompareTableDTO;
import com.data.datafusion.service.dto.DataCompareTableResultDTO;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.provider.JdbcDataSourceProvider;
import com.data.file.FileStorageStrategy;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.KeyDmlSqlBuilder;
import com.data.metadata.TableMeta;
import com.data.metadata.TypeConverter;
import com.data.metadata.util.DBUtils;
import com.data.job.DatasourceInfo;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Types;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 数据比对结果补偿服务。
 *
 * <p>按结果文件中的差异行，以一侧为准对另一侧表执行 INSERT / UPDATE / DELETE。
 * 写入值始终在补偿执行时从源表重新读取真实行值，结果文件只用于确定选中的数据范围
 * 与差异字段。SQL 生成复用 datay-core 的方言标识符引用与参数绑定能力。</p>
 */
@Service
public class DataCompareCompensationService {

    private static final Logger LOG = LoggerFactory.getLogger(DataCompareCompensationService.class);

    public static final String DIFF_ONLY_LEFT = "ONLY_LEFT";
    public static final String DIFF_ONLY_RIGHT = "ONLY_RIGHT";
    public static final String DIFF_VALUE_DIFF = "VALUE_DIFF";

    public static final String DIRECTION_LEFT_TO_RIGHT = "LEFT_TO_RIGHT";
    public static final String DIRECTION_RIGHT_TO_LEFT = "RIGHT_TO_LEFT";

    public static final String MODE_ROWS = "ROWS";
    public static final String MODE_ALL = "ALL";

    public static final String ACTION_INSERT = "INSERT";
    public static final String ACTION_UPDATE = "UPDATE";
    public static final String ACTION_DELETE = "DELETE";

    private static final int PREVIEW_STATEMENT_LIMIT = 20;
    private static final int EXECUTE_BATCH_SIZE = 200;
    private static final int MAX_FAILURE_DETAILS = 100;

    private final DataCompareCompensationRepository compensationRepository;
    private final DataCompareResultService resultService;
    private final DataCompareTaskRepository taskRepository;
    private final DataSourceService dataSourceService;
    private final FileStorageStrategy fileStorageStrategy;
    private final ApplicationEventPublisher eventPublisher;

    public DataCompareCompensationService(
        DataCompareCompensationRepository compensationRepository,
        DataCompareResultService resultService,
        DataCompareTaskRepository taskRepository,
        DataSourceService dataSourceService,
        FileStorageStrategy fileStorageStrategy,
        ApplicationEventPublisher eventPublisher
    ) {
        this.compensationRepository = compensationRepository;
        this.resultService = resultService;
        this.taskRepository = taskRepository;
        this.dataSourceService = dataSourceService;
        this.fileStorageStrategy = fileStorageStrategy;
        this.eventPublisher = eventPublisher;
    }

    /**
     * 生成补偿 SQL 预览。全选模式仅生成前若干条示例语句，避免超大响应。
     */
    public DataCompareCompensationPreviewDTO preview(String resultId, DataCompareCompensationRequest request) {
        CompensationContext ctx = prepareContext(resultId, request);
        Set<Long> selectedRowIds = MODE_ROWS.equals(ctx.selectionMode)
            ? new LinkedHashSet<>(normalizeRowIds(ctx.request.getRowIds()))
            : null;
        long totalCount;
        ReadRowsResult readResult;
        if (MODE_ALL.equals(ctx.selectionMode)) {
            totalCount = summaryCount(ctx.tableResult, ctx.diffType);
            readResult = readRows(ctx.tableResult.getResultPath(), ctx.diffType, null, PREVIEW_STATEMENT_LIMIT);
        } else {
            readResult = readRows(ctx.tableResult.getResultPath(), ctx.diffType, selectedRowIds, 0);
            totalCount = readResult.rows.size();
        }
        if (totalCount <= 0) {
            throw new IllegalArgumentException("当前差异分类没有可补偿的数据");
        }

        DataCompareCompensationPreviewDTO preview = new DataCompareCompensationPreviewDTO();
        preview.setAction(ctx.action);
        preview.setDiffType(ctx.diffType);
        preview.setDirection(ctx.direction);
        preview.setSelectionMode(ctx.selectionMode);
        preview.setSourceSide(ctx.sourceSideName());
        preview.setTargetSide(ctx.targetSideName());
        preview.setSourceDataSourceName(ctx.source.dataSource.getName());
        preview.setTargetDataSourceName(ctx.target.dataSource.getName());
        preview.setSourceSchema(ctx.source.schema);
        preview.setSourceTable(ctx.source.table);
        preview.setTargetSchema(ctx.target.schema);
        preview.setTargetTable(ctx.target.table);
        preview.setTotalCount(totalCount);

        List<String> warnings = new ArrayList<>();
        if (ACTION_DELETE.equals(ctx.action)) {
            warnings.add("当前操作将从" + ctx.targetSideName() + "目标表删除 " + totalCount + " 条数据，请确认补偿方向与数据范围。");
        }

        SideSession targetSession = openSession(ctx.target);
        SideSession sourceSession = null;
        try {
            if (!ACTION_DELETE.equals(ctx.action)) {
                sourceSession = openSession(ctx.source);
            }
            InsertPlan insertPlan = null;
            if (ACTION_INSERT.equals(ctx.action)) {
                insertPlan = analyzeInsertPlan(sourceSession.meta, targetSession.meta);
                warnings.addAll(insertPlan.warnings);
                if (!insertPlan.fatalWarnings.isEmpty()) {
                    warnings.addAll(insertPlan.fatalWarnings);
                    preview.setStatements(new ArrayList<>());
                    preview.setWarnings(dedupe(warnings));
                    return preview;
                }
            }

            List<Map<String, Object>> statements = new ArrayList<>();
            int sampleCount = 0;
            for (CsvRow row : readResult.rows) {
                if (statements.size() >= PREVIEW_STATEMENT_LIMIT) {
                    break;
                }
                sampleCount++;
                try {
                    Map<String, Object> statement = buildPreviewStatement(
                        ctx,
                        row,
                        targetSession,
                        sourceSession,
                        insertPlan
                    );
                    if (statement != null) {
                        statements.add(statement);
                    }
                } catch (Exception e) {
                    warnings.add("第 " + row.rowId + " 行无法生成示例 SQL: " + rootMessage(e));
                }
            }
            boolean moreRows = totalCount > sampleCount;
            preview.setStatements(statements);
            preview.setTruncatedStatements(moreRows);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("生成补偿预览失败: " + rootMessage(e), e);
        } finally {
            closeQuietly(sourceSession);
            closeQuietly(targetSession);
        }
        preview.setWarnings(dedupe(warnings));
        return preview;
    }

    /**
     * 创建补偿执行记录并异步执行。
     */
    public DataCompareCompensationDTO execute(String resultId, DataCompareCompensationRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("补偿请求不能为空");
        }
        if (request.getRequestId() != null && !request.getRequestId().isBlank()) {
            Optional<DataCompareCompensation> existing = compensationRepository.findFirstByRequestId(request.getRequestId().trim());
            if (existing.isPresent()) {
                if (!Objects.equals(existing.get().getResultId(), resultId)) {
                    throw new IllegalArgumentException("requestId 已被其他补偿请求使用");
                }
                return toDto(existing.get());
            }
        }

        CompensationContext ctx = prepareContext(resultId, request);
        Set<Long> selectedRowIds = MODE_ROWS.equals(ctx.selectionMode)
            ? new LinkedHashSet<>(normalizeRowIds(ctx.request.getRowIds()))
            : null;
        long totalCount;
        if (MODE_ALL.equals(ctx.selectionMode)) {
            totalCount = summaryCount(ctx.tableResult, ctx.diffType);
        } else {
            ReadRowsResult readResult = readRows(ctx.tableResult.getResultPath(), ctx.diffType, selectedRowIds, 0);
            totalCount = readResult.rows.size();
        }
        if (totalCount <= 0) {
            throw new IllegalArgumentException("当前差异分类没有可补偿的数据");
        }
        request.setTableIndex(ctx.tableIndex);
        request.setDiffType(ctx.diffType);
        request.setDirection(ctx.direction);
        request.setSelectionMode(ctx.selectionMode);
        request.setRowIds(selectedRowIds == null ? new ArrayList<>() : new ArrayList<>(selectedRowIds));

        DataCompareCompensation record = new DataCompareCompensation();
        record.setResultId(resultId);
        record.setTaskId(ctx.result.getTaskId());
        record.setTableIndex(ctx.tableIndex);
        record.setLeftTable(ctx.taskTable.getLeftTable());
        record.setRightTable(ctx.taskTable.getRightTable());
        record.setDiffType(ctx.diffType);
        record.setDirection(ctx.direction);
        record.setAction(ctx.action);
        record.setSelectionMode(ctx.selectionMode);
        record.setRequestId(trimToNull(request.getRequestId()));
        record.setRequestPayload(JSONUtil.toJsonStr(request));
        record.setStatus(DataCompareCompensation.STATUS_PENDING);
        record.setTotalCount(totalCount);
        record.setSuccessCount(0L);
        record.setSkippedCount(0L);
        record.setFailedCount(0L);
        record.setOperator(SecurityUtils.getCurrentUserLogin().orElse(null));
        record.setCreateTime(ZonedDateTime.now());
        String tenantId = SecurityUtils.getCurrentTenantIdString().orElse(ctx.result.getTenantId());
        record.setTenantId(tenantId);
        record = compensationRepository.saveAndFlush(record);

        String tenantCode = SecurityUtils.getCurrentTenantCode().orElse(null);
        eventPublisher.publishEvent(new DataCompareCompensationStartedEvent(record.getId(), record.getTenantId(), tenantCode));
        return toDto(record);
    }

    @Transactional(readOnly = true)
    public DataCompareCompensationDTO get(String resultId, String compensationId) {
        DataCompareCompensation record = compensationRepository
            .findById(compensationId)
            .orElseThrow(() -> new IllegalArgumentException("补偿执行记录不存在: " + compensationId));
        if (!Objects.equals(record.getResultId(), resultId)) {
            throw new IllegalArgumentException("补偿执行记录与比对结果不匹配");
        }
        return toDto(record);
    }

    /**
     * 异步执行入口，由 Spring 事件监听器调用。
     */
    @SkipTenantFilter
    public void processAsync(String recordId, String tenantId, String tenantCode) {
        Long previousTenantId = TenantContext.getTenantId();
        String previousTenantCode = TenantContext.getTenantCode();
        try {
            if (tenantId != null && !tenantId.isBlank()) {
                try {
                    TenantContext.setTenantId(Long.valueOf(tenantId));
                } catch (NumberFormatException ignored) {
                    // 租户 ID 不是数字时不设置，保持当前上下文。
                }
            }
            if (tenantCode != null && !tenantCode.isBlank()) {
                // 文件存储按租户编码生成 tenants/{code} 前缀，异步线程必须补齐编码。
                TenantContext.setTenantCode(tenantCode);
            }
            processRecord(recordId);
        } catch (Exception e) {
            LOG.error("数据比对补偿执行异常: recordId={}", recordId, e);
            try {
                DataCompareCompensation record = compensationRepository.findById(recordId).orElse(null);
                if (record != null) {
                    record.setStatus(DataCompareCompensation.STATUS_FAILED);
                    record.setMessage("执行异常: " + rootMessage(e));
                    record.setEndTime(ZonedDateTime.now());
                    compensationRepository.save(record);
                }
            } catch (Exception updateError) {
                LOG.error("更新补偿执行失败状态异常: recordId={}", recordId, updateError);
            }
        } finally {
            if (previousTenantId != null) {
                TenantContext.setTenantId(previousTenantId);
            } else {
                TenantContext.clear();
            }
            if (previousTenantCode != null) {
                TenantContext.setTenantCode(previousTenantCode);
            }
        }
    }

    private void processRecord(String recordId) {
        DataCompareCompensation record = compensationRepository
            .findById(recordId)
            .orElseThrow(() -> new IllegalArgumentException("补偿执行记录不存在: " + recordId));
        record.setStatus(DataCompareCompensation.STATUS_RUNNING);
        record.setStartTime(ZonedDateTime.now());
        record.setMessage("正在执行补偿...");
        record = compensationRepository.save(record);

        ExecutionProgress progress = new ExecutionProgress();
        RowProcessor processor = null;
        try {
            DataCompareCompensationRequest request = JSONUtil.toBean(record.getRequestPayload(), DataCompareCompensationRequest.class);
            CompensationContext ctx = prepareContext(record.getResultId(), request);
            Set<Long> selectedRowIds = MODE_ROWS.equals(ctx.selectionMode)
                ? new LinkedHashSet<>(normalizeRowIds(request.getRowIds()))
                : null;
            long maxSelectedRowId = selectedRowIds == null ? 0 : selectedRowIds.stream().mapToLong(Long::longValue).max().orElse(0);
            Set<Long> foundRowIds = new HashSet<>();

            processor = new RowProcessor(ctx);
            int sinceCommit = 0;
            try (InputStream inputStream = fileStorageStrategy.download(ctx.tableResult.getResultPath());
                BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
                String headerLine = reader.readLine();
                if (headerLine == null) {
                    throw new IllegalStateException("差异结果文件为空");
                }
                CsvHeader header = new CsvHeader(DataCompareResultService.parseCsvLine(headerLine));
                String line;
                long rowId = 0;
                while ((line = reader.readLine()) != null) {
                    rowId++;
                    if (selectedRowIds != null && !selectedRowIds.contains(rowId)) {
                        if (rowId >= maxSelectedRowId) {
                            break;
                        }
                        continue;
                    }
                    List<String> values = DataCompareResultService.parseCsvLine(line);
                    String rowDiffType = header.value(values, "diff_type");
                    if (!ctx.diffType.equalsIgnoreCase(rowDiffType)) {
                        if (selectedRowIds != null && rowId >= maxSelectedRowId) {
                            break;
                        }
                        continue;
                    }
                    foundRowIds.add(rowId);
                    CsvRow row = new CsvRow(rowId, header, values);
                    try {
                        RowOutcome outcome = processor.process(row);
                        if (outcome == RowOutcome.SUCCESS) {
                            progress.successCount++;
                        } else if (outcome == RowOutcome.SKIPPED) {
                            progress.skippedCount++;
                        }
                    } catch (Exception rowError) {
                        progress.failedCount++;
                        addFailure(progress.failures, row, rootMessage(rowError));
                    }
                    sinceCommit++;
                    if (processor.pendingCount() >= EXECUTE_BATCH_SIZE || sinceCommit >= EXECUTE_BATCH_SIZE) {
                        flushProcessor(processor, progress);
                        processor.commit();
                        sinceCommit = 0;
                        applyCounts(record, progress);
                        record = compensationRepository.save(record);
                    }
                    if (selectedRowIds != null && rowId >= maxSelectedRowId) {
                        break;
                    }
                }
                flushProcessor(processor, progress);
                processor.commit();
            }

            if (selectedRowIds != null) {
                List<Long> missing = selectedRowIds.stream().filter(id -> !foundRowIds.contains(id)).sorted().toList();
                for (Long missingId : missing) {
                    progress.failedCount++;
                    Map<String, Object> failure = new LinkedHashMap<>();
                    failure.put("rowId", missingId);
                    failure.put("message", "选中数据在结果文件中不存在或不属于当前差异分类");
                    if (progress.failures.size() < MAX_FAILURE_DETAILS) {
                        progress.failures.add(failure);
                    }
                }
            }
        } catch (Exception fatal) {
            LOG.error("数据比对补偿执行中断: recordId={}", recordId, fatal);
            processorRollbackQuietly(processor);
            long remaining = Math.max(
                0,
                safeLong(record.getTotalCount()) - progress.successCount - progress.skippedCount - progress.failedCount
            );
            progress.failedCount += remaining;
            Map<String, Object> failure = new LinkedHashMap<>();
            failure.put("rowId", "-");
            failure.put("message", "执行中断: " + rootMessage(fatal));
            if (progress.failures.size() < MAX_FAILURE_DETAILS) {
                progress.failures.add(failure);
            }
            record.setMessage("执行中断: " + rootMessage(fatal));
        } finally {
            closeQuietly(processor);
        }

        long actualTotal = progress.successCount + progress.skippedCount + progress.failedCount;
        record.setTotalCount(actualTotal > 0 ? actualTotal : safeLong(record.getTotalCount()));
        applyCounts(record, progress);
        record.setEndTime(ZonedDateTime.now());
        record.setFailureDetail(progress.failures.isEmpty() ? null : JSON.toJSONString(progress.failures));
        if (progress.failedCount > 0 && (progress.successCount + progress.skippedCount) > 0) {
            record.setStatus(DataCompareCompensation.STATUS_PARTIAL_SUCCESS);
            if (record.getMessage() == null || "正在执行补偿...".equals(record.getMessage())) {
                record.setMessage(
                    "补偿部分成功：成功 " +
                    progress.successCount +
                    " 条，跳过 " +
                    progress.skippedCount +
                    " 条，失败 " +
                    progress.failedCount +
                    " 条"
                );
            }
        } else if (progress.failedCount > 0) {
            record.setStatus(DataCompareCompensation.STATUS_FAILED);
            if (record.getMessage() == null || "正在执行补偿...".equals(record.getMessage())) {
                record.setMessage("补偿失败：失败 " + progress.failedCount + " 条");
            }
        } else {
            record.setStatus(DataCompareCompensation.STATUS_SUCCESS);
            record.setMessage("补偿完成：成功 " + progress.successCount + " 条，跳过 " + progress.skippedCount + " 条");
        }
        compensationRepository.save(record);
    }

    private void flushProcessor(RowProcessor processor, ExecutionProgress progress) {
        for (WriteResult result : processor.flush()) {
            if (result.outcome() == RowOutcome.SUCCESS) {
                progress.successCount++;
            } else if (result.outcome() == RowOutcome.SKIPPED) {
                progress.skippedCount++;
            } else {
                progress.failedCount++;
                addFailure(progress.failures, result.row(), result.message());
            }
        }
    }

    private void applyCounts(DataCompareCompensation record, ExecutionProgress progress) {
        record.setSuccessCount(progress.successCount);
        record.setSkippedCount(progress.skippedCount);
        record.setFailedCount(progress.failedCount);
    }

    private CompensationContext prepareContext(String resultId, DataCompareCompensationRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("补偿请求不能为空");
        }
        String diffType = normalizeDiffType(request.getDiffType());
        String direction = normalizeDirection(request.getDirection());
        String selectionMode = normalizeSelectionMode(request.getSelectionMode());
        int tableIndex = request.getTableIndex() == null ? 0 : Math.max(0, request.getTableIndex());

        DataCompareResultDTO result = resultService
            .findByJobInstanceId(resultId)
            .orElseThrow(() -> new IllegalArgumentException("数据比对结果不存在: " + resultId));
        if (!TaskConstants.TASK_STATUS_SUCCESSFUL.equals(result.getStatus())) {
            throw new IllegalArgumentException("仅成功执行的比对结果支持数据补偿");
        }
        if (Boolean.FALSE.equals(result.getCompareDetail())) {
            throw new IllegalArgumentException("仅比对明细模式支持数据补偿");
        }
        if (result.getTaskId() == null || result.getTaskId().isBlank()) {
            throw new IllegalArgumentException("比对结果缺少任务信息");
        }
        DataCompareTableResultDTO tableResult = findTableResult(result, tableIndex);
        if (tableResult.getResultPath() == null || tableResult.getResultPath().isBlank()) {
            throw new IllegalArgumentException("当前表没有差异明细文件");
        }
        String format = tableResult.getResultFormat() == null ? result.getResultFormat() : tableResult.getResultFormat();
        if (format != null && !"CSV".equalsIgnoreCase(format)) {
            throw new IllegalArgumentException("仅 CSV 格式的差异结果支持数据补偿");
        }

        DataCompareTask task = taskRepository
            .findById(result.getTaskId())
            .orElseThrow(() -> new IllegalArgumentException("比对任务不存在: " + result.getTaskId()));
        List<DataCompareTableDTO> taskTables = resolveTables(task);
        if (taskTables.isEmpty() || tableIndex >= taskTables.size()) {
            throw new IllegalArgumentException("当前表序号对应的比对配置不存在: " + tableIndex);
        }
        DataCompareTableDTO taskTable = taskTables.get(tableIndex);
        List<String> keyColumns = parseColumns(taskTable.getKeyColumns());
        if (keyColumns.isEmpty()) {
            throw new IllegalArgumentException("比对任务主键字段不能为空");
        }

        DataSourceDTO leftDataSource = requireJdbcDataSource(task.getLeftDataSourceId());
        DataSourceDTO rightDataSource = requireJdbcDataSource(task.getRightDataSourceId());
        String leftSchema = effectiveSchema(task.getLeftSchema(), leftDataSource);
        String rightSchema = effectiveSchema(task.getRightSchema(), rightDataSource);
        Side left = new Side("LEFT", leftDataSource, leftSchema, taskTable.getLeftTable());
        Side right = new Side("RIGHT", rightDataSource, rightSchema, taskTable.getRightTable());
        boolean leftToRight = DIRECTION_LEFT_TO_RIGHT.equals(direction);
        Side source = leftToRight ? left : right;
        Side target = leftToRight ? right : left;
        String action = resolveAction(diffType, leftToRight);

        CompensationContext ctx = new CompensationContext();
        ctx.result = result;
        ctx.task = task;
        ctx.tableResult = tableResult;
        ctx.taskTable = taskTable;
        ctx.tableIndex = tableIndex;
        ctx.keyColumns = keyColumns;
        ctx.request = request;
        ctx.diffType = diffType;
        ctx.direction = direction;
        ctx.selectionMode = selectionMode;
        ctx.action = action;
        ctx.left = left;
        ctx.right = right;
        ctx.source = source;
        ctx.target = target;
        ctx.trimWhitespace = Boolean.TRUE.equals(task.getTrimWhitespace());
        ctx.ignoreCase = Boolean.TRUE.equals(task.getIgnoreCase());
        return ctx;
    }

    private DataCompareTableResultDTO findTableResult(DataCompareResultDTO result, int tableIndex) {
        if (result.getTables() == null || result.getTables().isEmpty()) {
            throw new IllegalArgumentException("当前结果不包含表比对结果");
        }
        return result
            .getTables()
            .stream()
            .filter(table -> Objects.equals(table.getIndex(), tableIndex))
            .findFirst()
            .orElseGet(() -> {
                if (tableIndex >= result.getTables().size()) {
                    throw new IllegalArgumentException("表序号不存在: " + tableIndex);
                }
                return result.getTables().get(tableIndex);
            });
    }

    private static String resolveAction(String diffType, boolean leftToRight) {
        if (DIFF_VALUE_DIFF.equals(diffType)) {
            return ACTION_UPDATE;
        }
        if (DIFF_ONLY_LEFT.equals(diffType)) {
            return leftToRight ? ACTION_INSERT : ACTION_DELETE;
        }
        return leftToRight ? ACTION_DELETE : ACTION_INSERT;
    }

    private long summaryCount(DataCompareTableResultDTO table, String diffType) {
        Long value;
        if (DIFF_ONLY_LEFT.equals(diffType)) {
            value = table.getOnlyLeftCount();
        } else if (DIFF_ONLY_RIGHT.equals(diffType)) {
            value = table.getOnlyRightCount();
        } else {
            value = table.getValueDiffCount();
        }
        return value == null ? 0 : value;
    }

    private Map<String, Object> buildPreviewStatement(
        CompensationContext ctx,
        CsvRow row,
        SideSession targetSession,
        SideSession sourceSession,
        InsertPlan insertPlan
    ) throws Exception {
        String targetDbType = ctx.target.dataSource.getType();
        String sourceDbType = ctx.source.dataSource.getType();
        List<String> keyValues = extractKeyValues(ctx, row);

        if (ACTION_DELETE.equals(ctx.action)) {
            List<ColumnMeta> targetKeys = resolveColumns(targetSession.meta, ctx.keyColumns, "目标表");
            String sql = KeyDmlSqlBuilder.delete(
                targetDbType,
                targetSession.meta,
                targetKeys,
                ctx.trimWhitespace,
                ctx.ignoreCase
            );
            List<Map<String, Object>> params = new ArrayList<>();
            for (int i = 0; i < targetKeys.size(); i++) {
                Object value = keyBindValue(targetKeys.get(i), keyValues.get(i), ctx);
                params.add(param(targetKeys.get(i), value));
            }
            return statement(sql, params, row.rowId);
        }

        List<ColumnMeta> sourceKeys = resolveColumns(sourceSession.meta, ctx.keyColumns, "源表");
        List<ColumnMeta> targetKeys = resolveColumns(targetSession.meta, ctx.keyColumns, "目标表");

        if (ACTION_INSERT.equals(ctx.action)) {
            List<Object> sourceValues = querySingleRow(
                sourceSession.connection,
                sourceDbType,
                sourceSession.meta,
                insertPlan.sourceColumns,
                sourceKeys,
                keyValues,
                ctx
            );
            if (sourceValues == null) {
                throw new IllegalArgumentException("源表未找到对应主键的数据");
            }
            String sql = KeyDmlSqlBuilder.insert(targetDbType, targetSession.meta, insertPlan.targetColumns);
            List<Map<String, Object>> params = new ArrayList<>();
            for (int i = 0; i < insertPlan.targetColumns.size(); i++) {
                Object value = normalizeFromSource(
                    sourceDbType,
                    insertPlan.sourceColumns.get(i),
                    sourceValues.get(i)
                );
                params.add(param(insertPlan.targetColumns.get(i), value));
            }
            return statement(sql, params, row.rowId);
        }

        List<String> diffFields = diffFields(row);
        if (diffFields.isEmpty()) {
            throw new IllegalArgumentException("未识别到内容差异字段");
        }
        List<ColumnMeta> targetUpdateColumns = new ArrayList<>();
        List<ColumnMeta> sourceUpdateColumns = new ArrayList<>();
        for (String field : diffFields) {
            targetUpdateColumns.add(requireColumn(targetSession.meta, field, "目标表"));
            sourceUpdateColumns.add(requireColumn(sourceSession.meta, field, "源表"));
        }
        List<Object> sourceValues = querySingleRow(
            sourceSession.connection,
            sourceDbType,
            sourceSession.meta,
            sourceUpdateColumns,
            sourceKeys,
            keyValues,
            ctx
        );
        if (sourceValues == null) {
            throw new IllegalArgumentException("源表未找到对应主键的数据");
        }
        String sql = KeyDmlSqlBuilder.update(
            targetDbType,
            targetSession.meta,
            targetUpdateColumns,
            targetKeys,
            ctx.trimWhitespace,
            ctx.ignoreCase
        );
        List<Map<String, Object>> params = new ArrayList<>();
        for (int i = 0; i < targetUpdateColumns.size(); i++) {
            Object value = normalizeFromSource(sourceDbType, sourceUpdateColumns.get(i), sourceValues.get(i));
            params.add(param(targetUpdateColumns.get(i), value));
        }
        for (int i = 0; i < targetKeys.size(); i++) {
            params.add(param(targetKeys.get(i), keyBindValue(targetKeys.get(i), keyValues.get(i), ctx)));
        }
        return statement(sql, params, row.rowId);
    }

    private Map<String, Object> statement(String sql, List<Map<String, Object>> params, long rowId) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("rowId", rowId);
        item.put("sql", sql);
        item.put("parameters", params);
        return item;
    }

    private Map<String, Object> param(ColumnMeta column, Object value) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", column.getName());
        item.put("type", column.getType());
        item.put("value", value);
        return item;
    }

    /**
     * 读取源/目标表字段值，并按数据源方言归一化驱动私有对象（如 Oracle 的 oracle.sql.TIMESTAMP/CLOB）。
     */
    private Object readColumnValue(ResultSet rs, int index, ColumnMeta column, String dbType) throws SQLException {
        DataSourceProvider provider = DataSourceProviderFactory.provider(dbType);
        if (provider instanceof JdbcDataSourceProvider jdbcProvider) {
            java.sql.ResultSetMetaData rsMeta = rs.getMetaData();
            int sqlType = rsMeta.getColumnType(index);
            if (sqlType == Types.TIME || sqlType == Types.TIME_WITH_TIMEZONE) {
                // java.sql.Time 只有毫秒且按驱动默认时区换算，会丢失纳秒并偏移墙上时间；
                // 优先按 JDBC 4.2 读取 java.time 类型，再回退到 Provider 默认读取。
                try {
                    Object temporal = sqlType == Types.TIME_WITH_TIMEZONE
                        ? rs.getObject(index, java.time.OffsetTime.class)
                        : rs.getObject(index, java.time.LocalTime.class);
                    if (temporal != null) {
                        return temporal;
                    }
                } catch (SQLException | AbstractMethodError | UnsupportedOperationException ignored) {
                    // 旧驱动不支持 java.time，回退默认读取
                }
            }
            Object value = jdbcProvider.readQueryValue(rs, index, sqlType, rsMeta.getColumnTypeName(index));
            return jdbcProvider.normalizeReadValue(column, value);
        }
        return rs.getObject(index);
    }

    private List<Object> querySingleRow(
        Connection connection,
        String dbType,
        TableMeta meta,
        List<ColumnMeta> columns,
        List<ColumnMeta> keyColumns,
        List<String> keyValues,
        CompensationContext ctx
    ) throws SQLException {
        if (columns.isEmpty()) {
            return Collections.emptyList();
        }
        String sql = selectSql(dbType, meta, columns, keyColumns, ctx.trimWhitespace, ctx.ignoreCase);
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setMaxRows(2);
            bindKeyParameters(ps, 1, keyColumns, keyValues, dbType, ctx);
            List<List<Object>> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Object> values = new ArrayList<>();
                    for (int i = 0; i < columns.size(); i++) {
                        values.add(readColumnValue(rs, i + 1, columns.get(i), dbType));
                    }
                    rows.add(values);
                }
            }
            if (rows.isEmpty()) {
                return null;
            }
            if (rows.size() > 1) {
                throw new IllegalArgumentException("按主键匹配到多行数据，无法安全补偿");
            }
            return rows.get(0);
        }
    }

    private String selectSql(
        String dbType,
        TableMeta meta,
        List<ColumnMeta> columns,
        List<ColumnMeta> keyColumns,
        boolean trimWhitespace,
        boolean ignoreCase
    ) {
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(KeyDmlSqlBuilder.quoteIdentifier(dbType, columns.get(i).getName()));
        }
        sql.append(" FROM ").append(KeyDmlSqlBuilder.qualifiedTableName(dbType, meta));
        sql.append(" WHERE ").append(KeyDmlSqlBuilder.whereClause(dbType, keyColumns, trimWhitespace, ignoreCase));
        return sql.toString();
    }

    private InsertPlan analyzeInsertPlan(TableMeta sourceMeta, TableMeta targetMeta) {
        InsertPlan plan = new InsertPlan();
        Map<String, ColumnMeta> sourceByName = columnMap(sourceMeta);
        for (ColumnMeta targetColumn : targetMeta.columns()) {
            ColumnMeta sourceColumn = getColumn(sourceByName, targetColumn.getName());
            if (sourceColumn != null) {
                plan.targetColumns.add(targetColumn);
                plan.sourceColumns.add(sourceColumn);
                continue;
            }
            boolean optional =
                targetColumn.isNullable() ||
                targetColumn.isAutoIncrement() ||
                notBlank(targetColumn.getDefaultValue()) ||
                notBlank(targetColumn.getDefaultDefinition());
            if (optional) {
                plan.warnings.add("目标表字段 " + targetColumn.getName() + " 在源表中不存在，将使用目标表默认值或 NULL");
            } else {
                plan.fatalWarnings.add(
                    "目标表字段 " + targetColumn.getName() + " 非空且无默认值，源表中也不存在，无法自动插入"
                );
            }
        }
        if (plan.targetColumns.isEmpty()) {
            plan.fatalWarnings.add("源表与目标表没有可映射的字段，无法插入");
        }
        return plan;
    }

    private List<String> extractKeyValues(CompensationContext ctx, CsvRow row) {
        List<String> values = new ArrayList<>();
        for (String keyColumn : ctx.keyColumns) {
            String value = row.value("key__" + keyColumn);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("主键字段为空，无法安全定位数据: " + keyColumn);
            }
            values.add(ctx.trimWhitespace ? value.trim() : value);
        }
        return values;
    }

    private List<String> diffFields(CsvRow row) {
        List<String> result = new ArrayList<>();
        for (String column : row.header.names) {
            if (column.startsWith("left__")) {
                String field = column.substring(6);
                String rightColumn = "right__" + field;
                if (!Objects.equals(row.value(column), row.value(rightColumn))) {
                    result.add(field);
                }
            }
        }
        return result;
    }

    private Map<String, String> keyMapForFailure(CompensationContext ctx, CsvRow row) {
        Map<String, String> keys = new LinkedHashMap<>();
        for (String keyColumn : ctx.keyColumns) {
            keys.put(keyColumn, row.value("key__" + keyColumn));
        }
        return keys;
    }

    private void addFailure(List<Map<String, Object>> failures, CsvRow row, String message) {
        if (failures.size() >= MAX_FAILURE_DETAILS) {
            return;
        }
        Map<String, Object> failure = new LinkedHashMap<>();
        failure.put("rowId", row.rowId);
        failure.put("keys", row.keyValuesForDisplay());
        failure.put("message", message);
        failures.add(failure);
    }

    private void bindKeyParameters(
        PreparedStatement ps,
        int startIndex,
        List<ColumnMeta> keyColumns,
        List<String> keyValues,
        String dbType,
        CompensationContext ctx
    ) throws SQLException {
        for (int i = 0; i < keyColumns.size(); i++) {
            ColumnMeta column = keyColumns.get(i);
            int idx = startIndex + i;
            if (ctx.trimWhitespace || ctx.ignoreCase) {
                ps.setString(idx, keyValues.get(i));
            } else {
                Object value = parseCsvValue(column, keyValues.get(i));
                DatabaseConverter.bindParameter(dbType, ps, idx, column, value);
            }
        }
    }

    private Object keyBindValue(ColumnMeta column, String keyValue, CompensationContext ctx) {
        if (ctx.trimWhitespace || ctx.ignoreCase) {
            return keyValue;
        }
        return parseCsvValue(column, keyValue);
    }

    private Object parseCsvValue(ColumnMeta column, String text) {
        if (text == null) {
            return null;
        }
        String type = column.getType() == null ? "" : column.getType().toUpperCase(Locale.ROOT).trim();
        String base = type.contains("(") ? type.substring(0, type.indexOf('(')).trim() : type;
        try {
            if (
                base.equals("INT") ||
                base.equals("INTEGER") ||
                base.equals("BIGINT") ||
                base.equals("SMALLINT") ||
                base.equals("TINYINT") ||
                base.equals("MEDIUMINT")
            ) {
                return Long.parseLong(text);
            }
            if (
                base.equals("DECIMAL") ||
                base.equals("NUMERIC") ||
                base.equals("NUMBER") ||
                base.equals("FLOAT") ||
                base.equals("DOUBLE") ||
                base.equals("REAL")
            ) {
                return new BigDecimal(text);
            }
            if (base.equals("BOOLEAN") || base.equals("BOOL")) {
                if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
                    return Boolean.TRUE;
                }
                if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
                    return Boolean.FALSE;
                }
            }
            return DBUtils.normalizeParameter(column.getType(), text);
        } catch (Exception e) {
            throw new IllegalArgumentException("主键值类型转换失败: " + column.getName() + "=" + text);
        }
    }

    private Object normalizeFromSource(String sourceDbType, ColumnMeta sourceColumn, Object rawValue) {
        TypeConverter converter = DatabaseConverter.getConverter(sourceDbType);
        if (converter == null || sourceColumn == null) {
            return rawValue;
        }
        return converter.normalizeSourceValue(sourceColumn, rawValue);
    }

    private boolean valuesEqual(List<Object> left, List<Object> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            if (!valueEqual(left.get(i), right.get(i))) {
                return false;
            }
        }
        return true;
    }

    private boolean valueEqual(Object a, Object b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        if (a instanceof Number && b instanceof Number) {
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
        }
        if (a instanceof byte[] && b instanceof byte[]) {
            return java.util.Arrays.equals((byte[]) a, (byte[]) b);
        }
        if ((a instanceof java.util.Date || a instanceof java.time.temporal.Temporal) ||
            (b instanceof java.util.Date || b instanceof java.time.temporal.Temporal)) {
            return Objects.equals(a.toString(), b.toString());
        }
        return Objects.equals(a, b);
    }

    private ReadRowsResult readRows(String path, String diffType, Set<Long> selectedRowIds, int limit) {
        if (selectedRowIds != null && selectedRowIds.isEmpty()) {
            throw new IllegalArgumentException("请至少选择一条差异数据");
        }
        Set<Long> found = new HashSet<>();
        long maxSelected = selectedRowIds == null ? 0 : selectedRowIds.stream().mapToLong(Long::longValue).max().orElse(0);
        List<CsvRow> rows = new ArrayList<>();
        try (InputStream inputStream = fileStorageStrategy.download(path);
            BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            String headerLine = reader.readLine();
            if (headerLine == null) {
                throw new IllegalArgumentException("差异结果文件为空");
            }
            CsvHeader header = new CsvHeader(DataCompareResultService.parseCsvLine(headerLine));
            if (header.indexOf("diff_type") < 0) {
                throw new IllegalArgumentException("差异结果文件缺少 diff_type 列");
            }
            String line;
            long rowId = 0;
            while ((line = reader.readLine()) != null) {
                rowId++;
                if (selectedRowIds != null && !selectedRowIds.contains(rowId)) {
                    if (rowId >= maxSelected) {
                        break;
                    }
                    continue;
                }
                List<String> values = DataCompareResultService.parseCsvLine(line);
                String rowDiffType = header.value(values, "diff_type");
                if (!diffType.equalsIgnoreCase(rowDiffType)) {
                    if (selectedRowIds != null && rowId >= maxSelected) {
                        break;
                    }
                    continue;
                }
                if (selectedRowIds != null) {
                    found.add(rowId);
                    rows.add(new CsvRow(rowId, header, values));
                } else if (limit <= 0 || rows.size() < limit) {
                    rows.add(new CsvRow(rowId, header, values));
                    if (limit > 0 && rows.size() >= limit) {
                        break;
                    }
                }
                if (selectedRowIds != null && rowId >= maxSelected) {
                    break;
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("读取差异结果文件失败: " + rootMessage(e), e);
        }
        if (selectedRowIds != null) {
            List<Long> missing = selectedRowIds.stream().filter(id -> !found.contains(id)).sorted().toList();
            if (!missing.isEmpty()) {
                throw new IllegalArgumentException("选中数据不存在或不属于当前差异分类: rowId=" + missing.get(0));
            }
        }
        return new ReadRowsResult(rows);
    }

    private List<Long> normalizeRowIds(List<Long> rowIds) {
        if (rowIds == null || rowIds.isEmpty()) {
            throw new IllegalArgumentException("请至少选择一条差异数据");
        }
        LinkedHashSet<Long> set = new LinkedHashSet<>();
        for (Long rowId : rowIds) {
            if (rowId == null || rowId <= 0) {
                throw new IllegalArgumentException("选中数据行号不合法");
            }
            set.add(rowId);
        }
        if (set.size() > 5000) {
            throw new IllegalArgumentException("单次最多选择 5000 条差异数据");
        }
        return set.stream().sorted().toList();
    }

    private static String normalizeDiffType(String diffType) {
        if (diffType == null || diffType.isBlank()) {
            throw new IllegalArgumentException("差异类型不能为空");
        }
        String normalized = diffType.trim().toUpperCase(Locale.ROOT);
        if (!DIFF_ONLY_LEFT.equals(normalized) && !DIFF_ONLY_RIGHT.equals(normalized) && !DIFF_VALUE_DIFF.equals(normalized)) {
            throw new IllegalArgumentException("不支持的差异类型: " + diffType);
        }
        return normalized;
    }

    private static String normalizeDirection(String direction) {
        if (direction == null || direction.isBlank()) {
            return DIRECTION_LEFT_TO_RIGHT;
        }
        String normalized = direction.trim().toUpperCase(Locale.ROOT);
        if (!DIRECTION_LEFT_TO_RIGHT.equals(normalized) && !DIRECTION_RIGHT_TO_LEFT.equals(normalized)) {
            throw new IllegalArgumentException("不支持的补偿方向: " + direction);
        }
        return normalized;
    }

    private static String normalizeSelectionMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return MODE_ROWS;
        }
        String normalized = mode.trim().toUpperCase(Locale.ROOT);
        if (!MODE_ROWS.equals(normalized) && !MODE_ALL.equals(normalized)) {
            throw new IllegalArgumentException("不支持的补偿选择模式: " + mode);
        }
        return normalized;
    }

    private DataSourceDTO requireJdbcDataSource(String id) {
        DataSourceDTO dataSource = dataSourceService
            .findOne(id)
            .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + id));
        if (dataSource.getType() != null && !dataSource.getType().isBlank()) {
            try {
                if (!(com.data.datasource.DataSourceProviderFactory.provider(dataSource.getType()) instanceof com.data.datasource.provider.JdbcDataSourceProvider)) {
                    throw new IllegalArgumentException("数据补偿仅支持 JDBC 关系型数据源: " + dataSource.getName());
                }
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                LOG.warn("无法解析数据源类型 {}，按 JDBC 处理", dataSource.getType());
            }
        }
        return dataSource;
    }

    private String effectiveSchema(String configuredSchema, DataSourceDTO dataSource) {
        String schema = configuredSchema;
        if (schema == null || schema.isBlank()) {
            schema = dataSource.getSchemaName();
        }
        if (schema == null || schema.isBlank()) {
            throw new IllegalArgumentException("请选择数据源 schema: " + dataSource.getName());
        }
        return schema.trim();
    }

    private List<DataCompareTableDTO> resolveTables(DataCompareTask task) {
        if (task.getTableConfigs() != null && !task.getTableConfigs().isBlank()) {
            try {
                List<DataCompareTableDTO> tables = JSONUtil.parseArray(task.getTableConfigs()).toList(DataCompareTableDTO.class);
                if (tables != null && !tables.isEmpty()) {
                    return tables;
                }
            } catch (Exception e) {
                LOG.warn("解析数据比对多表配置失败，回退到旧版单表配置: taskId={}, error={}", task.getId(), e.getMessage());
            }
        }
        if (task.getLeftTable() == null || task.getLeftTable().isBlank()) {
            return new ArrayList<>();
        }
        DataCompareTableDTO legacy = new DataCompareTableDTO();
        legacy.setLeftTable(task.getLeftTable());
        legacy.setRightTable(task.getRightTable() == null || task.getRightTable().isBlank() ? task.getLeftTable() : task.getRightTable());
        legacy.setLeftWhere(task.getLeftWhere());
        legacy.setRightWhere(task.getRightWhere());
        legacy.setKeyColumns(task.getKeyColumns());
        legacy.setCompareColumns(task.getCompareColumns());
        List<DataCompareTableDTO> tables = new ArrayList<>();
        tables.add(legacy);
        return tables;
    }

    private List<String> parseColumns(String value) {
        if (value == null || value.isBlank()) {
            return new ArrayList<>();
        }
        List<String> columns = new ArrayList<>();
        for (String part : value.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty() && !columns.contains(trimmed)) {
                columns.add(trimmed);
            }
        }
        return columns;
    }

    private SideSession openSession(Side side) {
        DatasourceInfo info = DataSourceQueryService.toDatasourceInfo(side.dataSource);
        info.setDbschema(side.schema);
        Connection connection = null;
        try {
            connection = DBUtils.getConnection(info);
            TableMeta meta = DBUtils.getTableMetaData(info, connection, side.schema, side.table);
            if (meta.getSchema() == null || meta.getSchema().isBlank()) {
                meta.setSchema(side.schema);
            }
            if (meta.getTable() == null || meta.getTable().isBlank()) {
                meta.setTable(side.table);
            }
            return new SideSession(connection, meta);
        } catch (Exception e) {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    // ignore
                }
            }
            throw new IllegalArgumentException("连接数据源或读取表元数据失败: " + side.dataSource.getName() + " - " + rootMessage(e), e);
        }
    }

    private List<ColumnMeta> resolveColumns(TableMeta meta, List<String> names, String label) {
        List<ColumnMeta> result = new ArrayList<>();
        for (String name : names) {
            result.add(requireColumn(meta, name, label));
        }
        return result;
    }

    private ColumnMeta requireColumn(TableMeta meta, String name, String label) {
        ColumnMeta column = getColumn(columnMap(meta), name);
        if (column == null) {
            throw new IllegalArgumentException(label + "不存在字段: " + name);
        }
        return column;
    }

    private Map<String, ColumnMeta> columnMap(TableMeta meta) {
        Map<String, ColumnMeta> map = new HashMap<>();
        for (ColumnMeta column : meta.columns()) {
            map.put(column.getName().toLowerCase(Locale.ROOT), column);
        }
        return map;
    }

    private ColumnMeta getColumn(Map<String, ColumnMeta> map, String name) {
        return name == null ? null : map.get(name.toLowerCase(Locale.ROOT));
    }

    private DataCompareCompensationDTO toDto(DataCompareCompensation record) {
        DataCompareCompensationDTO dto = new DataCompareCompensationDTO();
        dto.setId(record.getId());
        dto.setResultId(record.getResultId());
        dto.setTaskId(record.getTaskId());
        dto.setTableIndex(record.getTableIndex());
        dto.setLeftTable(record.getLeftTable());
        dto.setRightTable(record.getRightTable());
        dto.setDiffType(record.getDiffType());
        dto.setDirection(record.getDirection());
        dto.setAction(record.getAction());
        dto.setSelectionMode(record.getSelectionMode());
        dto.setStatus(record.getStatus());
        dto.setTotalCount(record.getTotalCount());
        dto.setSuccessCount(record.getSuccessCount());
        dto.setSkippedCount(record.getSkippedCount());
        dto.setFailedCount(record.getFailedCount());
        dto.setMessage(record.getMessage());
        dto.setCreateTime(record.getCreateTime());
        dto.setStartTime(record.getStartTime());
        dto.setEndTime(record.getEndTime());
        if (record.getFailureDetail() != null && !record.getFailureDetail().isBlank()) {
            try {
                List<Map<String, Object>> failures = new ArrayList<>();
                com.alibaba.fastjson2.JSONArray array = JSON.parseArray(record.getFailureDetail());
                if (array != null) {
                    for (Object item : array) {
                        if (item instanceof Map<?, ?> map) {
                            Map<String, Object> failure = new LinkedHashMap<>();
                            map.forEach((key, value) -> failure.put(String.valueOf(key), value));
                            failures.add(failure);
                        }
                    }
                }
                dto.setFailureDetails(failures);
            } catch (Exception e) {
                LOG.warn("解析补偿失败明细失败: recordId={}, error={}", record.getId(), e.getMessage());
            }
        }
        return dto;
    }

    private void processorRollbackQuietly(RowProcessor processor) {
        if (processor == null) {
            return;
        }
        try {
            processor.rollback();
        } catch (Exception ignored) {
            // ignore
        }
    }

    private void closeQuietly(SideSession session) {
        if (session == null) {
            return;
        }
        try {
            session.connection.close();
        } catch (Exception ignored) {
            // ignore
        }
    }

    private void closeQuietly(RowProcessor processor) {
        if (processor == null) {
            return;
        }
        try {
            processor.close();
        } catch (Exception ignored) {
            // ignore
        }
    }

    private List<String> dedupe(List<String> values) {
        return new ArrayList<>(new LinkedHashSet<>(values));
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static long safeLong(Long value) {
        return value == null ? 0L : value;
    }

    private enum RowOutcome {
        SUCCESS,
        SKIPPED,
        QUEUED,
        FAILED,
    }

    private static final class ExecutionProgress {
        long successCount;
        long skippedCount;
        long failedCount;
        final List<Map<String, Object>> failures = new ArrayList<>();
    }

    private record WriteResult(CsvRow row, RowOutcome outcome, String message) {}

    private static final class BoundParameter {
        final ColumnMeta column;
        final Object value;
        final boolean rawString;

        BoundParameter(ColumnMeta column, Object value, boolean rawString) {
            this.column = column;
            this.value = value;
            this.rawString = rawString;
        }
    }

    private static final class PendingWrite {
        final CsvRow row;
        final String sql;
        final List<BoundParameter> parameters;

        PendingWrite(CsvRow row, String sql, List<BoundParameter> parameters) {
            this.row = row;
            this.sql = sql;
            this.parameters = parameters;
        }
    }

    private static final class CompensationContext {
        DataCompareResultDTO result;
        DataCompareTask task;
        DataCompareTableResultDTO tableResult;
        DataCompareTableDTO taskTable;
        int tableIndex;
        List<String> keyColumns;
        DataCompareCompensationRequest request;
        String diffType;
        String direction;
        String selectionMode;
        String action;
        Side left;
        Side right;
        Side source;
        Side target;
        boolean trimWhitespace;
        boolean ignoreCase;

        String sourceSideName() {
            return "LEFT".equals(source.side) ? "左侧" : "右侧";
        }

        String targetSideName() {
            return "LEFT".equals(target.side) ? "左侧" : "右侧";
        }
    }

    private record Side(String side, DataSourceDTO dataSource, String schema, String table) {}

    private static final class SideSession implements AutoCloseable {
        final Connection connection;
        final TableMeta meta;

        SideSession(Connection connection, TableMeta meta) {
            this.connection = connection;
            this.meta = meta;
        }

        @Override
        public void close() throws Exception {
            connection.close();
        }
    }

    private static final class InsertPlan {
        final List<ColumnMeta> targetColumns = new ArrayList<>();
        final List<ColumnMeta> sourceColumns = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        final List<String> fatalWarnings = new ArrayList<>();
    }

    private static final class CsvHeader {
        final List<String> names;
        final Map<String, Integer> indexes = new HashMap<>();

        CsvHeader(List<String> names) {
            this.names = names;
            for (int i = 0; i < names.size(); i++) {
                String name = names.get(i);
                if (i == 0 && name != null && name.startsWith("\ufeff")) {
                    name = name.substring(1);
                }
                indexes.put(name.toLowerCase(Locale.ROOT), i);
            }
        }

        int indexOf(String column) {
            Integer index = indexes.get(column.toLowerCase(Locale.ROOT));
            return index == null ? -1 : index;
        }

        String value(List<String> values, String column) {
            int index = indexOf(column);
            return index >= 0 && index < values.size() ? values.get(index) : null;
        }
    }

    private static final class CsvRow {
        final long rowId;
        final CsvHeader header;
        final List<String> values;

        CsvRow(long rowId, CsvHeader header, List<String> values) {
            this.rowId = rowId;
            this.header = header;
            this.values = values;
        }

        String value(String column) {
            return header.value(values, column);
        }

        Map<String, String> keyValuesForDisplay() {
            Map<String, String> keys = new LinkedHashMap<>();
            for (String name : header.names) {
                if (name.startsWith("key__")) {
                    keys.put(name.substring(5), value(name));
                }
            }
            return keys;
        }
    }

    private static final class ReadRowsResult {
        final List<CsvRow> rows;

        ReadRowsResult(List<CsvRow> rows) {
            this.rows = rows;
        }
    }

    /**
     * 执行阶段的行处理器：保持源/目标连接与预编译语句，按批缓冲并执行补偿写入。
     */
    private final class RowProcessor implements AutoCloseable {
        private final CompensationContext ctx;
        private Connection sourceConnection;
        private final Connection targetConnection;
        private TableMeta sourceMeta;
        private final TableMeta targetMeta;
        private List<ColumnMeta> sourceKeyColumns;
        private final List<ColumnMeta> targetKeyColumns;
        private InsertPlan insertPlan;
        private final String sourceDbType;
        private final String targetDbType;
        private final Map<String, PreparedStatement> sourceStatements = new HashMap<>();
        private final Map<String, PreparedStatement> targetStatements = new HashMap<>();
        private final List<PendingWrite> pendingWrites = new ArrayList<>();
        private boolean savepointsSupported;

        RowProcessor(CompensationContext ctx) throws Exception {
            this.ctx = ctx;
            this.sourceDbType = ctx.source.dataSource.getType();
            this.targetDbType = ctx.target.dataSource.getType();
            SideSession targetSession = openSession(ctx.target);
            Connection target = targetSession.connection;
            Connection source = null;
            try {
                this.targetConnection = target;
                this.targetMeta = targetSession.meta;
                this.targetKeyColumns = resolveColumns(targetMeta, ctx.keyColumns, "目标表");
                if (!ACTION_DELETE.equals(ctx.action)) {
                    SideSession sourceSession = openSession(ctx.source);
                    source = sourceSession.connection;
                    this.sourceConnection = source;
                    this.sourceMeta = sourceSession.meta;
                    this.sourceKeyColumns = resolveColumns(sourceMeta, ctx.keyColumns, "源表");
                }
                if (ACTION_INSERT.equals(ctx.action)) {
                    this.insertPlan = analyzeInsertPlan(sourceMeta, targetMeta);
                    if (!insertPlan.fatalWarnings.isEmpty()) {
                        throw new IllegalArgumentException(String.join("；", insertPlan.fatalWarnings));
                    }
                }
                targetConnection.setAutoCommit(false);
                this.savepointsSupported = targetConnection.getMetaData().supportsSavepoints();
            } catch (Exception e) {
                if (source != null) {
                    try {
                        source.close();
                    } catch (Exception ignored) {
                        // ignore
                    }
                }
                try {
                    target.close();
                } catch (Exception ignored) {
                    // ignore
                }
                throw e;
            }
        }

        RowOutcome process(CsvRow row) throws Exception {
            List<String> keyValues = extractKeyValues(ctx, row);
            return switch (ctx.action) {
                case ACTION_INSERT -> processInsert(row, keyValues);
                case ACTION_UPDATE -> processUpdate(row, keyValues);
                case ACTION_DELETE -> processDelete(row, keyValues);
                default -> throw new IllegalStateException("不支持的补偿动作: " + ctx.action);
            };
        }

        int pendingCount() {
            return pendingWrites.size();
        }

        private void enqueue(CsvRow row, String sql, List<BoundParameter> parameters) {
            pendingWrites.add(new PendingWrite(row, sql, parameters));
        }

        private BoundParameter keyParameter(ColumnMeta column, String keyValue) {
            if (ctx.trimWhitespace || ctx.ignoreCase) {
                return new BoundParameter(column, keyValue, true);
            }
            return new BoundParameter(column, parseCsvValue(column, keyValue), false);
        }

        private RowOutcome processInsert(CsvRow row, List<String> keyValues) throws Exception {
            List<List<Object>> sourceRows = queryRows(
                sourceConnection,
                sourceStatements,
                sourceDbType,
                sourceMeta,
                insertPlan.sourceColumns,
                sourceKeyColumns,
                keyValues
            );
            if (sourceRows.isEmpty()) {
                throw new IllegalStateException("源表未找到对应主键的数据");
            }
            if (sourceRows.size() > 1) {
                throw new IllegalStateException("源表按主键匹配到多行数据");
            }
            List<Object> sourceValues = sourceRows.get(0);
            List<List<Object>> existing = queryRows(
                targetConnection,
                targetStatements,
                targetDbType,
                targetMeta,
                insertPlan.targetColumns,
                targetKeyColumns,
                keyValues
            );
            if (existing.size() > 1) {
                throw new IllegalStateException("目标表按主键匹配到多行数据");
            }
            if (existing.size() == 1) {
                if (valuesEqual(sourceValues, existing.get(0))) {
                    return RowOutcome.SKIPPED;
                }
                throw new IllegalStateException("目标表已存在相同主键的数据且内容不一致");
            }
            String sql = KeyDmlSqlBuilder.insert(targetDbType, targetMeta, insertPlan.targetColumns);
            List<BoundParameter> parameters = new ArrayList<>();
            for (int i = 0; i < insertPlan.targetColumns.size(); i++) {
                Object value = normalizeFromSource(sourceDbType, insertPlan.sourceColumns.get(i), sourceValues.get(i));
                parameters.add(new BoundParameter(insertPlan.targetColumns.get(i), value, false));
            }
            enqueue(row, sql, parameters);
            return RowOutcome.QUEUED;
        }

        private RowOutcome processUpdate(CsvRow row, List<String> keyValues) throws Exception {
            List<String> diffFields = diffFields(row);
            if (diffFields.isEmpty()) {
                throw new IllegalStateException("未识别到内容差异字段");
            }
            List<ColumnMeta> targetUpdateColumns = new ArrayList<>();
            List<ColumnMeta> sourceUpdateColumns = new ArrayList<>();
            for (String field : diffFields) {
                targetUpdateColumns.add(requireColumn(targetMeta, field, "目标表"));
                sourceUpdateColumns.add(requireColumn(sourceMeta, field, "源表"));
            }
            List<List<Object>> sourceRows = queryRows(
                sourceConnection,
                sourceStatements,
                sourceDbType,
                sourceMeta,
                sourceUpdateColumns,
                sourceKeyColumns,
                keyValues
            );
            if (sourceRows.isEmpty()) {
                throw new IllegalStateException("源表未找到对应主键的数据");
            }
            if (sourceRows.size() > 1) {
                throw new IllegalStateException("源表按主键匹配到多行数据");
            }
            List<List<Object>> targetRows = queryRows(
                targetConnection,
                targetStatements,
                targetDbType,
                targetMeta,
                targetUpdateColumns,
                targetKeyColumns,
                keyValues
            );
            if (targetRows.isEmpty()) {
                throw new IllegalStateException("目标表未找到对应主键的数据");
            }
            if (targetRows.size() > 1) {
                throw new IllegalStateException("目标表按主键匹配到多行数据");
            }
            if (valuesEqual(sourceRows.get(0), targetRows.get(0))) {
                return RowOutcome.SKIPPED;
            }
            String sql = KeyDmlSqlBuilder.update(
                targetDbType,
                targetMeta,
                targetUpdateColumns,
                targetKeyColumns,
                ctx.trimWhitespace,
                ctx.ignoreCase
            );
            List<BoundParameter> parameters = new ArrayList<>();
            for (int i = 0; i < targetUpdateColumns.size(); i++) {
                Object value = normalizeFromSource(sourceDbType, sourceUpdateColumns.get(i), sourceRows.get(0).get(i));
                parameters.add(new BoundParameter(targetUpdateColumns.get(i), value, false));
            }
            for (int i = 0; i < targetKeyColumns.size(); i++) {
                parameters.add(keyParameter(targetKeyColumns.get(i), keyValues.get(i)));
            }
            enqueue(row, sql, parameters);
            return RowOutcome.QUEUED;
        }

        private RowOutcome processDelete(CsvRow row, List<String> keyValues) throws Exception {
            List<List<Object>> targetRows = queryRows(
                targetConnection,
                targetStatements,
                targetDbType,
                targetMeta,
                targetKeyColumns,
                targetKeyColumns,
                keyValues
            );
            if (targetRows.isEmpty()) {
                return RowOutcome.SKIPPED;
            }
            if (targetRows.size() > 1) {
                throw new IllegalStateException("目标表按主键匹配到多行数据");
            }
            String sql = KeyDmlSqlBuilder.delete(
                targetDbType,
                targetMeta,
                targetKeyColumns,
                ctx.trimWhitespace,
                ctx.ignoreCase
            );
            List<BoundParameter> parameters = new ArrayList<>();
            for (int i = 0; i < targetKeyColumns.size(); i++) {
                parameters.add(keyParameter(targetKeyColumns.get(i), keyValues.get(i)));
            }
            enqueue(row, sql, parameters);
            return RowOutcome.QUEUED;
        }

        /**
         * 执行已缓冲的写操作：优先使用 JDBC batch，整批失败时回滚到批前状态并逐条重放以定位失败行。
         */
        List<WriteResult> flush() {
            if (pendingWrites.isEmpty()) {
                return Collections.emptyList();
            }
            List<PendingWrite> batch = new ArrayList<>(pendingWrites);
            pendingWrites.clear();
            Savepoint batchSavepoint = null;
            try {
                batchSavepoint = setSavepoint();
                List<WriteResult> results = executeBatch(batch);
                if (batchSavepoint == null) {
                    // 不支持保存点的方言（如 DuckDB）按批提交，失败时整批回滚后逐条重放。
                    targetConnection.commit();
                }
                return results;
            } catch (Exception batchError) {
                LOG.warn(
                    "数据补偿批量执行失败，回退为逐条执行: action={}, batchSize={}, error={}",
                    ctx.action,
                    batch.size(),
                    rootMessage(batchError)
                );
                if (batchSavepoint != null) {
                    rollbackTo(batchSavepoint);
                } else {
                    rollbackQuietly();
                }
                return executeIndividually(batch);
            }
        }

        private List<WriteResult> executeBatch(List<PendingWrite> batch) throws SQLException {
            Map<String, List<Integer>> groups = new LinkedHashMap<>();
            for (int i = 0; i < batch.size(); i++) {
                groups.computeIfAbsent(batch.get(i).sql, key -> new ArrayList<>()).add(i);
            }
            WriteResult[] results = new WriteResult[batch.size()];
            for (Map.Entry<String, List<Integer>> entry : groups.entrySet()) {
                PreparedStatement ps = statement(targetConnection, targetStatements, entry.getKey());
                ps.clearParameters();
                ps.clearBatch();
                try {
                    for (Integer index : entry.getValue()) {
                        bindWrite(ps, batch.get(index));
                        ps.addBatch();
                    }
                    int[] counts = ps.executeBatch();
                    for (int i = 0; i < entry.getValue().size(); i++) {
                        int count = i < counts.length ? counts[i] : Statement.SUCCESS_NO_INFO;
                        if (count == Statement.EXECUTE_FAILED) {
                            throw new SQLException("批量执行包含失败语句: " + entry.getKey());
                        }
                        int index = entry.getValue().get(i);
                        results[index] = new WriteResult(batch.get(index).row, outcomeFor(count), null);
                    }
                } finally {
                    clearBatchQuietly(ps);
                }
            }
            List<WriteResult> ordered = new ArrayList<>(results.length);
            Collections.addAll(ordered, results);
            return ordered;
        }

        private List<WriteResult> executeIndividually(List<PendingWrite> batch) {
            List<WriteResult> results = new ArrayList<>(batch.size());
            for (PendingWrite write : batch) {
                Savepoint savepoint = null;
                boolean rowSavepoint = false;
                try {
                    savepoint = setSavepoint();
                    rowSavepoint = savepoint != null;
                    int affected = executeWrite(write);
                    RowOutcome outcome = outcomeFor(affected);
                    if (!rowSavepoint) {
                        // 不支持保存点的方言逐行提交，失败时只回滚当前行。
                        targetConnection.commit();
                    }
                    results.add(new WriteResult(write.row, outcome, null));
                } catch (Exception rowError) {
                    if (rowSavepoint) {
                        rollbackTo(savepoint);
                    } else {
                        rollbackQuietly();
                    }
                    results.add(new WriteResult(write.row, RowOutcome.FAILED, rootMessage(rowError)));
                }
            }
            return results;
        }

        private int executeWrite(PendingWrite write) throws SQLException {
            PreparedStatement ps = statement(targetConnection, targetStatements, write.sql);
            bindWrite(ps, write);
            return ps.executeUpdate();
        }

        private void bindWrite(PreparedStatement ps, PendingWrite write) throws SQLException {
            ps.clearParameters();
            for (int i = 0; i < write.parameters.size(); i++) {
                BoundParameter parameter = write.parameters.get(i);
                if (parameter.rawString) {
                    ps.setString(i + 1, (String) parameter.value);
                } else {
                    DatabaseConverter.bindParameter(targetDbType, ps, i + 1, parameter.column, parameter.value);
                }
            }
        }

        private RowOutcome outcomeFor(int count) {
            if (!ACTION_INSERT.equals(ctx.action) && count == 0) {
                return RowOutcome.SKIPPED;
            }
            return RowOutcome.SUCCESS;
        }

        private void clearBatchQuietly(PreparedStatement ps) {
            try {
                ps.clearBatch();
            } catch (Exception ignored) {
                // ignore
            }
        }

        private void rollbackQuietly() {
            try {
                targetConnection.rollback();
            } catch (Exception e) {
                LOG.debug("回滚补偿批次失败: {}", e.getMessage());
            }
        }

        private List<List<Object>> queryRows(
            Connection connection,
            Map<String, PreparedStatement> cache,
            String dbType,
            TableMeta meta,
            List<ColumnMeta> columns,
            List<ColumnMeta> keyColumns,
            List<String> keyValues
        ) throws SQLException {
            List<ColumnMeta> selectedColumns = columns.isEmpty() ? keyColumns : columns;
            String sql = selectSql(dbType, meta, selectedColumns, keyColumns, ctx.trimWhitespace, ctx.ignoreCase);
            PreparedStatement ps = statement(connection, cache, sql);
            ps.clearParameters();
            ps.setMaxRows(2);
            bindKeyParameters(ps, 1, keyColumns, keyValues, dbType, ctx);
            List<List<Object>> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Object> values = new ArrayList<>();
                    for (int i = 0; i < selectedColumns.size(); i++) {
                        values.add(readColumnValue(rs, i + 1, selectedColumns.get(i), dbType));
                    }
                    rows.add(values);
                }
            }
            return rows;
        }

        private PreparedStatement statement(Connection connection, Map<String, PreparedStatement> cache, String sql) throws SQLException {
            PreparedStatement existing = cache.get(sql);
            if (existing != null) {
                return existing;
            }
            PreparedStatement created = connection.prepareStatement(sql);
            cache.put(sql, created);
            return created;
        }

        /**
         * 创建行级保存点；不支持保存点的方言返回 {@code null}，由调用方改用逐行提交。
         */
        Savepoint setSavepoint() throws SQLException {
            if (!savepointsSupported) {
                return null;
            }
            try {
                return targetConnection.setSavepoint();
            } catch (SQLFeatureNotSupportedException e) {
                // 部分驱动元数据声明支持但实际不支持，降级前先提交此前已成功的行。
                savepointsSupported = false;
                targetConnection.commit();
                return null;
            }
        }

        void rollbackTo(Savepoint savepoint) {
            if (savepoint == null) {
                return;
            }
            try {
                targetConnection.rollback(savepoint);
            } catch (Exception e) {
                LOG.debug("回滚补偿单行保存点失败: {}", e.getMessage());
            }
        }

        void commit() throws SQLException {
            targetConnection.commit();
        }

        void rollback() throws SQLException {
            targetConnection.rollback();
        }

        @Override
        public void close() throws Exception {
            for (PreparedStatement ps : sourceStatements.values()) {
                try {
                    ps.close();
                } catch (Exception ignored) {
                    // ignore
                }
            }
            for (PreparedStatement ps : targetStatements.values()) {
                try {
                    ps.close();
                } catch (Exception ignored) {
                    // ignore
                }
            }
            if (sourceConnection != null) {
                try {
                    sourceConnection.close();
                } catch (Exception ignored) {
                    // ignore
                }
            }
            if (targetConnection != null) {
                try {
                    targetConnection.close();
                } catch (Exception ignored) {
                    // ignore
                }
            }
        }
    }
}
