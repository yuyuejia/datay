package com.data.datafusion.extension;

import java.util.Collections;
import java.util.Map;

/**
 * 特性开关契约。
 *
 * <p>默认实现只放行基础特性；授权实现由签名 License 驱动。
 * 平台通过该接口生成 {@code /api/features}，扩展模块通过 {@code @RequiresFeature} 做服务端校验。</p>
 */
public interface FeatureGate {

    /** 指定特性是否启用。 */
    boolean isEnabled(String feature);

    /** 当前版本标识，默认实现为 {@code COMMUNITY}。 */
    default String edition() {
        return Edition.COMMUNITY.name();
    }

    /** License 状态，例如 COMMUNITY / ACTIVE / GRACE / EXPIRED / DEV。 */
    default String status() {
        return "COMMUNITY";
    }

    /** 当前已授权特性快照，供前端菜单过滤。 */
    default Map<String, Boolean> features() {
        return Collections.emptyMap();
    }

    /** 配额限制快照，例如节点数、租户数。 */
    default Map<String, Object> limits() {
        return Collections.emptyMap();
    }

    /** License 到期时间（ISO-8601），无则返回 null。 */
    default String expiresAt() {
        return null;
    }
}
