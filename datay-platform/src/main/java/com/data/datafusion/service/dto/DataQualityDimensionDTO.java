package com.data.datafusion.service.dto;

import java.io.Serializable;

/**
 * 质量报告中的单个维度通过率。
 */
public class DataQualityDimensionDTO implements Serializable {

    private String dimension;

    private String label;

    private Integer totalRules = 0;

    private Integer passRules = 0;

    private Integer warnRules = 0;

    private Integer failRules = 0;

    private Double passRate;

    private Boolean covered = Boolean.FALSE;

    public String getDimension() {
        return dimension;
    }

    public void setDimension(String dimension) {
        this.dimension = dimension;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public Integer getTotalRules() {
        return totalRules;
    }

    public void setTotalRules(Integer totalRules) {
        this.totalRules = totalRules;
    }

    public Integer getPassRules() {
        return passRules;
    }

    public void setPassRules(Integer passRules) {
        this.passRules = passRules;
    }

    public Integer getWarnRules() {
        return warnRules;
    }

    public void setWarnRules(Integer warnRules) {
        this.warnRules = warnRules;
    }

    public Integer getFailRules() {
        return failRules;
    }

    public void setFailRules(Integer failRules) {
        this.failRules = failRules;
    }

    public Double getPassRate() {
        return passRate;
    }

    public void setPassRate(Double passRate) {
        this.passRate = passRate;
    }

    public Boolean getCovered() {
        return covered;
    }

    public void setCovered(Boolean covered) {
        this.covered = covered;
    }
}
