package com.data.datafusion.job;

import com.alibaba.fastjson2.JSONObject;

/**
 * 数据比对任务下发器。
 *
 * <p>数据比对任务的结果文件路径包含执行实例编码。任务保存、上线时落库的是带占位符的
 * JobContext 模板；定时调度、DAG 触发或手工执行创建实例时，由本类把占位符替换为当前
 * 实例编码，避免多个实例共用同一份结果文件。</p>
 */
public final class DataCompareTaskContextAssembler {

    private static final String META_KEY = "dataCompare";

    /** JobContext 模板中表示执行实例编码的占位符。 */
    public static final String INSTANCE_CODE_PLACEHOLDER = "__DATA_COMPARE_INSTANCE_CODE__";

    private DataCompareTaskContextAssembler() {}

    /**
     * 将 jobContext 中数据比对结果路径绑定到当前执行实例。
     *
     * @param jobContext   任务上下文 JSON（模板）
     * @param instanceCode 当前执行实例编码
     * @return 替换占位符后的任务上下文；非比对任务或缺少元数据时原样返回
     */
    public static String assemble(String jobContext, String instanceCode) {
        if (jobContext == null || jobContext.isBlank() || instanceCode == null || instanceCode.isBlank()) {
            return jobContext;
        }
        if (!jobContext.contains(INSTANCE_CODE_PLACEHOLDER)) {
            return jobContext;
        }
        try {
            JSONObject context = JSONObject.parseObject(jobContext);
            JSONObject metadata = context == null ? null : context.getJSONObject(META_KEY);
            if (metadata == null) {
                return jobContext;
            }
        } catch (Exception e) {
            return jobContext;
        }
        return jobContext.replace(INSTANCE_CODE_PLACEHOLDER, instanceCode);
    }
}
