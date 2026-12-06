package com.data.datafusion.service;

import com.data.datafusion.domain.AnalysisDashboard;
import com.data.datafusion.domain.ETLTaskDirectory;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.AnalysisDashboardRepository;
import com.data.datafusion.repository.ETLTaskDirectoryRepository;
import com.data.datafusion.service.dashboard.DashboardDataService;
import com.data.datafusion.service.dashboard.DashboardDimensionValidator;
import com.data.datafusion.service.dashboard.DashboardSpecValidator;
import com.data.datafusion.service.dto.AnalysisDashboardDTO;
import com.data.datafusion.service.mapper.AnalysisDashboardMapper;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Service Implementation for managing {@link AnalysisDashboard}.
 */
@Service
@Transactional
public class AnalysisDashboardService {

    private static final Logger LOG = LoggerFactory.getLogger(AnalysisDashboardService.class);

    private final AnalysisDashboardRepository repository;
    private final AnalysisDashboardMapper mapper;
    private final DashboardSpecValidator specValidator;
    private final DashboardDimensionValidator dimensionValidator;
    private final DashboardDataService dashboardDataService;
    private final ETLTaskDirectoryRepository etlTaskDirectoryRepository;

    public AnalysisDashboardService(
        AnalysisDashboardRepository repository,
        AnalysisDashboardMapper mapper,
        DashboardSpecValidator specValidator,
        DashboardDimensionValidator dimensionValidator,
        DashboardDataService dashboardDataService,
        ETLTaskDirectoryRepository etlTaskDirectoryRepository
    ) {
        this.repository = repository;
        this.mapper = mapper;
        this.specValidator = specValidator;
        this.dimensionValidator = dimensionValidator;
        this.dashboardDataService = dashboardDataService;
        this.etlTaskDirectoryRepository = etlTaskDirectoryRepository;
    }

    public AnalysisDashboardDTO save(AnalysisDashboardDTO dto) {
        LOG.debug("Request to save AnalysisDashboard : {}", dto);
        validate(dto);
        normalizeDirectory(dto);
        dto.setCode(resolveCode(dto.getCode(), null));

        ZonedDateTime now = ZonedDateTime.now();
        dto.setId(null);
        dto.setCreateTime(now);
        dto.setUpdateTime(now);
        if (dto.getStatus() == null || dto.getStatus().isBlank()) {
            dto.setStatus(AnalysisDashboard.STATUS_ENABLED);
        }
        dto.setSpec(normalizeSpec(dto.getSpec()));
        AnalysisDashboard entity = repository.save(mapper.toEntity(dto));
        dashboardDataService.evictDashboardCache(entity.getId());
        return mapper.toDto(entity);
    }

    public Optional<AnalysisDashboardDTO> update(String id, AnalysisDashboardDTO dto) {
        LOG.debug("Request to update AnalysisDashboard : {}, {}", id, dto);
        validate(dto);
        return repository
            .findById(id)
            .map(existing -> {
                dto.setId(id);
                dto.setTenantId(existing.getTenantId());
                dto.setCreateTime(existing.getCreateTime());
                dto.setUpdateTime(ZonedDateTime.now());
                // directoryId 为 null 表示保持原目录不变；空字符串表示移动到未分类。
                if (dto.getDirectoryId() == null) {
                    dto.setDirectoryId(existing.getDirectoryId());
                }
                normalizeDirectory(dto);
                dto.setCode(resolveCode(dto.getCode() == null || dto.getCode().isBlank() ? existing.getCode() : dto.getCode(), id));
                if (dto.getStatus() == null || dto.getStatus().isBlank()) {
                    dto.setStatus(existing.getStatus() == null ? AnalysisDashboard.STATUS_ENABLED : existing.getStatus());
                }
                dto.setSpec(normalizeSpec(dto.getSpec()));
                AnalysisDashboard entity = repository.save(mapper.toEntity(dto));
                dashboardDataService.evictDashboardCache(id);
                return mapper.toDto(entity);
            });
    }

    @Transactional(readOnly = true)
    public Page<AnalysisDashboardDTO> findAll(Pageable pageable, String search) {
        return findAll(pageable, search, null);
    }

