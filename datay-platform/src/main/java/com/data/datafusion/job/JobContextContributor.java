package com.data.datafusion.job;

/**
 * 任务下发上下文扩展点。
 *
 * <p>平台核心不认识具体业务模块；业务模块通过该接口在任务实例下发前
 * 重写 jobContext，避免平台 service 直接依赖业务领域类。</p>
 */
public interface JobContextContributor {

    /** 是否处理指定任务类型。 */
    boolean supports(String jobType);

    /** 重写后的 jobContext；默认原样返回。 */
    default String assemble(String jobContext, String instanceCode) {
        return jobContext;
    }
}
