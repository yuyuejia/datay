package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.AnalysisDashboard;
import com.data.datafusion.domain.ETLTaskDirectory;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.AnalysisDashboardRepository;
import com.data.datafusion.repository.ETLTaskDirectoryRepository;
import com.data.datafusion.service.dashboard.DashboardDataService;
import com.data.datafusion.service.dashboard.DashboardDimensionValidator;
import com.data.datafusion.service.dashboard.DashboardSpecValidator;
import com.data.datafusion.service.mapper.AnalysisDashboardMapper;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AnalysisDashboardServiceTest {

    private AnalysisDashboardRepository repository;
    private ETLTaskDirectoryRepository etlTaskDirectoryRepository;
    private AnalysisDashboardService service;

    @BeforeEach
    void setUp() {
        repository = mock(AnalysisDashboardRepository.class);
        etlTaskDirectoryRepository = mock(ETLTaskDirectoryRepository.class);
        service = new AnalysisDashboardService(
            repository,
            mock(AnalysisDashboardMapper.class),
            mock(DashboardSpecValidator.class),
            mock(DashboardDimensionValidator.class),
            mock(DashboardDataService.class),
            etlTaskDirectoryRepository
        );
    }

    @Test
    void shouldMoveDashboardIntoAnalysisDashboardDirectory() {
        AnalysisDashboard dashboard = new AnalysisDashboard();
        dashboard.setId("dashboard-1");
        ETLTaskDirectory directory = new ETLTaskDirectory().id("dir-1").taskType(TaskConstants.TASK_TYPE_ANALYSIS_DASHBOARD);
        when(repository.findById("dashboard-1")).thenReturn(Optional.of(dashboard));
        when(etlTaskDirectoryRepository.findById("dir-1")).thenReturn(Optional.of(directory));
        when(repository.save(any(AnalysisDashboard.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.moveToDirectory("dashboard-1", "dir-1");

        assertThat(dashboard.getDirectoryId()).isEqualTo("dir-1");
    }

    @Test
    void shouldClearDirectoryWhenMovingDashboardToUncategorized() {
        AnalysisDashboard dashboard = new AnalysisDashboard();
        dashboard.setId("dashboard-1");
        dashboard.setDirectoryId("dir-1");
        when(repository.findById("dashboard-1")).thenReturn(Optional.of(dashboard));
        when(repository.save(any(AnalysisDashboard.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.moveToDirectory("dashboard-1", null);

        assertThat(dashboard.getDirectoryId()).isNull();
    }

    @Test
    void shouldRejectDirectoryOfAnotherTaskTypeWhenMovingDashboard() {
        AnalysisDashboard dashboard = new AnalysisDashboard();
        dashboard.setId("dashboard-1");
        ETLTaskDirectory directory = new ETLTaskDirectory().id("dir-1").taskType(TaskConstants.TASK_TYPE_ANALYSIS_DATASET);
        when(repository.findById("dashboard-1")).thenReturn(Optional.of(dashboard));
        when(etlTaskDirectoryRepository.findById("dir-1")).thenReturn(Optional.of(directory));

        assertThatThrownBy(() -> service.moveToDirectory("dashboard-1", "dir-1"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("目录与看板类型不匹配");
    }
}
