package com.data.datafusion.web.rest;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.data.datafusion.IntegrationTest;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.JobInstanceRepository;
import com.data.datafusion.security.TenantContext;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 验证任务执行负载接口的投影查询可以真实执行，并按租户隔离数据。
 */
@IntegrationTest
@AutoConfigureMockMvc
@WithMockUser
class JobInstanceExecutionLoadIT {

    private static final long TENANT_ID = 987654321L;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JobInstanceRepository jobInstanceRepository;

    @BeforeEach
    @AfterEach
    void resetTenantContext() {
        TenantContext.clear();
    }

    @Test
    @Transactional
    void getExecutionLoadAggregatesCurrentTenantInstances() throws Exception {
        TenantContext.setTenantId(TENANT_ID);

        JobInstance instance = new JobInstance()
            .instanceCode("execution-load-it")
            .jobName("execution-load-it")
            .jobCode("execution-load-it")
            .type(TaskConstants.TASK_TYPE_SQL)
            .status(TaskConstants.TASK_STATUS_SUCCESSFUL)
            .createTime(ZonedDateTime.now())
            .tenantId(String.valueOf(TENANT_ID));
        jobInstanceRepository.saveAndFlush(instance);

        mvc
            .perform(get("/api/job-instances/execution-load").param("hours", "24").param("timeZone", "Asia/Shanghai"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hours").value(24))
            .andExpect(jsonPath("$.buckets.length()").value(24))
            .andExpect(jsonPath("$.totalCount").value(1))
            .andExpect(jsonPath("$..statusCounts.SUCCESSFUL").value(hasItem(1)))
            .andExpect(jsonPath("$..typeCounts.SQL").value(hasItem(1)));
    }
}
