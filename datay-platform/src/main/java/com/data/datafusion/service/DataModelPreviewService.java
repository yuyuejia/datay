package com.data.datafusion.service;

import com.data.datafusion.domain.DataModel;
import com.data.datafusion.repository.DataModelRepository;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.ModelPreviewDTO;
import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.PreviewStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 数据模型物理表预览服务。
 *
 * <p>只读取模型绑定的物理表，不接受前端传入任意 SQL。预览语句的数据库方言差异
 * （标识符引用、catalog/schema 限定、行数限制语法、MongoDB JSON 信封等）由具体
 * {@link DataSourceProvider} 实现，本服务不感知数据库类型。</p>
 */
@Service
@Transactional(readOnly = true)
public class DataModelPreviewService {

    private static final Logger LOG = LoggerFactory.getLogger(DataModelPreviewService.class);

    private static final int DEFAULT_LIMIT = 100;

    private static final int MAX_LIMIT = 500;

    private final DataModelRepository dataModelRepository;
    private final DataSourceService dataSourceService;
    private final DataSourceQueryService dataSourceQueryService;

    public DataModelPreviewService(
        DataModelRepository dataModelRepository,
        DataSourceService dataSourceService,
        DataSourceQueryService dataSourceQueryService
    ) {
        this.dataModelRepository = dataModelRepository;
        this.dataSourceService = dataSourceService;
        this.dataSourceQueryService = dataSourceQueryService;
    }

    public ModelPreviewDTO preview(String modelId, Integer limit) {
        DataModel model = dataModelRepository
            .findById(modelId)
            .orElseThrow(() -> new IllegalArgumentException("数据模型不存在：" + modelId));
        if (model.getDataSourceId() == null || model.getDataSourceId().isBlank()) {
            throw new IllegalArgumentException("模型尚未绑定数据源，请先物化或使用注册模式");
        }
        if (model.getTableName() == null || model.getTableName().isBlank()) {
            throw new IllegalArgumentException("模型尚未绑定物理表，请先物化或使用注册模式");
        }
        DataSourceDTO dataSource = dataSourceService
            .findOne(model.getDataSourceId())
            .orElseThrow(() -> new IllegalArgumentException("数据源不存在：" + model.getDataSourceId()));

        int rowLimit = limit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(limit, MAX_LIMIT));
        PreviewStatement previewStatement = buildPreviewStatement(dataSource, model, rowLimit);
        try {
            Map<String, Object> result = dataSourceQueryService.executeQuery(dataSource, previewStatement.sql());
            return new ModelPreviewDTO(
                asColumns(result.get("columns")),
                asRows(result.get("rows")),
                previewStatement.table(),
                dataSource.getId(),
                dataSource.getName(),
                rowLimit
            );
        } catch (SQLException e) {
            LOG.warn("预览模型 {} 数据失败: {}", model.getCode(), e.getMessage());
            throw new IllegalArgumentException("数据预览查询失败：" + e.getMessage(), e);
        }
    }

    private PreviewStatement buildPreviewStatement(DataSourceDTO dataSource, DataModel model, int limit) {
        DataSourceProvider provider = resolveProvider(dataSource);
        try {
            return provider.buildPreviewStatement(
                DataSourceQueryService.toDatasourceInfo(dataSource),
                model.getSchemaName(),
                model.getTableName(),
                limit
            );
        } catch (UnsupportedOperationException e) {
            throw new IllegalArgumentException("当前数据源不支持模型预览：" + dataSource.getName(), e);
        }
    }

    /**
     * 与连接建立使用同一套解析规则：优先按数据源类型查找 provider，类型缺失或未注册时再按 URL 前缀识别。
     */
    private DataSourceProvider resolveProvider(DataSourceDTO dataSource) {
        DataSourceProvider provider = DataSourceProviderFactory.provider(dataSource.getType());
        if (provider == null && dataSource.getUrl() != null && !dataSource.getUrl().isBlank()) {
            provider = DataSourceProviderFactory.providerForUrl(dataSource.getUrl());
        }
        if (provider == null) {
            String type = dataSource.getType() == null || dataSource.getType().isBlank() ? dataSource.getUrl() : dataSource.getType();
            throw new IllegalArgumentException("未注册的数据源类型：" + type);
        }
        return provider;
    }

    @SuppressWarnings("unchecked")
    private List<String> asColumns(Object value) {
        if (value instanceof List<?> list) {
            List<String> columns = new ArrayList<>();
            for (Object item : list) {
                if (item != null) {
                    columns.add(String.valueOf(item));
                }
            }
            return columns;
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> asRows(Object value) {
        if (value instanceof List<?> list) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    rows.add((Map<String, Object>) map);
                }
            }
            return rows;
        }
        return List.of();
    }
}
