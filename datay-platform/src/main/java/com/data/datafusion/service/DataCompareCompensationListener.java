package com.data.datafusion.service;

import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * 异步执行数据比对补偿，避免全选补偿阻塞 HTTP 请求。
 */
@Component
public class DataCompareCompensationListener {

    private final DataCompareCompensationService compensationService;

    public DataCompareCompensationListener(DataCompareCompensationService compensationService) {
        this.compensationService = compensationService;
    }

    @Async
    @EventListener
    public void handle(DataCompareCompensationStartedEvent event) {
        compensationService.processAsync(event.recordId(), event.tenantId(), event.tenantCode());
    }
}
