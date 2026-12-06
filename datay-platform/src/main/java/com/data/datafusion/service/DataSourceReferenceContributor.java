package com.data.datafusion.service;

import com.data.datafusion.service.dto.DataSourceReferenceDTO;

import java.util.Map;

/**
 * 数据源引用扩展点。
 *
 * <p>业务模块可以贡献额外的数据源引用，平台核心不直接依赖业务领域类。</p>
 */
public interface DataSourceReferenceContributor {

    /**
     * 贡献数据源引用。
     *
     * @param dataSourceId 数据源 ID
     * @param references   引用集合，key 由实现决定，通常使用类型 + ID
     */
    void contribute(String dataSourceId, Map<String, DataSourceReferenceDTO> references);
}
