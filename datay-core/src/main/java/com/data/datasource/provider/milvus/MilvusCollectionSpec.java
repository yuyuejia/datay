package com.data.datasource.provider.milvus;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Milvus 自动建集合所需的 schema 描述。
 */
public class MilvusCollectionSpec {

    private String primaryKeyField = "chunk_id";
    private String primaryKeyType = "VARCHAR";
    private boolean autoId = false;
    private String vectorField = "embedding";
    private int dimension;
    private String metricType = "COSINE";
    private String indexType = "AUTOINDEX";
    private boolean enableDynamicField = true;
    private int varcharMaxLength = 65535;
    private Map<String, String> scalarFields = new LinkedHashMap<>();

    public String getPrimaryKeyField() {
        return primaryKeyField;
    }

    public void setPrimaryKeyField(String primaryKeyField) {
        this.primaryKeyField = primaryKeyField;
    }

    public String getPrimaryKeyType() {
        return primaryKeyType;
    }

    public void setPrimaryKeyType(String primaryKeyType) {
        this.primaryKeyType = primaryKeyType;
    }

    public boolean isAutoId() {
        return autoId;
    }

    public void setAutoId(boolean autoId) {
        this.autoId = autoId;
    }

    public String getVectorField() {
        return vectorField;
    }

    public void setVectorField(String vectorField) {
        this.vectorField = vectorField;
    }

    public int getDimension() {
        return dimension;
    }

    public void setDimension(int dimension) {
        this.dimension = dimension;
    }

    public String getMetricType() {
        return metricType;
    }

    public void setMetricType(String metricType) {
        this.metricType = metricType;
    }

    public String getIndexType() {
        return indexType;
    }

    public void setIndexType(String indexType) {
        this.indexType = indexType;
    }

    public boolean isEnableDynamicField() {
        return enableDynamicField;
    }

    public void setEnableDynamicField(boolean enableDynamicField) {
        this.enableDynamicField = enableDynamicField;
    }

    public int getVarcharMaxLength() {
        return varcharMaxLength;
    }

    public void setVarcharMaxLength(int varcharMaxLength) {
        this.varcharMaxLength = varcharMaxLength;
    }

    public Map<String, String> getScalarFields() {
        return scalarFields;
    }

    public void setScalarFields(Map<String, String> scalarFields) {
        this.scalarFields = scalarFields == null ? new LinkedHashMap<>() : scalarFields;
    }
}
