package com.data.datafusion.service.dto;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 数据比对补偿请求。
 */
public class DataCompareCompensationRequest implements Serializable {

    private Integer tableIndex = 0;

    /** ONLY_LEFT / ONLY_RIGHT / VALUE_DIFF */
    private String diffType;

    /** LEFT_TO_RIGHT / RIGHT_TO_LEFT */
    private String direction = "LEFT_TO_RIGHT";

    /** ROWS / ALL */
    private String selectionMode = "ROWS";

    /** ROWS 模式下选中的结果文件数据行号。 */
    private List<Long> rowIds = new ArrayList<>();

    /** 幂等请求标识，同一次确认重复提交时复用已有执行记录。 */
    private String requestId;

    public Integer getTableIndex() {
        return tableIndex;
    }

    public void setTableIndex(Integer tableIndex) {
        this.tableIndex = tableIndex;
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

    public String getSelectionMode() {
        return selectionMode;
    }

    public void setSelectionMode(String selectionMode) {
        this.selectionMode = selectionMode;
    }

    public List<Long> getRowIds() {
        return rowIds;
    }

    public void setRowIds(List<Long> rowIds) {
        this.rowIds = rowIds == null ? new ArrayList<>() : rowIds;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }
}
