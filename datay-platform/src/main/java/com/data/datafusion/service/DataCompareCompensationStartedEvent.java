package com.data.datafusion.service;

/**
 * 数据比对补偿执行已创建事件。
 */
public record DataCompareCompensationStartedEvent(String recordId, String tenantId, String tenantCode) {}
