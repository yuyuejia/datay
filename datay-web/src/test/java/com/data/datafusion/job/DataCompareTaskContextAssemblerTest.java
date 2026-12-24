package com.data.datafusion.job;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DataCompareTaskContextAssemblerTest {

    @Test
    void shouldReplaceInstancePlaceholderForScheduledInstance() {
        String template =
            "{\"units\":[{\"sql\":\"COPY (SELECT 1) TO 'data-compare/task-1/diff_result_" +
            DataCompareTaskContextAssembler.INSTANCE_CODE_PLACEHOLDER +
            "_0_orders.csv'\"}],\"dataCompare\":{\"taskId\":\"task-1\",\"tables\":[{\"summaryPath\":\"data-compare/task-1/summary_" +
            DataCompareTaskContextAssembler.INSTANCE_CODE_PLACEHOLDER +
            "_0_orders.csv\"}]}}";

        String first = DataCompareTaskContextAssembler.assemble(template, "job-1-1000-abc");
        String second = DataCompareTaskContextAssembler.assemble(template, "job-1-2000-def");

        assertThat(first).doesNotContain(DataCompareTaskContextAssembler.INSTANCE_CODE_PLACEHOLDER);
        assertThat(first).contains("diff_result_job-1-1000-abc_0_orders.csv");
        assertThat(first).contains("summary_job-1-1000-abc_0_orders.csv");
        assertThat(second).contains("diff_result_job-1-2000-def_0_orders.csv");
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void shouldKeepContextUnchangedWhenNotDataCompareTask() {
        String context = "{\"units\":[],\"dataQuality\":{\"summaryPath\":\"x\"}}";

        assertThat(DataCompareTaskContextAssembler.assemble(context, "instance-1")).isEqualTo(context);
        assertThat(DataCompareTaskContextAssembler.assemble(null, "instance-1")).isNull();
    }
}
