package com.data.datafusion.service.dto;

import java.io.Serializable;
import java.util.Arrays;
import java.util.List;

/**
 * 数据库特定的物化配置项定义，前端据此动态渲染表单。
 */
public class MaterializeOptionDTO implements Serializable {

    /** 提交时使用的配置键，例如 doris.buckets。 */
    private String key;
    private String label;
    /** select / number / switch / text / textarea / fields。 */
    private String type;
    private String defaultValue;
    private List<MaterializeOptionChoiceDTO> choices;
    /** type=fields 时是否多选。 */
    private Boolean multiple;
    private String description;
    private String group;
    private String placeholder;
    private Integer min;
    private Integer max;
    /** 联动显示：当 visibleWhenKey 的值命中 visibleWhenValues 时才展示。 */
    private String visibleWhenKey;
    private List<String> visibleWhenValues;

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getDefaultValue() {
        return defaultValue;
    }

    public void setDefaultValue(String defaultValue) {
        this.defaultValue = defaultValue;
    }

    public List<MaterializeOptionChoiceDTO> getChoices() {
        return choices;
    }

    public void setChoices(List<MaterializeOptionChoiceDTO> choices) {
        this.choices = choices;
    }

    public Boolean getMultiple() {
        return multiple;
    }

    public void setMultiple(Boolean multiple) {
        this.multiple = multiple;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getGroup() {
        return group;
    }

    public void setGroup(String group) {
        this.group = group;
    }

    public String getPlaceholder() {
        return placeholder;
    }

    public void setPlaceholder(String placeholder) {
        this.placeholder = placeholder;
    }

    public Integer getMin() {
        return min;
    }

    public void setMin(Integer min) {
        this.min = min;
    }

    public Integer getMax() {
        return max;
    }

    public void setMax(Integer max) {
        this.max = max;
    }

    public String getVisibleWhenKey() {
        return visibleWhenKey;
    }

    public void setVisibleWhenKey(String visibleWhenKey) {
        this.visibleWhenKey = visibleWhenKey;
    }

    public List<String> getVisibleWhenValues() {
        return visibleWhenValues;
    }

    public void setVisibleWhenValues(List<String> visibleWhenValues) {
        this.visibleWhenValues = visibleWhenValues;
    }

    public MaterializeOptionDTO withVisibleWhen(String key, String... values) {
        this.visibleWhenKey = key;
        this.visibleWhenValues = Arrays.asList(values);
        return this;
    }
}
