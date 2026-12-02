package com.data.datafusion.service.jobevent;

import static org.assertj.core.api.Assertions.assertThat;

import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.service.jobevent.StartJobEventHandler.TaskExecutionInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class StartJobEventHandlerRunningStateTest {

    private static final String INSTANCE_CODE = "running-state-test-instance";

    @AfterEach
    void cleanup() {
        StartJobEventHandler.runningTasks.remove(INSTANCE_CODE);
    }

    @Test
    void returnsTrueWhenInstanceIsStillRunning() {
        StartJobEventHandler.runningTasks.put(INSTANCE_CODE, new TaskExecutionInfo(instance()));

        assertThat(StartJobEventHandler.isInstanceRunning(INSTANCE_CODE)).isTrue();
    }

    @Test
    void returnsFalseWhenInstanceCompleted() {
        TaskExecutionInfo info = new TaskExecutionInfo(instance());
        info.setCompleted(true);
        StartJobEventHandler.runningTasks.put(INSTANCE_CODE, info);

        assertThat(StartJobEventHandler.isInstanceRunning(INSTANCE_CODE)).isFalse();
    }

    @Test
    void returnsFalseWhenInstanceStopped() {
        TaskExecutionInfo info = new TaskExecutionInfo(instance());
        info.setStopped(true);
        StartJobEventHandler.runningTasks.put(INSTANCE_CODE, info);

        assertThat(StartJobEventHandler.isInstanceRunning(INSTANCE_CODE)).isFalse();
    }

    @Test
    void returnsFalseWhenInstanceNotTracked() {
        assertThat(StartJobEventHandler.isInstanceRunning(INSTANCE_CODE)).isFalse();
        assertThat(StartJobEventHandler.isInstanceRunning(null)).isFalse();
        assertThat(StartJobEventHandler.isInstanceRunning(" ")).isFalse();
    }

    private JobInstance instance() {
        JobInstance instance = new JobInstance();
        instance.setInstanceCode(INSTANCE_CODE);
        return instance;
    }
}
