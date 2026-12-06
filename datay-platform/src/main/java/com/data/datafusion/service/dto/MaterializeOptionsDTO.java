package com.data.datafusion.service.dto;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

/**
 * 某个数据源支持的物化配置项及当前取值。
 */
public class MaterializeOptionsDTO implements Serializable {

    private String dbType;
    private List<MaterializeOptionDTO> options;
    private Map<String, String> values;

    public String getDbType() {
        return dbType;
    }

    public void setDbType(String dbType) {
        this.dbType = dbType;
    }

    public List<MaterializeOptionDTO> getOptions() {
        return options;
    }

    public void setOptions(List<MaterializeOptionDTO> options) {
        this.options = options;
    }

    public Map<String, String> getValues() {
        return values;
    }

    public void setValues(Map<String, String> values) {
        this.values = values;
    }
}
