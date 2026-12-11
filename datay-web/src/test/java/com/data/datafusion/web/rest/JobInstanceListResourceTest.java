package com.data.datafusion.web.rest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.data.datafusion.repository.JobInstanceRepository;
import com.data.datafusion.service.JobInstanceService;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = JobInstanceResource.class, properties = "jhipster.clientApp.name=datafusionApp")
@AutoConfigureMockMvc(addFilters = false)
class JobInstanceListResourceTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private JobInstanceService jobInstanceService;

    @MockitoBean
    private JobInstanceRepository jobInstanceRepository;

    @Test
    void filtersByCreateTimeRange() throws Exception {
        when(jobInstanceService.findAll(any(Pageable.class), any(), any(), any())).thenReturn(Page.empty());

        mvc.perform(get("/api/job-instances").param("startTime", "1000").param("endTime", "2000")).andExpect(status().isOk());

        ZonedDateTime start = Instant.ofEpochMilli(1000L).atZone(ZoneId.systemDefault());
        ZonedDateTime end = Instant.ofEpochMilli(2000L).atZone(ZoneId.systemDefault());
        verify(jobInstanceService).findAll(any(Pageable.class), isNull(), eq(start), eq(end));
    }

    @Test
    void rejectsInvalidTimeRange() throws Exception {
        mvc.perform(get("/api/job-instances").param("startTime", "2000").param("endTime", "1000"))
            .andExpect(status().isBadRequest());

        verifyNoInteractions(jobInstanceService);
    }
}
