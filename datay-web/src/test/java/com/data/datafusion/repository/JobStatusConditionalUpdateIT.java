package com.data.datafusion.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.data.datafusion.IntegrationTest;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.security.TenantContext;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class JobStatusConditionalUpdateIT {

    @Autowired
    private JobInstanceRepository repository;

    @Test
    void comparesNullTimesAndRejectsOutdatedAndOtherTenantUpdates() {
        TenantContext.setTenantId(1L);
        try {
            JobInstance instance = new JobInstance();
            instance.setInstanceCode("conditional-update-test");
            instance.setTenantId("1");
            instance.setStatus("APPENDING");
            instance.setCreateTime(ZonedDateTime.now());
            String id = repository.saveAndFlush(instance).getId();

            assertThat(repository.updateStatusIfCurrent(id, "2", "APPENDING", "~", "~",
                "RUNNING", "100", null, "node", null)).isZero();
            assertThat(repository.updateStatusIfCurrent(id, "1", "APPENDING", "~", "~",
                "RUNNING", "100", null, "node", null)).isEqualTo(1);
            assertThat(repository.updateStatusIfCurrent(id, "1", "RUNNING", "100", "~",
                "SUCCESSFUL", "100", "200", "node", null)).isEqualTo(1);
            assertThat(repository.updateStatusIfCurrent(id, "1", "RUNNING", "100", "~",
                "FAILED", "100", "201", "node", "old error")).isZero();

            JobInstance latest = repository.findById(id).orElseThrow();
            assertThat(latest.getStatus()).isEqualTo("SUCCESSFUL");
            assertThat(latest.getEndTime()).isEqualTo("200");
        } finally {
            TenantContext.clear();
        }
    }
}
