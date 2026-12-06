package com.data.datafusion.web.rest;

import com.data.datafusion.security.SecurityUtils;
import com.data.datafusion.domain.Tenant;
import com.data.datafusion.repository.TenantRepository;
import com.data.datafusion.service.dto.TenantDTO;
import com.data.datafusion.service.mapper.TenantMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller exposing the current tenant context for the tenant settings page.
 */
@RestController
@RequestMapping("/api/tenant-settings")
@PreAuthorize("hasAnyAuthority('ROLE_ADMIN','ROLE_TENANT_ADMIN')")
public class TenantSettingsResource {

    private static final Logger LOG = LoggerFactory.getLogger(TenantSettingsResource.class);

    private final TenantRepository tenantRepository;

    private final TenantMapper tenantMapper;

    public TenantSettingsResource(TenantRepository tenantRepository, TenantMapper tenantMapper) {
        this.tenantRepository = tenantRepository;
        this.tenantMapper = tenantMapper;
    }

    /**
     * {@code GET /tenant-settings/context} : current tenant id / code / name.
     *
     * @return the current tenant context, values may be null when unavailable.
     */
    @GetMapping("/context")
    public ResponseEntity<Map<String, Object>> getContext() {
        LOG.debug("REST request to get current tenant context");
        Long tenantId = SecurityUtils.getCurrentTenantId().orElse(null);
        String tenantCode = SecurityUtils.getCurrentTenantCode().orElse(null);

        Optional<Tenant> tenantEntity = Optional.empty();
        if (tenantCode != null && !tenantCode.isBlank()) {
            tenantEntity = tenantRepository.findByCode(tenantCode);
        }
        if (tenantEntity.isEmpty() && tenantId != null) {
            tenantEntity = tenantRepository.findById(tenantId);
        }
        Optional<TenantDTO> tenant = tenantEntity.map(tenantMapper::toDto);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tenantId", tenant.map(TenantDTO::getId).orElse(tenantId));
        result.put("tenantCode", tenant.map(TenantDTO::getCode).orElse(tenantCode));
        result.put("tenantName", tenant.map(TenantDTO::getName).orElse(null));
        return ResponseEntity.ok(result);
    }
}
