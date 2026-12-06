package com.data.datafusion.security;

import com.data.datafusion.service.dto.TenantDTO;
import java.util.List;
import java.util.Optional;

/**
 * 当前用户租户解析扩展点。
 *
 * <p>平台默认只解析预置单租户；企业模块可注册 {@code @Primary} 实现，恢复多租户选择。</p>
 */
public interface CurrentTenantResolver {

    /** 解析当前用户的默认租户；没有可用租户时返回空。 */
    Optional<TenantDTO> resolveTenant(Long userId);

    /** 当前用户可访问的租户列表。 */
    List<TenantDTO> availableTenants(Long userId);

    /** 是否支持多租户切换。 */
    boolean supportsMultipleTenants();
}
