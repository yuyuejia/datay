package com.data.datafusion.service;

import com.data.datafusion.domain.AssetCatalogAttribute;
import com.data.datafusion.domain.DataQualityWorkOrder;
import com.data.datafusion.domain.DataQualityWorkOrderLog;
import com.data.datafusion.repository.AssetCatalogAttributeRepository;
import com.data.datafusion.repository.DataQualityWorkOrderLogRepository;
import com.data.datafusion.repository.DataQualityWorkOrderRepository;
import com.data.datafusion.security.AuthoritiesConstants;
import com.data.datafusion.security.SecurityUtils;
import com.data.datafusion.service.datamap.DataMapQueryService;
import com.data.datafusion.service.dto.DataQualityWorkOrderActionDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderLogDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderSummaryDTO;
import com.data.datafusion.service.dto.DataQualityWorkOrderUserOptionDTO;
import com.data.datafusion.service.dto.datamap.DataMapAssetTypes;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import jakarta.persistence.criteria.Predicate;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 数据质量问题工单服务。
 *
 * <p>工单与资产目录联动：发起时解析资产节点并快照 {@code owner}/{@code steward} 数据权责，
 * 默认把数据责任人作为处理人、负责人作为复核人；状态按
 * {@code PENDING → ASSIGNED → PROCESSING → PENDING_VERIFY → CLOSED} 流转，
 * 每次流转均写入日志，形成可追溯的管理闭环。</p>
 */
@Service
@Transactional
public class DataQualityWorkOrderService {

    private static final Logger LOG = LoggerFactory.getLogger(DataQualityWorkOrderService.class);

    private static final Set<String> SEVERITIES = Set.of("CRITICAL", "HIGH", "MEDIUM", "LOW");

    private static final List<String> SEVERITY_ORDER = List.of("CRITICAL", "HIGH", "MEDIUM", "LOW");

    private static final Set<String> SOURCES = Set.of(
        DataQualityWorkOrder.SOURCE_ASSET_CATALOG,
        DataQualityWorkOrder.SOURCE_QUALITY_TASK,
        DataQualityWorkOrder.SOURCE_QUALITY_REPORT,
        DataQualityWorkOrder.SOURCE_MANUAL
    );

    private static final Map<String, String> STATUS_LABELS = Map.of(
        DataQualityWorkOrder.STATUS_PENDING,
        "待派单",
        DataQualityWorkOrder.STATUS_ASSIGNED,
        "待接单",
        DataQualityWorkOrder.STATUS_PROCESSING,
        "处理中",
        DataQualityWorkOrder.STATUS_PENDING_VERIFY,
        "待复核",
        DataQualityWorkOrder.STATUS_CLOSED,
        "已关闭",
        DataQualityWorkOrder.STATUS_CANCELLED,
        "已取消"
    );

    private static final DateTimeFormatter ORDER_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private static final int MAX_ASSET_ORDERS = 200;

    private final DataQualityWorkOrderRepository workOrderRepository;

    private final DataQualityWorkOrderLogRepository logRepository;

    private final AssetCatalogAttributeRepository attributeRepository;

    private final DataMapQueryService dataMapQueryService;

    private final TenantUserOptionService tenantUserOptionService;

    public DataQualityWorkOrderService(
        DataQualityWorkOrderRepository workOrderRepository,
        DataQualityWorkOrderLogRepository logRepository,
        AssetCatalogAttributeRepository attributeRepository,
        DataMapQueryService dataMapQueryService,
        TenantUserOptionService tenantUserOptionService
    ) {
        this.workOrderRepository = workOrderRepository;
        this.logRepository = logRepository;
        this.attributeRepository = attributeRepository;
        this.dataMapQueryService = dataMapQueryService;
        this.tenantUserOptionService = tenantUserOptionService;
    }

