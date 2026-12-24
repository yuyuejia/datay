package com.data.datafusion.service.dto;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 数据比对补偿 SQL 预览。
 */
public class DataCompareCompensationPreviewDTO implements Serializable {

    private String action;

    private String diffType;

    private String direction;

    private String sourceSide;

    private String targetSide;

    private String sourceDataSourceName;

    private String targetDataSourceName;

    private String sourceSchema;

    private String targetSchema;

    private String sourceTable;

    private String targetTable;

    private String selectionMode;

    private Long totalCount;

    private boolean truncatedStatements;

    private List<Map<String, Object>> statements = new ArrayList<>();

    private List<String> warnings = new ArrayList<>();

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public String getDiffType() {
        return diffType;
    }

    public void setDiffType(String diffType) {
        this.diffType = diffType;
    }

    public String getDirection() {
        return direction;
    }

    public void setDirection(String direction) {
        this.direction = direction;
    }

    public String getSourceSide() {
        return sourceSide;
    }

    public void setSourceSide(String sourceSide) {
        this.sourceSide = sourceSide;
    }

    public String getTargetSide() {
        return targetSide;
    }

    public void setTargetSide(String targetSide) {
        this.targetSide = targetSide;
    }

    public String getSourceDataSourceName() {
        return sourceDataSourceName;
    }

    public void setSourceDataSourceName(String sourceDataSourceName) {
        this.sourceDataSourceName = sourceDataSourceName;
    }

    public String getTargetDataSourceName() {
        return targetDataSourceName;
    }

    public void setTargetDataSourceName(String targetDataSourceName) {
        this.targetDataSourceName = targetDataSourceName;
    }

    public String getSourceSchema() {
        return sourceSchema;
    }

    public void setSourceSchema(String sourceSchema) {
        this.sourceSchema = sourceSchema;
    }

    public String getTargetSchema() {
        return targetSchema;
    }

    public void setTargetSchema(String targetSchema) {
        this.targetSchema = targetSchema;
    }

    public String getSourceTable() {
        return sourceTable;
    }

    public void setSourceTable(String sourceTable) {
        this.sourceTable = sourceTable;
    }

    public String getTargetTable() {
        return targetTable;
    }

    public void setTargetTable(String targetTable) {
        this.targetTable = targetTable;
    }

    public String getSelectionMode() {
        return selectionMode;
    }

    public void setSelectionMode(String selectionMode) {
        this.selectionMode = selectionMode;
    }

    public Long getTotalCount() {
        return totalCount;
    }

    public void setTotalCount(Long totalCount) {
        this.totalCount = totalCount;
    }

    public boolean isTruncatedStatements() {
        return truncatedStatements;
    }

    public void setTruncatedStatements(boolean truncatedStatements) {
        this.truncatedStatements = truncatedStatements;
    }

    public List<Map<String, Object>> getStatements() {
        return statements;
    }

    public void setStatements(List<Map<String, Object>> statements) {
        this.statements = statements;
    }

    public List<String> getWarnings() {
        return warnings;
    }

    public void setWarnings(List<String> warnings) {
        this.warnings = warnings;
    }
}
