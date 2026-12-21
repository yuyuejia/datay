package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.data.job.ComponentField;
import com.data.job.ComponentFieldType;
import com.data.job.ComponentRegister;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;

/**
 * 记录拆分组件。
 *
 * <p>仅支持 {@code JSON_ARRAY} 数据格式：按数组元素拆分为多个 FlowFile，
 * 可通过 {@code batchSize} 控制每个输出 FlowFile 包含的元素数量，默认 {@code 1}。
 * 例如设置为 {@code 10} 时，每 10 个元素合并为一个 FlowFile 输出。</p>
 *
 * <p>其他数据格式（{@code TEXT}、{@code CSV}、{@code JSON_OBJECT}、{@code BINARY} 等）
 * 暂不支持拆分，原样透传给下游。</p>
 *
 * <p>每个输出 FlowFile 会复制上游属性，并写入 {@code _recordIndex}（当前 FlowFile
 * 第一条记录从 0 开始的序号）、{@code _recordTotal}（本次拆分的记录总数）和
 * {@code _recordCount}（当前 FlowFile 包含的记录数量）。</p>
 *
 * <p>配置示例：
 * <pre>
 * {
 *   ".name": "SplitRecord",
 *   "batchSize": 1
 * }
 * </pre>
 */
@ComponentRegister(
    value = "SplitRecord",
    name = "记录拆分",
    group = "数据处理",
    desc = "将 JSON_ARRAY 数据按元素拆分并按批输出多个 FlowFile，其他数据格式原样透传。",
    order = 23
)
public class SplitRecord extends FlowComponent {

    /** 每个输出 FlowFile 包含的记录数量，默认 1。 */
    @ComponentField(
        label = "每批记录数",
        type = ComponentFieldType.NUMBER,
        group = "基础配置",
        order = 10,
        defaultValue = "1",
        min = 1,
        step = 1,
        help = "每个输出 FlowFile 包含的 JSON 数组元素数量，默认为 1；例如设为 10，则每 10 个元素合并为一个 JSON_ARRAY 的 FlowFile。"
    )
    private int batchSize = 1;

    public SplitRecord() {
        setType(ComponentType.OPERATOR);
    }

    @Override
    public void execute(FlowFile flowFile) {
        if (flowFile == null) {
            return;
        }
        if (flowFile.getAttribute("_end") != null) {
            writeRecords(flowFile);
            return;
        }

        JSONArray array = flowFile.getJsonArray();
        if (array != null) {
            splitJsonArray(flowFile, array);
            return;
        }

        logWarn("SplitRecord: 仅支持 JSON_ARRAY，当前数据格式 " + flowFile.getDataFormat() + "，原样透传");
        writeRecords(flowFile);
    }

    /**
     * JSON 数组按元素拆分并按 batchSize 合并输出。
     */
    private void splitJsonArray(FlowFile source, JSONArray records) {
        if (records.isEmpty()) {
            logWarn("SplitRecord: 上游 JSON 数组为空，已跳过");
            return;
        }
        int total = records.size();
        int batchSize = effectiveBatchSize();
        int outputCount = (total + batchSize - 1) / batchSize;
        for (int batchIndex = 0; batchIndex < outputCount; batchIndex++) {
            int start = batchIndex * batchSize;
            int end = Math.min(start + batchSize, total);
            JSONArray chunk = new JSONArray();
            for (int i = start; i < end; i++) {
                chunk.add(records.get(i));
            }
            FlowFile out = buildOutput(source, start, total, end - start);
            out.setJsonArray(chunk);
            out.setAttribute("_dataFormat", "JSON_ARRAY");
            writeRecords(out);
        }
        logInfo("SplitRecord: JSON 数组拆分完成，输出 " + outputCount + " 个 FlowFile，共 " + total + " 条记录");
    }

    private int effectiveBatchSize() {
        return batchSize > 0 ? batchSize : 1;
    }

    private FlowFile buildOutput(FlowFile source, int index, int total, int count) {
        FlowFile output = new FlowFile();
        output.getAttributeMap().putAll(source.getAttributeMap());
        output.getStatusMap().putAll(source.getStatusMap());
        output.setAttribute("_recordIndex", index);
        output.setAttribute("_recordTotal", total);
        output.setAttribute("_recordCount", count);
        return output;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = Math.max(batchSize, 1);
    }

    public void setBatchSize(String batchSize) {
        if (batchSize == null || batchSize.trim().isEmpty()) {
            return;
        }
        try {
            setBatchSize(Integer.parseInt(batchSize.trim()));
        } catch (NumberFormatException e) {
            this.batchSize = 1;
        }
    }
}
