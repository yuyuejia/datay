package com.data.datafusion.service;

/**
 * 数据质量规则更新事件，用于触发引用该规则的质检任务刷新配置快照。
 */
public record DataQualityRuleUpdatedEvent(String ruleId) {}
