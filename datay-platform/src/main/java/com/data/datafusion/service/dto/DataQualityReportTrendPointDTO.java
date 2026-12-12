package com.data.datafusion.service.dto;

import java.io.Serializable;

/**
 * 质量报告趋势点，按天聚合。
 */
public class DataQualityReportTrendPointDTO implements Serializable {

    private String date;

    private Integer totalTasks = 0;

    private Integer passTasks = 0;

    private Integer warnTasks = 0;

    private Integer failTasks = 0;

    private Double passRate = 0.0D;

    private Integer failedRules = 0;

    public String getDate() {
        return date;
    }

    public void setDate(String date) {
        this.date = date;
    }

    public Integer getTotalTasks() {
        return totalTasks;
    }

    public void setTotalTasks(Integer totalTasks) {
        this.totalTasks = totalTasks;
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

    public Double getPassRate() {
        return passRate;
    }

    public void setPassRate(Double passRate) {
        this.passRate = passRate;
    }

    public Integer getFailedRules() {
        return failedRules;
    }

    public void setFailedRules(Integer failedRules) {
        this.failedRules = failedRules;
    }
}
