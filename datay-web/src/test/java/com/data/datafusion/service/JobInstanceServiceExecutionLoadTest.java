package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.repository.JobInstanceRepository;
import com.data.datafusion.repository.JobRepository;
import com.data.datafusion.service.dto.JobExecutionLoadDTO;
import com.data.datafusion.service.mapper.JobInstanceMapper;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class JobInstanceServiceExecutionLoadTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Test
    void shouldBuildZeroFilledHourlyBucketsAndAggregateDistribution() {
        JobInstanceRepository repository = mock(JobInstanceRepository.class);
        ZonedDateTime now = ZonedDateTime.now(ZONE);
        ZonedDateTime lastHour = now.truncatedTo(ChronoUnit.HOURS).minusHours(1);

        List<JobInstanceRepository.JobLoadPoint> points = new ArrayList<>();
        points.add(new LoadPoint(lastHour.plusMinutes(5), "SUCCESSFUL", "SQL"));
        points.add(new LoadPoint(lastHour.plusMinutes(35), "SUCCESSFUL", "SQL"));
        points.add(new LoadPoint(now, "RUNNING", "DAG"));
        points.add(new LoadPoint(now.minusHours(3), "FAILED", "ETL"));
        when(repository.findExecutionLoadPoints(any(), any())).thenReturn(points);

        JobExecutionLoadDTO result = service(repository).getExecutionLoad(24, ZONE);

        assertThat(result.getHours()).isEqualTo(24);
        assertThat(result.getBuckets()).hasSize(24);
        assertThat(result.getTotalCount()).isEqualTo(4);
        assertThat(result.getStartTime()).isEqualTo(result.getBuckets().get(0).getStart());
        assertThat(result.getEndTime()).isEqualTo(result.getBuckets().get(23).getEnd());

        DateTimeFormatter labelFormatter = DateTimeFormatter.ofPattern("HH:mm");
        assertThat(result.getBuckets())
            .allSatisfy(bucket -> {
                assertThat(bucket.getLabel()).isEqualTo(labelFormatter.format(bucket.getStart()));
                assertThat(bucket.getEnd()).isEqualTo(bucket.getStart().plusHours(1));
                assertThat(bucket.getTotal()).isEqualTo(bucket.getStatusCounts().values().stream().mapToLong(Long::longValue).sum());
            });
        assertThat(result.getBuckets().stream().mapToLong(JobExecutionLoadDTO.HourBucket::getTotal).sum()).isEqualTo(4);

        assertThat(sumStatus(result, "SUCCESSFUL")).isEqualTo(2);
        assertThat(sumStatus(result, "RUNNING")).isEqualTo(1);
        assertThat(sumStatus(result, "FAILED")).isEqualTo(1);
        assertThat(sumType(result, "SQL")).isEqualTo(2);
        assertThat(sumType(result, "DAG")).isEqualTo(1);
        assertThat(sumType(result, "ETL")).isEqualTo(1);
    }

    @Test
    void shouldTreatMissingStatusAndTypeAsUnknown() {
        JobInstanceRepository repository = mock(JobInstanceRepository.class);
        when(repository.findExecutionLoadPoints(any(), any()))
            .thenReturn(List.of(new LoadPoint(ZonedDateTime.now(ZONE), null, "")));

        JobExecutionLoadDTO result = service(repository).getExecutionLoad(24, ZONE);

        assertThat(result.getTotalCount()).isEqualTo(1);
        assertThat(sumStatus(result, "UNKNOWN")).isEqualTo(1);
        assertThat(sumType(result, "UNKNOWN")).isEqualTo(1);
    }

    @Test
    void shouldUseServerZoneWhenZoneIsNull() {
        JobInstanceRepository repository = mock(JobInstanceRepository.class);
        when(repository.findExecutionLoadPoints(any(), any())).thenReturn(List.of());

        JobExecutionLoadDTO result = service(repository).getExecutionLoad(6, null);

        assertThat(result.getHours()).isEqualTo(6);
        assertThat(result.getBuckets()).hasSize(6);
        assertThat(result.getTotalCount()).isZero();
    }

    @Test
    void shouldRejectInvalidHours() {
        JobInstanceRepository repository = mock(JobInstanceRepository.class);
        JobInstanceService service = service(repository);

        assertThatThrownBy(() -> service.getExecutionLoad(0, ZONE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.getExecutionLoad(169, ZONE)).isInstanceOf(IllegalArgumentException.class);
    }

    private static JobInstanceService service(JobInstanceRepository repository) {
        return new JobInstanceService(repository, mock(JobRepository.class), mock(JobInstanceMapper.class));
    }

    private static long sumStatus(JobExecutionLoadDTO result, String status) {
        return result
            .getBuckets()
            .stream()
            .mapToLong(bucket -> bucket.getStatusCounts().getOrDefault(status, 0L))
            .sum();
    }

    private static long sumType(JobExecutionLoadDTO result, String type) {
        return result.getBuckets().stream().mapToLong(bucket -> bucket.getTypeCounts().getOrDefault(type, 0L)).sum();
    }

    private static final class LoadPoint implements JobInstanceRepository.JobLoadPoint {

        private final ZonedDateTime createTime;

        private final String status;

        private final String type;

        private LoadPoint(ZonedDateTime createTime, String status, String type) {
            this.createTime = createTime;
            this.status = status;
            this.type = type;
        }

        @Override
        public ZonedDateTime getCreateTime() {
            return createTime;
        }

        @Override
        public String getStatus() {
            return status;
        }

        @Override
        public String getType() {
            return type;
        }
    }
}
