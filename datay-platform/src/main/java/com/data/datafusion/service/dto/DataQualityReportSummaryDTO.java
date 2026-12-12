package com.data.datafusion.service.dto;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 质量报告汇总指标。
 */
public class DataQualityReportSummaryDTO implements Serializable {

    private Integer totalTasks = 0;

    private Integer executedTasks = 0;

    private Integer passTasks = 0;

    private Integer warnTasks = 0;

    private Integer failTasks = 0;

    private Integer notRunTasks = 0;

    private Integer totalRules = 0;

    private Integer passRules = 0;

    private Integer warnRules = 0;

    private Integer failRules = 0;

    private Long checkedRows = 0L;

    private Long invalidRows = 0L;

    private Double passRate = 0.0D;

    /** 六维度通过率：完整性、准确性、一致性、时效性、唯一性、有效性。 */
    private List<DataQualityDimensionDTO> dimensions = new ArrayList<>();

    public Integer getTotalTasks() {
        return totalTasks;
    }

    public void setTotalTasks(Integer totalTasks) {
        this.totalTasks = totalTasks;
    }

    public Integer getExecutedTasks() {
        return executedTasks;
    }

    public void setExecutedTasks(Integer executedTasks) {
        this.executedTasks = executedTasks;
    }

    public Integer getPassTasks() {
        return passTasks;
    }

    public void setPassTasks(Integer passTasks) {
        this.passTasks = passTasks;
    }

    public Integer getWarnTasks() {
        return warnTasks;
    }

    public void setWarnTasks(Integer warnTasks) {
        this.warnTasks = warnTasks;
    }

    public Integer getFailTasks() {
        return failTasks;
    }

    public void setFailTasks(Integer failTasks) {
        this.failTasks = failTasks;
    }

    public Integer getNotRunTasks() {
        return notRunTasks;
    }

    public void setNotRunTasks(Integer notRunTasks) {
        this.notRunTasks = notRunTasks;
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

    public Long getCheckedRows() {
        return checkedRows;
    }

    public void setCheckedRows(Long checkedRows) {
        this.checkedRows = checkedRows;
    }

    public Long getInvalidRows() {
        return invalidRows;
    }

    public void setInvalidRows(Long invalidRows) {
        this.invalidRows = invalidRows;
    }

    public Double getPassRate() {
        return passRate;
    }

    public void setPassRate(Double passRate) {
        this.passRate = passRate;
    }

    public List<DataQualityDimensionDTO> getDimensions() {
        return dimensions;
    }

    public void setDimensions(List<DataQualityDimensionDTO> dimensions) {
        this.dimensions = dimensions == null ? new ArrayList<>() : dimensions;
    }
}
