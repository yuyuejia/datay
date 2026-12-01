package com.data.datafusion.web.rest;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.data.datafusion.repository.JobInstanceRepository;
import com.data.datafusion.service.JobInstanceService;
import com.data.datafusion.service.dto.JobExecutionLoadDTO;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = JobInstanceResource.class, properties = "jhipster.clientApp.name=datafusionApp")
@AutoConfigureMockMvc(addFilters = false)
class JobInstanceExecutionLoadResourceTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private JobInstanceService jobInstanceService;

    @MockitoBean
    private JobInstanceRepository jobInstanceRepository;

    @Test
    void getExecutionLoad() throws Exception {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        ZonedDateTime bucketStart = ZonedDateTime.now(zone).truncatedTo(java.time.temporal.ChronoUnit.HOURS);
        JobExecutionLoadDTO dto = new JobExecutionLoadDTO();
        dto.setHours(12);
        dto.setStartTime(bucketStart.minusHours(11));
        dto.setEndTime(bucketStart.plusHours(1));
        dto.setTotalCount(3);

        JobExecutionLoadDTO.HourBucket bucket = new JobExecutionLoadDTO.HourBucket();
        bucket.setStart(bucketStart);
        bucket.setEnd(bucketStart.plusHours(1));
        bucket.setLabel("10:00");
        bucket.setTotal(3);
        bucket.setStatusCounts(Map.of("SUCCESSFUL", 2L, "FAILED", 1L));
        bucket.setTypeCounts(Map.of("SQL", 2L, "ETL", 1L));
        dto.setBuckets(List.of(bucket));

        when(jobInstanceService.getExecutionLoad(anyInt(), eq(zone))).thenReturn(dto);

        mvc
            .perform(get("/api/job-instances/execution-load").param("hours", "12").param("timeZone", "Asia/Shanghai"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hours").value(12))
            .andExpect(jsonPath("$.totalCount").value(3))
            .andExpect(jsonPath("$.buckets[0].label").value("10:00"))
            .andExpect(jsonPath("$.buckets[0].total").value(3))
            .andExpect(jsonPath("$.buckets[0].statusCounts.SUCCESSFUL").value(2))
            .andExpect(jsonPath("$.buckets[0].typeCounts.ETL").value(1));

        verify(jobInstanceService).getExecutionLoad(12, zone);
    }

    @Test
    void getExecutionLoadRejectsInvalidHours() throws Exception {
        when(jobInstanceService.getExecutionLoad(anyInt(), eq(ZoneId.of("Asia/Shanghai"))))
            .thenThrow(new IllegalArgumentException("统计小时数需在 1~168 之间"));

        mvc
            .perform(get("/api/job-instances/execution-load").param("hours", "0").param("timeZone", "Asia/Shanghai"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void getExecutionLoadRejectsInvalidTimeZone() throws Exception {
        mvc
            .perform(get("/api/job-instances/execution-load").param("hours", "24").param("timeZone", "Not/AZone"))
            .andExpect(status().isBadRequest());

        verifyNoInteractions(jobInstanceService);
    }
}
