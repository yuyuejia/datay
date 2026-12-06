package com.data.datafusion.module;

import com.data.datafusion.extension.FeatureGate;
import java.util.Map;

/**
 * 默认特性门。仅放行平台命名空间，其他特性一律拒绝。
 *
 * <p>外部模块可通过自己的 {@code @Primary FeatureGate} 覆盖本实现；平台代码不感知 License。</p>
 */
public class CommunityFeatureGate implements FeatureGate {

    public static final String COMMUNITY_PREFIX = "community.";

    @Override
    public boolean isEnabled(String feature) {
        return feature == null || feature.isBlank() || feature.startsWith(COMMUNITY_PREFIX);
    }

    @Override
    public String edition() {
        return "COMMUNITY";
    }

    @Override
    public String status() {
        return "COMMUNITY";
    }

    @Override
    public Map<String, Boolean> features() {
        return Map.of();
    }

    @Override
    public Map<String, Object> limits() {
        return Map.of();
    }
}
