package com.data.datafusion.security;

import com.data.datafusion.domain.Tenant;
import com.data.datafusion.repository.TenantRepository;
import com.data.datafusion.service.dto.TenantDTO;
import com.data.datafusion.service.mapper.TenantMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 单租户解析：固定使用数据库中的内置系统租户。
 *
 * <p>社区版不提供租户创建、切换和管理入口；所有用户都归属该预置租户。</p>
 */
@Component
public class SingleTenantResolver implements CurrentTenantResolver {

    static final long PRESET_TENANT_ID = 0L;
    static final String PRESET_TENANT_CODE = "system";

    private final TenantRepository tenantRepository;
    private final TenantMapper tenantMapper;

    public SingleTenantResolver(TenantRepository tenantRepository, TenantMapper tenantMapper) {
        this.tenantRepository = tenantRepository;
        this.tenantMapper = tenantMapper;
    }

    @Override
    public Optional<TenantDTO> resolveTenant(Long userId) {
        return presetTenant().map(tenantMapper::toDto);
    }

    @Override
    public List<TenantDTO> availableTenants(Long userId) {
        return resolveTenant(userId).map(List::of).orElse(List.of());
    }

    @Override
    public boolean supportsMultipleTenants() {
        return false;
    }

    private Optional<Tenant> presetTenant() {
        return tenantRepository.findById(PRESET_TENANT_ID).or(() -> tenantRepository.findByCode(PRESET_TENANT_CODE));
    }
}
