package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.data.datafusion.domain.DataCompareTask;
import com.data.datafusion.domain.Job;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.DataCompareTaskRepository;
import com.data.datafusion.service.dto.DataCompareTaskDTO;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.mapper.DataCompareTaskMapper;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DataCompareServiceTest {

    @Test
    void shouldOnlyNormalizeColumnsTemporalOnBothSides() {
        TableMeta left = new TableMeta(
            "t",
            List.of(
                new ColumnMeta("id", "BIGINT"),
                new ColumnMeta("updated_at", "DATETIME"),
                new ColumnMeta("birth_date", "DATE"),
                new ColumnMeta("created_at", "DATE"),
                new ColumnMeta("name", "VARCHAR")
            )
        );
        TableMeta right = new TableMeta(
            "t",
            List.of(
                new ColumnMeta("id", "NUMBER"),
                new ColumnMeta("updated_at", "DATE"),
                new ColumnMeta("birth_date", "TIMESTAMP"),
                new ColumnMeta("created_at", "VARCHAR2"),
                new ColumnMeta("name", "VARCHAR2")
            )
        );

        assertThat(DataCompareService.temporalColumns(left, right)).containsExactlyInAnyOrder("updated_at", "birth_date");
        assertThat(DataCompareService.isTemporalType("TIMESTAMP WITH TIME ZONE")).isTrue();
        assertThat(DataCompareService.isTemporalType("VARCHAR2")).isFalse();
    }

    @Test
    void shouldBuildEtlJobJsonWithCompareAndExportNodes() {
        DataCompareService service = new DataCompareService(null, null, null, null, null, null, null, null, null);

        DataCompareTask task = new DataCompareTask();
        task.setLeftTable("left_table");
        task.setRightTable("right_table");
        task.setLeftWhere("id > 0");
        task.setRightWhere("");

        DataSourceDTO left = new DataSourceDTO();
        left.setType("MySQL");
        left.setUrl("jdbc:mysql://localhost:3306/db1");
        left.setUsername("u");
        left.setPassword("p");

        DataSourceDTO right = new DataSourceDTO();
        right.setType("PostgreSQL");
        right.setUrl("jdbc:postgresql://localhost:5432/db2");
        right.setUsername("u2");
        right.setPassword("p2");

        String json = service.buildJobJson(task, left, right, "db1", "public", "COMPARE_SQL", "EXPORT_SQL");
        JSONObject job = JSONUtil.parseObj(json);

        assertThat(job.getJSONArray("units")).hasSize(6);
        assertThat(job.getJSONArray("connections")).hasSize(5);
        assertThat(job.toString()).contains("left_input").contains("right_input").contains("compare_sql").contains("export_sql");
        assertThat(job.toString()).contains("COMPARE_SQL").contains("EXPORT_SQL");
        assertThat(job.toString()).contains("left_table").contains("right_table");
        assertThat(job.toString()).contains("\"dateAsTimestamp\":true");
        assertThat(job.toString()).contains("jdbc:mysql://localhost:3306/db1");
        assertThat(job.toString()).contains("jdbc:postgresql://localhost:5432/db2");
    }

    @Test
    void shouldBuildMultiTableEtlJobJson() {
        DataCompareService service = new DataCompareService(null, null, null, null, null, null, null, null, null);
        DataSourceDTO left = new DataSourceDTO();
        left.setType("MYSQL");
        left.setUrl("jdbc:mysql://localhost:3306/db1");
        DataSourceDTO right = new DataSourceDTO();
        right.setType("POSTGRESQL");
        right.setUrl("jdbc:postgresql://localhost:5432/db2");

        List<DataCompareService.TablePlan> plans = List.of(
            new DataCompareService.TablePlan(0, "orders", "orders", "", "", "COMPARE_0", "EXPORT_0", "r0.csv", "s0.csv", "CSV"),
            new DataCompareService.TablePlan(1, "users", "users", "", "", "COMPARE_1", "EXPORT_1", "r1.csv", "s1.csv", "CSV")
        );

        JSONObject job = JSONUtil.parseObj(service.buildJobJson(left, right, "db1", "public", plans, true));

        assertThat(job.getJSONArray("units")).hasSize(12);
        assertThat(job.getJSONArray("connections")).hasSize(10);
        assertThat(job.toString()).contains("left_input_0", "right_input_0", "compare_sql_0", "export_sql_0");
        assertThat(job.toString()).contains("left_input_1", "right_input_1", "compare_sql_1", "export_sql_1");
        assertThat(job.toString()).contains("COMPARE_0", "COMPARE_1", "EXPORT_0", "EXPORT_1");
    }

    @Test
    void shouldUseCountQueriesWhenCompareDetailDisabled() {
        DataCompareService service = new DataCompareService(null, null, null, null, null, null, null, null, null);
        DataSourceDTO left = new DataSourceDTO();
        left.setType("MYSQL");
        left.setUrl("jdbc:mysql://localhost:3306/db1");
        left.setUsername("u");
        DataSourceDTO right = new DataSourceDTO();
        right.setType("POSTGRESQL");
        right.setUrl("jdbc:postgresql://localhost:5432/db2");
        right.setUsername("u2");

        List<DataCompareService.TablePlan> plans = List.of(
            new DataCompareService.TablePlan(
                0,
                "orders",
                "orders",
                "id > 0",
                "",
                "COUNT_SUMMARY",
                "COUNT_EXPORT",
                null,
                "s0.csv",
                "CSV"
            )
        );

        JSONObject job = JSONUtil.parseObj(service.buildJobJson(left, right, "db1", "public", plans, false));
        String text = job.toString();

        assertThat(job.getJSONArray("units")).hasSize(6);
        assertThat(text).contains("SqlInput");
        assertThat(text).doesNotContain("StreamJdbcInput");
        assertThat(text).contains("SELECT COUNT(*) AS row_count FROM db1.orders WHERE id > 0");
        assertThat(text).contains("SELECT COUNT(*) AS row_count FROM public.orders");
    }

    @Test
    void onlineRejectsInvalidCron() {
        DataCompareTaskRepository repository = mock(DataCompareTaskRepository.class);
        DataCompareTask task = new DataCompareTask();
        task.setId("task-1");
        when(repository.findById("task-1")).thenReturn(Optional.of(task));

        DataCompareService service = new DataCompareService(repository, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.online("task-1", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.online("task-1", "not-a-cron")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void offlineCancelsScheduledJob() {
        DataCompareTaskRepository repository = mock(DataCompareTaskRepository.class);
        DataCompareTaskMapper mapper = mock(DataCompareTaskMapper.class);
        JobService jobService = mock(JobService.class);

        DataCompareTask task = new DataCompareTask();
        task.setId("task-1");
        task.setJobId("job-1");
        task.setCron("0 0 2 * * ?");
        task.setStatus(TaskConstants.TASK_STATUS_ONLINE);
        Job job = new Job();
        job.setId("job-1");
        job.setCron("0 0 2 * * ?");
        job.setStatus(TaskConstants.TASK_STATUS_ONLINE);

        when(repository.findById("task-1")).thenReturn(Optional.of(task));
        when(repository.save(any(DataCompareTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(jobService.findOneJob("job-1")).thenReturn(Optional.of(job));
        when(mapper.toDto(any(DataCompareTask.class))).thenAnswer(invocation -> {
            DataCompareTask entity = invocation.getArgument(0);
            DataCompareTaskDTO dto = new DataCompareTaskDTO();
            dto.setId(entity.getId());
            dto.setCron(entity.getCron());
            dto.setStatus(entity.getStatus());
            return dto;
        });

        DataCompareService service = new DataCompareService(repository, mapper, null, null, null, jobService, null, null, null);

        DataCompareTaskDTO result = service.offline("task-1");

        assertThat(result.getStatus()).isEqualTo(TaskConstants.TASK_STATUS_OFFLINE);
        verify(jobService).offline(job);
        assertThat(job.getCron()).isEqualTo("0 0 2 * * ?");
    }
}
