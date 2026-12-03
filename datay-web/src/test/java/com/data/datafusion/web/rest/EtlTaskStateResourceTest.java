package com.data.datafusion.web.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.ETLTask;
import com.data.datafusion.service.EtlTaskStateService;
import com.data.status.StatusStorageException;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

/**
 * 验证手工修改/删除检查点失败时会以非 2xx 且带 message 的形式返回页面。
 */
class EtlTaskStateResourceTest {

    private EtlTaskStateService service;
    private EtlTaskStateResource resource;
    private ETLTask task;

    @BeforeEach
    void setUp() {
        service = mock(EtlTaskStateService.class);
        resource = new EtlTaskStateResource(service);

        task = new ETLTask();
        task.setId("5");
        task.setJobId("1001");
        task.setTaskName("sync-task");
        when(service.findTask("5")).thenReturn(Optional.of(task));
        when(service.isRunning("5")).thenReturn(false);
    }

    @Test
    void patchReturnsServerErrorWithMessageWhenSaveFails() {
        when(service.patchState("5", Map.of("a", "1")))
            .thenThrow(new StatusStorageException(StatusStorageException.Reason.WRITE_FAILED, "修改检查点状态失败"));

        ResponseEntity<Map<String, Object>> response = resource.patchState("5", Map.of("a", "1"));

        assertEquals(500, response.getStatusCode().value());
        assertEquals(false, response.getBody().get("success"));
        assertEquals("修改检查点状态失败", response.getBody().get("message"));
        assertEquals("WRITE_FAILED", response.getBody().get("reason"));
    }

    @Test
    void deleteReturnsServerErrorWithMessageWhenDeleteFails() {
        when(service.deleteState("5", null))
            .thenThrow(new StatusStorageException(StatusStorageException.Reason.DELETE_FAILED, "清空任务全部状态失败"));

        ResponseEntity<Map<String, Object>> response = resource.deleteState("5", null, false);

        assertEquals(500, response.getStatusCode().value());
        assertFalse((Boolean) response.getBody().get("success"));
        assertEquals("清空任务全部状态失败", response.getBody().get("message"));
        assertEquals("DELETE_FAILED", response.getBody().get("reason"));
    }
}