    @Transactional(readOnly = true)
    public Page<DataQualityWorkOrderDTO> findAll(
        Pageable pageable,
        String search,
        String status,
        String severity,
        String assignee,
        String assetNodeId,
        String source,
        Boolean mine,
        Boolean overdue
    ) {
        ZonedDateTime now = ZonedDateTime.now();
        String login = SecurityUtils.getCurrentUserLogin().orElse(null);
        Specification<DataQualityWorkOrder> specification = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (hasText(search)) {
                String like = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(
                    cb.or(
                        cb.like(cb.lower(root.get("orderNo")), like),
                        cb.like(cb.lower(root.get("title")), like),
                        cb.like(cb.lower(root.get("assetName")), like),
                        cb.like(cb.lower(root.get("assetPath")), like),
                        cb.like(cb.lower(root.get("description")), like)
                    )
                );
            }
            if (hasText(status)) {
                predicates.add(root.get("status").in(splitCsv(status)));
            }
            if (hasText(severity)) {
                predicates.add(root.get("severity").in(splitCsv(severity)));
            }
            if (hasText(assignee)) {
                predicates.add(cb.equal(root.get("assignee"), assignee.trim()));
            }
            if (hasText(assetNodeId)) {
                predicates.add(cb.equal(root.get("assetNodeId"), assetNodeId.trim()));
            }
            if (hasText(source)) {
                predicates.add(root.get("source").in(splitCsv(source)));
            }
            if (Boolean.TRUE.equals(mine) && hasText(login)) {
                predicates.add(
                    cb.or(
                        cb.equal(root.get("assignee"), login),
                        cb.equal(root.get("reporter"), login),
                        cb.equal(root.get("dataOwner"), login),
                        cb.equal(root.get("dataSteward"), login)
                    )
                );
            }
            if (Boolean.TRUE.equals(overdue)) {
                predicates.add(cb.lessThan(root.get("dueTime"), now));
                predicates.add(root.get("status").in(DataQualityWorkOrder.STATUS_CLOSED, DataQualityWorkOrder.STATUS_CANCELLED).not());
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return workOrderRepository.findAll(specification, pageable).map(workOrder -> toDto(workOrder, false));
    }

    @Transactional(readOnly = true)
    public List<DataQualityWorkOrderDTO> findByAsset(String assetNodeId) {
        if (!hasText(assetNodeId)) {
            return List.of();
        }
        return workOrderRepository
            .findByAssetNodeIdOrderByCreateTimeDesc(assetNodeId.trim())
            .stream()
            .limit(MAX_ASSET_ORDERS)
            .map(workOrder -> toDto(workOrder, false))
            .toList();
    }

    @Transactional(readOnly = true)
    public Optional<DataQualityWorkOrderDTO> findOne(String id) {
        return workOrderRepository.findById(id).map(workOrder -> toDto(workOrder, true));
    }

    @Transactional(readOnly = true)
    public List<DataQualityWorkOrderLogDTO> findLogs(String id) {
        if (!workOrderRepository.existsById(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "质量工单不存在: " + id);
        }
        return logRepository.findByOrderIdOrderByCreateTimeAsc(id).stream().map(this::toLogDto).toList();
    }

    public DataQualityWorkOrderDTO create(DataQualityWorkOrderDTO dto) {
        validateCreate(dto);
        AssetSnapshot snapshot = resolveAsset(dto.assetNodeId());
        String login = currentLogin();
        String owner = snapshot.owner();
        String steward = snapshot.steward();
        String assignee = firstNonBlank(trimToNull(dto.assignee()), steward, owner);

        DataQualityWorkOrder entity = new DataQualityWorkOrder();
        entity.setTenantId(SecurityUtils.getCurrentTenantIdString().orElse(null));
        entity.setOrderNo(nextOrderNo());
        entity.setTitle(dto.title().trim());
        entity.setDescription(trimToNull(dto.description()));
        entity.setAssetType(snapshot.assetType());
        entity.setAssetNodeId(snapshot.assetNodeId());
        entity.setAssetName(snapshot.assetName());
        entity.setAssetPath(snapshot.assetPath());
        entity.setDataOwner(owner);
        entity.setDataSteward(steward);
        entity.setSeverity(normalizeEnum(dto.severity(), SEVERITIES, "严重级别", "MEDIUM"));
        entity.setSource(normalizeEnum(dto.source(), SOURCES, "工单来源", DataQualityWorkOrder.SOURCE_ASSET_CATALOG));
        entity.setSourceRefId(trimToNull(dto.sourceRefId()));
        entity.setSourceRefName(trimToNull(dto.sourceRefName()));
        entity.setSourceRefKey(trimToNull(dto.sourceRefKey()));
        entity.setAssignee(assignee);
        entity.setVerifier(resolveVerifier(dto.verifier(), owner, steward, assignee, login));
        entity.setReporter(login);
        entity.setStatus(assignee == null ? DataQualityWorkOrder.STATUS_PENDING : DataQualityWorkOrder.STATUS_ASSIGNED);
        entity.setDueTime(dto.dueTime() == null ? defaultDueTime(entity.getSeverity()) : dto.dueTime());
        ZonedDateTime now = ZonedDateTime.now();
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        entity.setCreater(login);
        entity.setUpdater(login);
        if (assignee != null) {
            entity.setAssignTime(now);
        }

        DataQualityWorkOrder saved = workOrderRepository.save(entity);
        String createComment = DataQualityWorkOrder.SOURCE_QUALITY_TASK.equals(saved.getSource())
            ? "由质检任务「" + firstNonBlank(saved.getSourceRefName(), saved.getSourceRefId(), "未命名任务") + "」发起质量工单"
            : "发起质量工单" + (hasText(snapshot.assetName()) ? "：" + snapshot.assetName() : "");
        writeLog(
            saved,
            DataQualityWorkOrderLog.ACTION_CREATE,
            null,
            saved.getStatus(),
            login,
            createComment,
            now
        );
        if (assignee != null) {
            writeLog(
                saved,
                DataQualityWorkOrderLog.ACTION_ASSIGN,
                DataQualityWorkOrder.STATUS_PENDING,
                saved.getStatus(),
                login,
                "按数据权责自动派单给 " + assignee + (steward != null && steward.equals(assignee) ? "（数据责任人）" : ""),
                now
            );
        }
        LOG.info("创建质量工单 {}，资产 {}，处理人 {}", saved.getOrderNo(), saved.getAssetNodeId(), assignee);
        return toDto(saved, true);
    }

    public DataQualityWorkOrderDTO update(String id, DataQualityWorkOrderDTO dto) {
        DataQualityWorkOrder entity = requireOpenOrder(id, "编辑");
        DataQualityWorkOrder current = entity;
        requireManage(current);
        if (hasText(dto.title())) {
            if (dto.title().trim().length() > 255) {
                throw new IllegalArgumentException("工单标题不能超过 255 个字符");
            }
            entity.setTitle(dto.title().trim());
        }
        if (dto.description() != null) {
            if (dto.description().trim().length() > 4000) {
                throw new IllegalArgumentException("问题描述不能超过 4000 个字符");
            }
            entity.setDescription(trimToNull(dto.description()));
        }
        if (hasText(dto.severity())) {
            entity.setSeverity(normalizeEnum(dto.severity(), SEVERITIES, "严重级别", entity.getSeverity()));
        }
        if (dto.dueTime() != null) {
            entity.setDueTime(dto.dueTime());
        }
        entity.setUpdater(currentLogin());
        entity.setUpdateTime(ZonedDateTime.now());
        DataQualityWorkOrder saved = workOrderRepository.save(entity);
        writeLog(
            saved,
            DataQualityWorkOrderLog.ACTION_UPDATE,
            saved.getStatus(),
            saved.getStatus(),
            currentLogin(),
            "更新工单信息",
            ZonedDateTime.now()
        );
        return toDto(saved, true);
    }

    public DataQualityWorkOrderDTO assign(String id, DataQualityWorkOrderActionDTO action) {
        DataQualityWorkOrder entity = requireOpenOrder(id, "派单");
        requireManage(entity);
        String assignee = trimToNull(action.assignee());
        if (assignee == null) {
            throw new IllegalArgumentException("请选择处理人");
        }
        String from = entity.getStatus();
        ZonedDateTime now = ZonedDateTime.now();
        entity.setAssignee(assignee);
        entity.setStatus(DataQualityWorkOrder.STATUS_ASSIGNED);
        entity.setAssignTime(now);
        entity.setAcceptTime(null);
        entity.setSubmitTime(null);
        if (hasText(action.verifier())) {
            entity.setVerifier(action.verifier().trim());
        } else if (entity.getVerifier() == null || entity.getVerifier().equalsIgnoreCase(assignee)) {
            // 派单给复核人本人时自动更换复核人，避免处理与复核由同一人完成。
            entity.setVerifier(resolveVerifier(null, entity.getDataOwner(), entity.getDataSteward(), assignee, entity.getReporter()));
        }
        if (action.dueTime() != null) {
            entity.setDueTime(action.dueTime());
        }
        entity.setUpdater(currentLogin());
        entity.setUpdateTime(now);
        DataQualityWorkOrder saved = workOrderRepository.save(entity);
        writeLog(
            saved,
            DataQualityWorkOrderLog.ACTION_ASSIGN,
            from,
            saved.getStatus(),
            currentLogin(),
            defaultComment(action.comment(), "派单给 " + assignee),
            now
        );
        return toDto(saved, true);
    }

    public DataQualityWorkOrderDTO accept(String id, DataQualityWorkOrderActionDTO action) {
        DataQualityWorkOrder entity = requireStatus(id, DataQualityWorkOrder.STATUS_ASSIGNED, "接单");
        requireProcessActor(entity);
        String from = entity.getStatus();
        ZonedDateTime now = ZonedDateTime.now();
        entity.setStatus(DataQualityWorkOrder.STATUS_PROCESSING);
        entity.setAcceptTime(now);
        entity.setUpdater(currentLogin());
        entity.setUpdateTime(now);
        DataQualityWorkOrder saved = workOrderRepository.save(entity);
        writeLog(
            saved,
            DataQualityWorkOrderLog.ACTION_ACCEPT,
            from,
            saved.getStatus(),
            currentLogin(),
            defaultComment(action.comment(), "处理人已接单"),
            now
        );
        return toDto(saved, true);
    }

    public DataQualityWorkOrderDTO submit(String id, DataQualityWorkOrderActionDTO action) {
        DataQualityWorkOrder entity = requireStatus(id, DataQualityWorkOrder.STATUS_PROCESSING, "提交处理结果");
        requireProcessActor(entity);
        String fixAction = trimToNull(action.fixAction());
        if (fixAction == null) {
            throw new IllegalArgumentException("请填写处理措施");
        }
        String from = entity.getStatus();
        ZonedDateTime now = ZonedDateTime.now();
        entity.setRootCause(trimToNull(action.rootCause()));
        entity.setFixAction(fixAction);
        entity.setStatus(DataQualityWorkOrder.STATUS_PENDING_VERIFY);
        entity.setSubmitTime(now);
        entity.setUpdater(currentLogin());
        entity.setUpdateTime(now);
        DataQualityWorkOrder saved = workOrderRepository.save(entity);
        writeLog(
            saved,
            DataQualityWorkOrderLog.ACTION_SUBMIT,
            from,
            saved.getStatus(),
            currentLogin(),
            defaultComment(action.comment(), "提交处理结果，等待复核"),
            now
        );
        return toDto(saved, true);
    }

    public DataQualityWorkOrderDTO verify(String id, DataQualityWorkOrderActionDTO action) {
        DataQualityWorkOrder entity = requireStatus(id, DataQualityWorkOrder.STATUS_PENDING_VERIFY, "复核");
        requireVerifyActor(entity);
        String from = entity.getStatus();
        ZonedDateTime now = ZonedDateTime.now();
        boolean pass = Boolean.TRUE.equals(action.pass());
        String comment = firstNonBlank(trimToNull(action.verifyComment()), trimToNull(action.comment()));
        if (!pass && comment == null) {
            throw new IllegalArgumentException("复核驳回时必须填写复核意见");
        }
        entity.setVerifyComment(comment);
        if (pass) {
            entity.setStatus(DataQualityWorkOrder.STATUS_CLOSED);
            entity.setResolveTime(now);
            entity.setCloseTime(now);
        } else {
            entity.setStatus(DataQualityWorkOrder.STATUS_PROCESSING);
            entity.setSubmitTime(null);
        }
        entity.setUpdater(currentLogin());
        entity.setUpdateTime(now);
        DataQualityWorkOrder saved = workOrderRepository.save(entity);
        writeLog(
            saved,
            pass ? DataQualityWorkOrderLog.ACTION_VERIFY_PASS : DataQualityWorkOrderLog.ACTION_VERIFY_REJECT,
            from,
            saved.getStatus(),
            currentLogin(),
            defaultComment(comment, pass ? "复核通过，工单关闭" : "复核驳回，退回处理"),
            now
        );
        return toDto(saved, true);
    }

    public DataQualityWorkOrderDTO close(String id, DataQualityWorkOrderActionDTO action) {
        DataQualityWorkOrder entity = requireOpenOrder(id, "关闭");
        requireManage(entity);
        String from = entity.getStatus();
        ZonedDateTime now = ZonedDateTime.now();
        entity.setStatus(DataQualityWorkOrder.STATUS_CLOSED);
        entity.setResolveTime(now);
        entity.setCloseTime(now);
        if (hasText(action.verifyComment())) {
            entity.setVerifyComment(action.verifyComment().trim());
        }
        entity.setUpdater(currentLogin());
        entity.setUpdateTime(now);
        DataQualityWorkOrder saved = workOrderRepository.save(entity);
        writeLog(
            saved,
            DataQualityWorkOrderLog.ACTION_CLOSE,
            from,
            saved.getStatus(),
            currentLogin(),
            defaultComment(action.comment(), "工单已关闭"),
            now
        );
        return toDto(saved, true);
    }

    public DataQualityWorkOrderDTO cancel(String id, DataQualityWorkOrderActionDTO action) {
        DataQualityWorkOrder entity = requireOpenOrder(id, "取消");
        requireManage(entity);
        String from = entity.getStatus();
        ZonedDateTime now = ZonedDateTime.now();
        entity.setStatus(DataQualityWorkOrder.STATUS_CANCELLED);
        entity.setCloseTime(now);
        entity.setUpdater(currentLogin());
        entity.setUpdateTime(now);
        DataQualityWorkOrder saved = workOrderRepository.save(entity);
        writeLog(
            saved,
            DataQualityWorkOrderLog.ACTION_CANCEL,
            from,
            saved.getStatus(),
            currentLogin(),
            defaultComment(action.comment(), "工单已取消"),
            now
        );
        return toDto(saved, true);
    }

    public DataQualityWorkOrderDTO reopen(String id, DataQualityWorkOrderActionDTO action) {
        DataQualityWorkOrder entity = workOrderRepository
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "质量工单不存在: " + id));
        if (entity.isOpen()) {
            throw new IllegalArgumentException("工单尚未关闭，无需重新打开");
        }
        requireManage(entity);
        String from = entity.getStatus();
        ZonedDateTime now = ZonedDateTime.now();
        entity.setStatus(
            hasText(entity.getAssignee()) ? DataQualityWorkOrder.STATUS_ASSIGNED : DataQualityWorkOrder.STATUS_PENDING
        );
        if (hasText(entity.getAssignee())) {
            entity.setAssignTime(now);
        }
        entity.setCloseTime(null);
        entity.setResolveTime(null);
        entity.setSubmitTime(null);
        entity.setAcceptTime(null);
        entity.setVerifyComment(null);
        entity.setUpdater(currentLogin());
        entity.setUpdateTime(now);
        DataQualityWorkOrder saved = workOrderRepository.save(entity);
        writeLog(
            saved,
            DataQualityWorkOrderLog.ACTION_REOPEN,
            from,
            saved.getStatus(),
            currentLogin(),
            defaultComment(action.comment(), "重新打开工单"),
            now
        );
        return toDto(saved, true);
    }

    public void delete(String id) {
        DataQualityWorkOrder entity = workOrderRepository
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "质量工单不存在: " + id));
        if (!(isManager() || isSameUser(entity.getReporter()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只有发起人或质量工单管理员可以删除工单");
        }
        logRepository.deleteByOrderId(id);
        workOrderRepository.deleteById(id);
        LOG.info("删除质量工单 {}", id);
    }

    @Transactional(readOnly = true)
    public DataQualityWorkOrderSummaryDTO summary() {
        List<DataQualityWorkOrder> all = workOrderRepository.findAll();
        ZonedDateTime now = ZonedDateTime.now();
        String login = SecurityUtils.getCurrentUserLogin().orElse(null);
        long pending = 0;
        long assigned = 0;
        long processing = 0;
        long pendingVerify = 0;
        long closed = 0;
        long cancelled = 0;
        long overdue = 0;
        long myPending = 0;
        long closedDurationMinutes = 0;
        long closedWithDuration = 0;
        Map<String, Long> bySeverity = new LinkedHashMap<>();
        for (String severity : SEVERITY_ORDER) {
            bySeverity.put(severity, 0L);
        }
        for (DataQualityWorkOrder order : all) {
            switch (order.getStatus()) {
                case DataQualityWorkOrder.STATUS_PENDING -> pending++;
                case DataQualityWorkOrder.STATUS_ASSIGNED -> assigned++;
                case DataQualityWorkOrder.STATUS_PROCESSING -> processing++;
                case DataQualityWorkOrder.STATUS_PENDING_VERIFY -> pendingVerify++;
                case DataQualityWorkOrder.STATUS_CLOSED -> closed++;
                case DataQualityWorkOrder.STATUS_CANCELLED -> cancelled++;
                default -> {}
            }
            if (order.isOpen() && order.getDueTime() != null && order.getDueTime().isBefore(now)) {
                overdue++;
            }
            if (
                login != null &&
                order.getAssignee() != null &&
                order.getAssignee().equalsIgnoreCase(login) &&
                (DataQualityWorkOrder.STATUS_ASSIGNED.equals(order.getStatus()) ||
                    DataQualityWorkOrder.STATUS_PROCESSING.equals(order.getStatus()) ||
                    DataQualityWorkOrder.STATUS_PENDING_VERIFY.equals(order.getStatus()))
            ) {
                myPending++;
            }
            if (order.getSeverity() != null) {
                bySeverity.merge(order.getSeverity(), 1L, Long::sum);
            }
            if (order.getResolveTime() != null && order.getCreateTime() != null) {
                closedDurationMinutes += Math.max(0, Duration.between(order.getCreateTime(), order.getResolveTime()).toMinutes());
                closedWithDuration++;
            }
        }
        Double avgResolveHours = closedWithDuration == 0
            ? null
            : Math.round((closedDurationMinutes / 60.0 / closedWithDuration) * 10.0) / 10.0;
        return new DataQualityWorkOrderSummaryDTO(
            all.size(),
            pending,
            assigned,
            processing,
            pendingVerify,
            closed,
            cancelled,
            overdue,
            myPending,
            avgResolveHours,
            bySeverity
        );
    }

    @Transactional(readOnly = true)
    public List<DataQualityWorkOrderUserOptionDTO> candidates() {
        return tenantUserOptionService
            .listCurrentTenantUsers()
            .stream()
            .map(user ->
                new DataQualityWorkOrderUserOptionDTO(user.login(), user.firstName(), user.lastName(), user.displayName())
            )
            .toList();
    }

    private DataQualityWorkOrder requireOpenOrder(String id, String actionLabel) {
        DataQualityWorkOrder entity = workOrderRepository
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "质量工单不存在: " + id));
        if (!entity.isOpen()) {
            throw new IllegalArgumentException("工单已" + statusLabel(entity.getStatus()) + "，不能" + actionLabel);
        }
        return entity;
    }

    private DataQualityWorkOrder requireStatus(String id, String expected, String actionLabel) {
        DataQualityWorkOrder entity = requireOpenOrder(id, actionLabel);
        if (!expected.equals(entity.getStatus())) {
            throw new IllegalArgumentException(
                "工单当前状态为「" + statusLabel(entity.getStatus()) + "」，不能" + actionLabel
            );
        }
        return entity;
    }

    private void validateCreate(DataQualityWorkOrderDTO dto) {
        if (!hasText(dto.title())) {
            throw new IllegalArgumentException("请填写工单标题");
        }
        if (dto.title().trim().length() > 255) {
            throw new IllegalArgumentException("工单标题不能超过 255 个字符");
        }
        if (!hasText(dto.description())) {
            throw new IllegalArgumentException("请填写质量问题描述");
        }
        if (dto.description().trim().length() > 4000) {
            throw new IllegalArgumentException("问题描述不能超过 4000 个字符");
        }
        if (!hasText(dto.assetNodeId())) {
            throw new IllegalArgumentException("请选择资产目录中的资产");
        }
        normalizeEnum(dto.severity(), SEVERITIES, "严重级别", "MEDIUM");
        normalizeEnum(dto.source(), SOURCES, "工单来源", DataQualityWorkOrder.SOURCE_ASSET_CATALOG);
    }

    private AssetSnapshot resolveAsset(String assetNodeId) {
        DataMapNodeDTO node = dataMapQueryService
            .findNode(assetNodeId.trim())
            .orElseThrow(() -> new IllegalArgumentException("资产不存在或已被移除: " + assetNodeId));
        AssetCatalogAttribute attributes = attributeRepository.findFirstByAssetNodeId(assetNodeId.trim()).orElse(null);
        String owner = attributes == null ? null : trimToNull(attributes.getOwner());
        String steward = attributes == null ? null : trimToNull(attributes.getSteward());
        return new AssetSnapshot(
            node.type(),
            node.id(),
            firstNonBlank(node.name(), node.qualifiedName(), node.id()),
            buildAssetPath(node),
            owner,
            steward
        );
    }

    private String buildAssetPath(DataMapNodeDTO node) {
        List<String> parts = new ArrayList<>();
        if (hasText(node.dataSourceName())) {
            parts.add(node.dataSourceName().trim());
        }
        if (hasText(node.schema())) {
            parts.add(node.schema().trim());
        }
        if (hasText(node.table())) {
            parts.add(node.table().trim());
        }
        if (DataMapAssetTypes.COLUMN.equals(node.type()) && hasText(node.name())) {
            parts.add(node.name().trim());
        }
        if (parts.isEmpty()) {
            return firstNonBlank(node.qualifiedName(), node.name(), node.id());
        }
        return String.join(" / ", parts);
    }

    private String resolveVerifier(String requested, String owner, String steward, String assignee, String reporter) {
        String verifier = trimToNull(requested);
        if (verifier != null) {
            return verifier;
        }
        if (owner != null && !owner.equalsIgnoreCase(assignee)) {
            return owner;
        }
        if (steward != null && !steward.equalsIgnoreCase(assignee)) {
            return steward;
        }
        if (reporter != null && !reporter.equalsIgnoreCase(assignee)) {
            return reporter;
        }
        return null;
    }

    private ZonedDateTime defaultDueTime(String severity) {
        int hours =
            switch (severity == null ? "MEDIUM" : severity) {
                case "CRITICAL" -> 24;
                case "HIGH" -> 72;
                case "LOW" -> 24 * 14;
                default -> 24 * 7;
            };
        return ZonedDateTime.now().plusHours(hours);
    }

    private synchronized String nextOrderNo() {
        String prefix = "QO" + LocalDate.now().format(ORDER_DATE) + "-";
        List<String> latest = workOrderRepository.findLatestOrderNos(prefix, PageRequest.of(0, 1));
        int sequence = 1;
        if (!latest.isEmpty()) {
            String previous = latest.get(0);
            if (previous != null && previous.length() > prefix.length()) {
                try {
                    sequence = Integer.parseInt(previous.substring(prefix.length())) + 1;
                } catch (NumberFormatException ignored) {
                    sequence = 1;
                }
            }
        }
        return prefix + String.format("%04d", sequence);
    }

    private void writeLog(
        DataQualityWorkOrder order,
        String action,
        String fromStatus,
        String toStatus,
        String operator,
        String comment,
        ZonedDateTime now
    ) {
        DataQualityWorkOrderLog log = new DataQualityWorkOrderLog();
        log.setTenantId(order.getTenantId());
        log.setOrderId(order.getId());
        log.setAction(action);
        log.setFromStatus(fromStatus);
        log.setToStatus(toStatus);
        log.setOperator(operator);
        log.setComment(comment);
        log.setCreateTime(now);
        logRepository.save(log);
    }

    private DataQualityWorkOrderDTO toDto(DataQualityWorkOrder entity, boolean includeLogs) {
        ZonedDateTime now = ZonedDateTime.now();
        boolean overdue =
            entity.getDueTime() != null && entity.isOpen() && entity.getDueTime().isBefore(now);
        Long ageHours = entity.getCreateTime() == null
            ? null
            : Math.max(
                0,
                Duration.between(entity.getCreateTime(), entity.getCloseTime() == null ? now : entity.getCloseTime()).toHours()
            );
        List<DataQualityWorkOrderLogDTO> logs = includeLogs
            ? logRepository.findByOrderIdOrderByCreateTimeAsc(entity.getId()).stream().map(this::toLogDto).toList()
            : null;
        return new DataQualityWorkOrderDTO(
            entity.getId(),
            entity.getOrderNo(),
            entity.getTitle(),
            entity.getDescription(),
            entity.getAssetType(),
            entity.getAssetNodeId(),
            entity.getAssetName(),
            entity.getAssetPath(),
            entity.getDataOwner(),
            entity.getDataSteward(),
            entity.getSeverity(),
            entity.getSource(),
            entity.getSourceRefId(),
            entity.getSourceRefName(),
            entity.getSourceRefKey(),
            entity.getStatus(),
            entity.getAssignee(),
            entity.getVerifier(),
            entity.getReporter(),
            entity.getDueTime(),
            entity.getAssignTime(),
            entity.getAcceptTime(),
            entity.getSubmitTime(),
            entity.getResolveTime(),
            entity.getCloseTime(),
            entity.getRootCause(),
            entity.getFixAction(),
            entity.getVerifyComment(),
            entity.getCreateTime(),
            entity.getUpdateTime(),
            entity.getCreater(),
            entity.getUpdater(),
            overdue,
            ageHours,
            logs
        );
    }

    private DataQualityWorkOrderLogDTO toLogDto(DataQualityWorkOrderLog log) {
        return new DataQualityWorkOrderLogDTO(
            log.getId(),
            log.getOrderId(),
            log.getAction(),
            log.getFromStatus(),
            log.getToStatus(),
            log.getOperator(),
            log.getComment(),
            log.getCreateTime()
        );
    }

    private void requireManage(DataQualityWorkOrder order) {
        if (!(isManager() || isSameUser(order.getReporter()) || isSameUser(order.getDataOwner()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只有工单发起人、数据负责人或质量工单管理员可以执行该操作");
        }
    }

    private void requireProcessActor(DataQualityWorkOrder order) {
        if (!(isManager() || isSameUser(order.getAssignee()) || isSameUser(order.getDataSteward()) || isSameUser(order.getDataOwner()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只有工单处理人、数据权责人或质量工单管理员可以处理该工单");
        }
    }

    private void requireVerifyActor(DataQualityWorkOrder order) {
        if (!(isManager() || isSameUser(order.getVerifier()) || isSameUser(order.getDataOwner()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只有复核人、数据负责人或质量工单管理员可以复核该工单");
        }
    }

    private boolean isManager() {
        return SecurityUtils.hasCurrentUserAnyOfAuthorities(
            AuthoritiesConstants.ADMIN,
            AuthoritiesConstants.TENANT_ADMIN,
            AuthoritiesConstants.DATA_QUALITY_MANAGER
        );
    }

    private boolean isSameUser(String value) {
        String login = SecurityUtils.getCurrentUserLogin().orElse(null);
        return value != null && login != null && value.equalsIgnoreCase(login);
    }

    private String currentLogin() {
        return SecurityUtils.getCurrentUserLogin().orElse("system");
    }

    private static String statusLabel(String status) {
        if (status == null) {
            return "未知";
        }
        return STATUS_LABELS.getOrDefault(status, status);
    }

    private static String normalizeEnum(String value, Set<String> allowed, String label, String fallback) {
        String normalized = trimToNull(value);
        if (normalized == null) {
            return fallback;
        }
        normalized = normalized.toUpperCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new IllegalArgumentException(label + "取值不合法: " + value);
        }
        return normalized;
    }

    private static List<String> splitCsv(String value) {
        return Arrays.stream(value.split(","))
            .map(String::trim)
            .filter(item -> !item.isEmpty())
            .map(item -> item.toUpperCase(Locale.ROOT))
            .toList();
    }

    private static String defaultComment(String value, String fallback) {
        String trimmed = trimToNull(value);
        return trimmed == null ? fallback : trimmed;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record AssetSnapshot(
        String assetType,
        String assetNodeId,
        String assetName,
        String assetPath,
        String owner,
        String steward
    ) {}
}
