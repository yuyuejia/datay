package com.data.datafusion.extension;

import java.util.Collections;
import java.util.List;

/**
 * DataY 模块契约。
 *
 * <p>扩展功能以模块为单位装配：每个模块声明自己的标识、版本、最低版本要求、
 * 特性码和权限点。模块实现通常由 Spring Boot 自动配置注册为 Bean，
 * 平台通过 {@code ModuleRegistry} 汇总后暴露给管理端和诊断接口。</p>
 *
 * <p>该接口属于跨仓库公开契约，发布后遵循 minor 兼容策略；新增方法必须提供默认实现。</p>
 */
public interface DataYModule {

    /** 模块唯一标识，例如 {@code datasource}、{@code governance}。 */
    String id();

    /** 模块显示名称。 */
    String name();

    /** 模块版本，建议与制品版本一致。 */
    String version();

    /** 模块要求的最低版本。默认模块返回 {@link Edition#COMMUNITY}。 */
    default Edition minimumEdition() {
        return Edition.COMMUNITY;
    }

    /** 模块包含的特性码，例如 {@code governance.catalog}。 */
    default List<String> features() {
        return Collections.emptyList();
    }

    /** 模块使用的权限点，例如 {@code ROLE_ENT_GOVERNANCE}。 */
    default List<String> authorities() {
        return Collections.emptyList();
    }

    /** 模块装配顺序，值越小越先装配。 */
    default int order() {
        return 100;
    }

    /** 依赖的模块 id；用于启动时诊断装配顺序。 */
    default List<String> requiredModules() {
        return Collections.emptyList();
    }

    /** 模块描述，供诊断接口展示。 */
    default String description() {
        return "";
    }
}
