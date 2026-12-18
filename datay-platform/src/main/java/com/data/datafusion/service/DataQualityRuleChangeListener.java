package com.data.datafusion.service;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 监听质量规则库变更，同步刷新引用该规则的质检任务快照与调度执行配置。
 */
@Component
public class DataQualityRuleChangeListener {

    private final DataQualityTaskService taskService;

    public DataQualityRuleChangeListener(DataQualityTaskService taskService) {
        this.taskService = taskService;
    }

    @EventListener
    public void onRuleUpdated(DataQualityRuleUpdatedEvent event) {
        if (event != null) {
            taskService.refreshTasksReferencingRule(event.ruleId());
        }
    }
}
