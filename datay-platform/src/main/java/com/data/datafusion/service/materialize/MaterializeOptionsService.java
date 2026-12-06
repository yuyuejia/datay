package com.data.datafusion.service.materialize;

import com.data.datafusion.service.dto.MaterializeOptionDTO;
import com.data.metadata.TableMeta;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 按数据源类型分发物化配置。
 */
@Service
public class MaterializeOptionsService {

    private final Map<String, MaterializeOptionsProvider> providers = new HashMap<>();

    public MaterializeOptionsService(List<MaterializeOptionsProvider> providers) {
        for (MaterializeOptionsProvider provider : providers) {
            this.providers.put(provider.dbType().toLowerCase(Locale.ROOT), provider);
        }
    }

    public boolean supports(String dbType) {
        return provider(dbType) != null;
    }

    public List<MaterializeOptionDTO> describe(String dbType) {
        MaterializeOptionsProvider provider = provider(dbType);
        return provider == null ? List.of() : provider.describe();
    }

    /**
     * 把配置写入表元数据；未支持的数据源忽略配置，保持原有建表行为。
     */
    public void apply(String dbType, TableMeta tableMeta, Map<String, String> options) {
        MaterializeOptionsProvider provider = provider(dbType);
        if (provider != null) {
            provider.apply(tableMeta, options);
        }
    }

    private MaterializeOptionsProvider provider(String dbType) {
        return dbType == null ? null : providers.get(dbType.toLowerCase(Locale.ROOT));
    }
}