    /**
     * 分页查询看板，可按名称/编码/描述搜索，并按目录（包含所有子孙目录）筛选。
     */
    @Transactional(readOnly = true)
    public Page<AnalysisDashboardDTO> findAll(Pageable pageable, String search, String directoryId) {
        LOG.debug("Request to get all AnalysisDashboards with search: {}, directoryId: {}", search, directoryId);
        Specification<AnalysisDashboard> specification = buildSearchSpecification(search);
        if (StringUtils.hasText(directoryId)) {
            Set<String> directoryIds = collectDirectorySubtreeIds(directoryId);
            specification = specification.and((root, query, criteriaBuilder) ->
                directoryIds.isEmpty()
                    ? criteriaBuilder.disjunction()
                    : root.get("directoryId").in(directoryIds)
            );
        }
        Page<AnalysisDashboard> page = repository.findAll(specification, pageable);
        return page.map(mapper::toDto).map(this::stripSpec);
    }

    /**
     * 收集目录及其所有子孙目录 ID。
     */
    private Set<String> collectDirectorySubtreeIds(String directoryId) {
        Set<String> ids = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(directoryId);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            if (!ids.add(current)) {
                continue;
            }
            etlTaskDirectoryRepository.findByParentIdOrderBySortOrderAsc(current).forEach(child -> queue.add(child.getId()));
        }
        return ids;
    }

    @Transactional(readOnly = true)
    public Optional<AnalysisDashboardDTO> findOne(String id) {
        LOG.debug("Request to get AnalysisDashboard : {}", id);
        return repository.findById(id).map(mapper::toDto);
    }

    @Transactional(readOnly = true)
    public Optional<AnalysisDashboardDTO> findByCode(String code) {
        LOG.debug("Request to get AnalysisDashboard by code : {}", code);
        return repository.findByCode(code).map(mapper::toDto);
    }

    public void delete(String id) {
        LOG.debug("Request to delete AnalysisDashboard : {}", id);
        dashboardDataService.evictDashboardCache(id);
        repository.deleteById(id);
    }

    /**
     * 移动看板到指定目录；{@code directoryId} 为空表示移动到未分类。
     */
    public AnalysisDashboardDTO moveToDirectory(String id, String directoryId) {
        AnalysisDashboard dashboard = repository.findById(id).orElseThrow(() -> new IllegalArgumentException("看板不存在: " + id));
        String normalizedDirectoryId = StringUtils.hasText(directoryId) ? directoryId.trim() : null;
        validateDirectory(normalizedDirectoryId);
        dashboard.setDirectoryId(normalizedDirectoryId);
        dashboard.setUpdateTime(ZonedDateTime.now());
        return mapper.toDto(repository.save(dashboard));
    }

    /**
     * 解析看板 spec 为对象，供数据查询使用。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> parseSpec(String id) {
        AnalysisDashboard dashboard = repository
            .findById(id)
            .orElseThrow(() -> new IllegalArgumentException("看板不存在：" + id));
        return specValidator.parse(dashboard.getSpec());
    }

    private AnalysisDashboardDTO stripSpec(AnalysisDashboardDTO dto) {
        dto.setSpec(null);
        return dto;
    }

    /**
     * 规范化看板定义：结构校验，并剔除引用了不存在或无数据维度的筛选器。
     */
    private String normalizeSpec(String specJson) {
        Map<String, Object> raw = specValidator.parse(specJson);
        assertReferencesOnly(raw);
        migrateLegacyRowHeight(raw);
        Map<String, Object> spec = specValidator.validateAndNormalize(specValidator.toJson(raw));
        dimensionValidator.sanitizeFilters(spec);
        return specValidator.toJson(spec);
    }

    /**
     * 历史看板保存时统一迁移到 20px 行高。
     *
     * <p>40px 行高的看板把顶层组件的 y/h 放大一倍，保证保存后视觉高度不变；
     * 容器内部子组件使用独立的 20px 栅格，不参与换算；像素画布只切换行高数值。
     */
    private void migrateLegacyRowHeight(Map<String, Object> spec) {
        Map<String, Object> layout = asMap(spec.get("layout"));
        if (layout.isEmpty()) {
            return;
        }
        int rowHeight = asInt(layout.get("rowHeight"), 40);
        if (rowHeight != 40) {
            return;
        }
        Map<String, Object> screen = asMap(layout.get("screen"));
        boolean pixelCanvas =
            "screen".equals(asString(layout.get("mode"))) && "px".equals(asString(asMap(screen.get("canvas")).get("unit")));
        if (!pixelCanvas) {
            for (Map<String, Object> widget : DashboardDataService.asMapList(spec.get("widgets"))) {
                if (asString(widget.get("parentId")) != null) {
                    continue;
                }
                Map<String, Object> widgetLayout = asMap(widget.get("layout"));
                if (widgetLayout.isEmpty()) {
                    continue;
                }
                // 40px 行高 + 12px 间距 → 20px 行高 + 12px 间距，按 52/32 行步长换算。
                widgetLayout.put("y", Math.round(asInt(widgetLayout.get("y"), 0) * 1.625f));
                widgetLayout.put("h", Math.max(1, Math.round(asInt(widgetLayout.get("h"), 0) * 1.625f)));
            }
        }
        layout.put("rowHeight", 20);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private int asInt(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    /**
     * v1 保存态只允许数据集引用，禁止内联数据集绕过数据集行级权限。
     */
    private void assertReferencesOnly(Map<String, Object> raw) {
        for (Map<String, Object> dataset : DashboardDataService.asMapList(raw.get("datasets"))) {
            Object refId = dataset.get("refId");
            if (refId == null || String.valueOf(refId).isBlank()) {
                throw new IllegalArgumentException("看板数据集必须引用数据集库（refId），不允许内联数据集");
            }
        }
    }

    private void validate(AnalysisDashboardDTO dto) {
        if (dto.getName() == null || dto.getName().trim().isEmpty()) {
            throw new IllegalArgumentException("看板名称不能为空");
        }
        if (dto.getStatus() != null && !dto.getStatus().isBlank()) {
            if (
                !AnalysisDashboard.STATUS_ENABLED.equals(dto.getStatus()) &&
                !AnalysisDashboard.STATUS_DISABLED.equals(dto.getStatus())
            ) {
                throw new IllegalArgumentException("状态只能是 ENABLED 或 DISABLED");
            }
        }
        if (dto.getSpec() == null || dto.getSpec().isBlank()) {
            throw new IllegalArgumentException("看板定义不能为空");
        }
    }

    private void normalizeDirectory(AnalysisDashboardDTO dto) {
        dto.setDirectoryId(StringUtils.hasText(dto.getDirectoryId()) ? dto.getDirectoryId().trim() : null);
        validateDirectory(dto.getDirectoryId());
    }

    /**
     * 校验看板要归属的目录存在且属于分析看板目录树。
     */
    private void validateDirectory(String directoryId) {
        if (!StringUtils.hasText(directoryId)) {
            return;
        }
        ETLTaskDirectory directory = etlTaskDirectoryRepository
            .findById(directoryId)
            .orElseThrow(() -> new IllegalArgumentException("目录不存在: " + directoryId));
        if (!TaskConstants.TASK_TYPE_ANALYSIS_DASHBOARD.equals(directory.getTaskType())) {
            throw new IllegalArgumentException("目录与看板类型不匹配: " + directoryId);
        }
    }

    private String resolveCode(String requested, String excludeId) {
        String candidate = requested;
        if (candidate == null || candidate.isBlank()) {
            candidate = "dashboard_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        }
        if (!candidate.matches("[A-Za-z0-9_\\-]+")) {
            throw new IllegalArgumentException("看板编码只能包含字母、数字、下划线和中划线");
        }
        Optional<AnalysisDashboard> conflict = excludeId == null ? repository.findByCode(candidate) : repository.findByCodeAndIdNot(candidate, excludeId);
        if (conflict.isPresent()) {
            throw new IllegalArgumentException("看板编码已存在：" + candidate);
        }
        return candidate;
    }

    private Specification<AnalysisDashboard> buildSearchSpecification(String search) {
        return (root, query, cb) -> {
            if (search == null || search.trim().isEmpty()) {
                return cb.conjunction();
            }
            String keyword = "%" + search.trim().toLowerCase() + "%";
            List<jakarta.persistence.criteria.Predicate> predicates = new ArrayList<>();
            for (String field : new String[] { "name", "code", "description" }) {
                predicates.add(cb.like(cb.lower(root.get(field)), keyword));
            }
            return cb.or(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));
        };
    }

    @Transactional(readOnly = true)
    public List<AnalysisDashboardDTO> findAllSimple() {
        return repository.findAll().stream().map(mapper::toDto).map(this::stripSpec).collect(Collectors.toList());
    }
}
