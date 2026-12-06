package com.data.datafusion.service.dto;

import java.io.Serializable;

/**
 * 物化配置项的可选值。
 */
public class MaterializeOptionChoiceDTO implements Serializable {

    private String value;
    private String label;

    public MaterializeOptionChoiceDTO() {}

    public MaterializeOptionChoiceDTO(String value, String label) {
        this.value = value;
        this.label = label;
    }

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        this.value = value;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }
}
