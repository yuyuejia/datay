package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.data.datafusion.repository.DataCompareCompensationRepository;
import com.data.datafusion.repository.DataCompareTaskRepository;
import com.data.datafusion.service.dto.DataCompareCompensationRequest;
import com.data.file.FileStorageStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class DataCompareCompensationServiceTest {

    private DataCompareCompensationService service;

    @BeforeEach
    void setUp() {
        service = new DataCompareCompensationService(
            mock(DataCompareCompensationRepository.class),
            mock(DataCompareResultService.class),
            mock(DataCompareTaskRepository.class),
            mock(DataSourceService.class),
            mock(FileStorageStrategy.class),
            mock(ApplicationEventPublisher.class)
        );
    }

    @Test
    void shouldRejectNullRequest() {
        assertThatThrownBy(() -> service.execute("result-1", null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("补偿请求不能为空");
    }

    @Test
    void shouldRejectUnsupportedDiffType() {
        DataCompareCompensationRequest request = new DataCompareCompensationRequest();
        request.setDiffType("UNKNOWN");

        assertThatThrownBy(() -> service.preview("result-1", request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不支持的差异类型");
    }

    @Test
    void shouldRejectUnsupportedDirection() {
        DataCompareCompensationRequest request = new DataCompareCompensationRequest();
        request.setDiffType("VALUE_DIFF");
        request.setDirection("SIDEWAYS");

        assertThatThrownBy(() -> service.preview("result-1", request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不支持的补偿方向");
    }

    @Test
    void shouldRejectUnsupportedSelectionMode() {
        DataCompareCompensationRequest request = new DataCompareCompensationRequest();
        request.setDiffType("VALUE_DIFF");
        request.setSelectionMode("BAD");

        assertThatThrownBy(() -> service.preview("result-1", request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不支持的补偿选择模式");
    }
}
