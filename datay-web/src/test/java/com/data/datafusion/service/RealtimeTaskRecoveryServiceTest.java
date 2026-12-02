package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.config.DeploymentProperties;
import com.data.datafusion.domain.ETLTask;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.repository.ETLTaskRepository;
import com.data.datafusion.repository.JobInstanceRepository;
import com.data.datafusion.service.cluster.LeaderElection;
import com.data.datafusion.service.jobevent.StartJobEventHandler;
import com.data.datafusion.service.jobevent.StartJobEventHandler.TaskExecutionInfo;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class RealtimeTaskRecoveryServiceTest {

    private DeploymentProperties deploymentProperties;

    private JobInstanceRepository jobInstanceRepository;

    private ETLTaskRepository etlTaskRepository;

    private ETLTaskService etlTaskService;

    private JobInstanceService jobInstanceService;

    private WorkerLogForwardService workerLogForwardService;

    private LeaderElection leaderElection;

    private HttpServer httpServer;

    @BeforeEach
    void setUp() {
        deploymentProperties = new DeploymentProperties();
        deploymentProperties.setMode("standalone");
        jobInstanceRepository = mock(JobInstanceRepository.class);
        etlTaskRepository = mock(ETLTaskRepository.class);
        etlTaskService = mock(ETLTaskService.class);
        jobInstanceService = mock(JobInstanceService.class);
        workerLogForwardService = mock(WorkerLogForwardService.class);
    }

    @Test
    void recoversStaleStreamInstance() {
        JobInstance instance = runningInstance("instance-1", "job-1", "10.0.0.2:8080");
        ETLTask task = streamTask("task-1", "job-1");
        when(jobInstanceRepository.findTopLevelInstancesByStatusAndJobType(TaskConstants.TASK_STATUS_RUNNING, TaskConstants.ETL_TASK_KIND_STREAM)).thenReturn(List.of(instance));
        when(etlTaskRepository.findByJobId("job-1")).thenReturn(Optional.of(task));
        when(jobInstanceRepository.findFirstByJobCodeOrderByCreateTimeDesc("job-1")).thenReturn(Optional.of(instance));
        when(workerLogForwardService.isInstanceRunning(instance)).thenReturn(false);

        service().recover();

        assertThat(instance.getStatus()).isEqualTo(TaskConstants.TASK_STATUS_INTERRUPTED);
        assertThat(instance.getEndTime()).isNotBlank();
        assertThat(instance.getJobMessage()).contains("启动对账");
        verify(jobInstanceService).save(instance);
        verify(etlTaskService).executeOnce("task-1");
    }

    @Test
    void skipsStreamInstanceStillRunningOnWorker() {
        JobInstance instance = runningInstance("instance-1", "job-1", "10.0.0.2:8080");
        ETLTask task = streamTask("task-1", "job-1");
        when(jobInstanceRepository.findTopLevelInstancesByStatusAndJobType(TaskConstants.TASK_STATUS_RUNNING, TaskConstants.ETL_TASK_KIND_STREAM)).thenReturn(List.of(instance));
        when(etlTaskRepository.findByJobId("job-1")).thenReturn(Optional.of(task));
        when(jobInstanceRepository.findFirstByJobCodeOrderByCreateTimeDesc("job-1")).thenReturn(Optional.of(instance));
        when(workerLogForwardService.isInstanceRunning(instance)).thenReturn(true);

        service().recover();

        verify(jobInstanceService, never()).save(any(JobInstance.class));
        verify(etlTaskService, never()).executeOnce(anyString());
        assertThat(instance.getStatus()).isEqualTo(TaskConstants.TASK_STATUS_RUNNING);
    }

    @Test
    void skipsBatchTask() {
        JobInstance instance = runningInstance("instance-1", "job-1", "10.0.0.2:8080");
        ETLTask task = streamTask("task-1", "job-1");
        task.setType(TaskConstants.ETL_TASK_KIND_BATCH);
        when(jobInstanceRepository.findTopLevelInstancesByStatusAndJobType(TaskConstants.TASK_STATUS_RUNNING, TaskConstants.ETL_TASK_KIND_STREAM)).thenReturn(List.of(instance));
        when(etlTaskRepository.findByJobId("job-1")).thenReturn(Optional.of(task));

        service().recover();

        verify(jobInstanceService, never()).save(any(JobInstance.class));
        verify(etlTaskService, never()).executeOnce(anyString());
    }

    @Test
    void skipsWhenNodeIsNotScheduler() {
        deploymentProperties.setMode("worker");

        service().recover();

        verify(jobInstanceRepository, never()).findTopLevelInstancesByStatusAndJobType(anyString(), anyString());
    }

    @Test
    void skipsWhenClusterNodeIsNotLeader() {
        deploymentProperties.setMode("master");
        LeaderElection leaderElection = mock(LeaderElection.class);
        when(leaderElection.isMaster()).thenReturn(false);
        RealtimeTaskRecoveryService service = service();
        ReflectionTestUtils.setField(service, "leaderElection", leaderElection);

        service.recover();

        verify(jobInstanceRepository, never()).findTopLevelInstancesByStatusAndJobType(anyString(), anyString());
    }

    @Test
    void recoversOnlyOnce() {
        JobInstance instance = runningInstance("instance-1", "job-1", "10.0.0.2:8080");
        ETLTask task = streamTask("task-1", "job-1");
        when(jobInstanceRepository.findTopLevelInstancesByStatusAndJobType(TaskConstants.TASK_STATUS_RUNNING, TaskConstants.ETL_TASK_KIND_STREAM)).thenReturn(List.of(instance));
        when(etlTaskRepository.findByJobId("job-1")).thenReturn(Optional.of(task));
        when(jobInstanceRepository.findFirstByJobCodeOrderByCreateTimeDesc("job-1")).thenReturn(Optional.of(instance));
        when(workerLogForwardService.isInstanceRunning(instance)).thenReturn(false);
        RealtimeTaskRecoveryService service = service();

        service.recover();
        service.recover();

        verify(etlTaskService, times(1)).executeOnce("task-1");
    }

    @Test
    void recoversWhenRemoteStatusCannotBeConfirmed() {
        JobInstance instance = runningInstance("instance-1", "job-1", "10.0.0.2:8080");
        ETLTask task = streamTask("task-1", "job-1");
        when(jobInstanceRepository.findTopLevelInstancesByStatusAndJobType(TaskConstants.TASK_STATUS_RUNNING, TaskConstants.ETL_TASK_KIND_STREAM)).thenReturn(List.of(instance));
        when(etlTaskRepository.findByJobId("job-1")).thenReturn(Optional.of(task));
        when(jobInstanceRepository.findFirstByJobCodeOrderByCreateTimeDesc("job-1")).thenReturn(Optional.of(instance));
        when(workerLogForwardService.isInstanceRunning(instance)).thenReturn(null);
        RealtimeTaskRecoveryService service = service();
        ReflectionTestUtils.setField(service, "remoteRetryTimes", 2);
        ReflectionTestUtils.setField(service, "remoteRetryIntervalMs", 0L);

        service.recover();

        verify(etlTaskService).executeOnce("task-1");
    }

    @Test
    void skipsWhenNewerPendingInstanceExists() {
        JobInstance instance = runningInstance("instance-1", "job-1", "10.0.0.2:8080");
        JobInstance pending = runningInstance("instance-2", "job-1", "10.0.0.2:8080");
        pending.setStatus(TaskConstants.TASK_STATUS_APPENDING);
        ETLTask task = streamTask("task-1", "job-1");
        when(jobInstanceRepository.findTopLevelInstancesByStatusAndJobType(TaskConstants.TASK_STATUS_RUNNING, TaskConstants.ETL_TASK_KIND_STREAM)).thenReturn(List.of(instance));
        when(etlTaskRepository.findByJobId("job-1")).thenReturn(Optional.of(task));
        when(jobInstanceRepository.findFirstByJobCodeOrderByCreateTimeDesc("job-1")).thenReturn(Optional.of(pending));

        service().recover();

        verify(jobInstanceService, never()).save(any(JobInstance.class));
        verify(etlTaskService, never()).executeOnce(anyString());
    }

    @Test
    void skipsClusterInstanceWithoutExecNode() {
        deploymentProperties.setMode("master");
        LeaderElection leaderElection = mock(LeaderElection.class);
        when(leaderElection.isMaster()).thenReturn(true);
        JobInstance instance = runningInstance("instance-1", "job-1", null);
        ETLTask task = streamTask("task-1", "job-1");
        when(jobInstanceRepository.findTopLevelInstancesByStatusAndJobType(TaskConstants.TASK_STATUS_RUNNING, TaskConstants.ETL_TASK_KIND_STREAM)).thenReturn(List.of(instance));
        when(etlTaskRepository.findByJobId("job-1")).thenReturn(Optional.of(task));
        RealtimeTaskRecoveryService service = service();
        ReflectionTestUtils.setField(service, "leaderElection", leaderElection);

        service.recover();

        verify(jobInstanceService, never()).save(any(JobInstance.class));
        verify(etlTaskService, never()).executeOnce(anyString());
    }

    @Test
    void standaloneSkipsWhenLocalExecutionStillRunning() {
        JobInstance instance = runningInstance("instance-1", "job-1", "10.0.0.1:8080");
        stubStreamTask(instance, "task-1");
        StartJobEventHandler.runningTasks.put(instance.getInstanceCode(), new TaskExecutionInfo(instance));
        try {
            service(workerService("10.0.0.1:8080")).recover();

            verify(jobInstanceService, never()).save(any(JobInstance.class));
            verify(etlTaskService, never()).executeOnce(anyString());
        } finally {
            StartJobEventHandler.runningTasks.remove(instance.getInstanceCode());
        }
    }

    @Test
    void standaloneRecoversWhenLocalExecutionStopped() {
        JobInstance instance = runningInstance("instance-1", "job-1", "10.0.0.1:8080");
        stubStreamTask(instance, "task-1");

        service(workerService("10.0.0.1:8080")).recover();

        assertThat(instance.getStatus()).isEqualTo(TaskConstants.TASK_STATUS_INTERRUPTED);
        verify(jobInstanceService).save(instance);
        verify(etlTaskService).executeOnce("task-1");
    }

    @Test
    void clusterSkipsWhenRemoteWorkerStillRunning() throws Exception {
        JobInstance instance = withRemoteWorker(true);
        try {
            service(workerService("10.0.0.1:8080")).recover();

            verify(jobInstanceService, never()).save(any(JobInstance.class));
            verify(etlTaskService, never()).executeOnce(anyString());
        } finally {
            stopWorker(instance);
        }
    }

    @Test
    void clusterRecoversWhenRemoteWorkerStopped() throws Exception {
        JobInstance instance = withRemoteWorker(false);
        try {
            service(workerService("10.0.0.1:8080")).recover();

            assertThat(instance.getStatus()).isEqualTo(TaskConstants.TASK_STATUS_INTERRUPTED);
            verify(jobInstanceService).save(instance);
            verify(etlTaskService).executeOnce("task-1");
        } finally {
            stopWorker(instance);
        }
    }

    @Test
    void clusterRecoversWhenRemoteWorkerUnreachable() {
        deploymentProperties.setMode("master");
        LeaderElection leaderElection = mock(LeaderElection.class);
        when(leaderElection.isMaster()).thenReturn(true);
        JobInstance instance = runningInstance("instance-1", "job-1", "127.0.0.1:1");
        stubStreamTask(instance, "task-1");
        RealtimeTaskRecoveryService service = service(workerService("10.0.0.1:8080"));
        ReflectionTestUtils.setField(service, "leaderElection", leaderElection);
        ReflectionTestUtils.setField(service, "remoteRetryTimes", 2);
        ReflectionTestUtils.setField(service, "remoteRetryIntervalMs", 0L);

        service.recover();

        verify(jobInstanceService).save(instance);
        verify(etlTaskService).executeOnce("task-1");
    }

    private JobInstance withRemoteWorker(boolean running) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String instanceCode = "instance-" + server.getAddress().getPort();
        server.createContext("/api/worker/" + instanceCode + "/running", exchange -> {
            byte[] body = ("{\"success\":true,\"instanceCode\":\"" + instanceCode + "\",\"running\":" + running + "}")
                .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();

        deploymentProperties.setMode("master");
        LeaderElection leaderElection = mock(LeaderElection.class);
        when(leaderElection.isMaster()).thenReturn(true);
        JobInstance instance = runningInstance(
            instanceCode,
            "job-1",
            "127.0.0.1:" + server.getAddress().getPort()
        );
        stubStreamTask(instance, "task-1");
        // 保存到实例字段，供当前测试的 service(...) 使用
        this.leaderElection = leaderElection;
        this.httpServer = server;
        return instance;
    }

    private void stopWorker(JobInstance instance) {
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
        }
        StartJobEventHandler.runningTasks.remove(instance.getInstanceCode());
    }

    private void stubStreamTask(JobInstance instance, String taskId) {
        ETLTask task = streamTask(taskId, instance.getJobCode());
        when(jobInstanceRepository.findTopLevelInstancesByStatusAndJobType(
            TaskConstants.TASK_STATUS_RUNNING,
            TaskConstants.ETL_TASK_KIND_STREAM
        )).thenReturn(List.of(instance));
        when(etlTaskRepository.findByJobId(instance.getJobCode())).thenReturn(Optional.of(task));
        when(jobInstanceRepository.findFirstByJobCodeOrderByCreateTimeDesc(instance.getJobCode()))
            .thenReturn(Optional.of(instance));
    }

    private WorkerLogForwardService workerService(String currentNode) {
        return new WorkerLogForwardService(
            deploymentProperties,
            new ObjectMapper(),
            currentNode,
            HttpClient.newHttpClient(),
            new TaskManagementService()
        );
    }

    private RealtimeTaskRecoveryService service() {
        RealtimeTaskRecoveryService service = service(workerLogForwardService);
        if (leaderElection != null) {
            ReflectionTestUtils.setField(service, "leaderElection", leaderElection);
        }
        return service;
    }

    private RealtimeTaskRecoveryService service(WorkerLogForwardService workerLogForwardService) {
        RealtimeTaskRecoveryService service = new RealtimeTaskRecoveryService(
            deploymentProperties,
            jobInstanceRepository,
            etlTaskRepository,
            etlTaskService,
            jobInstanceService,
            workerLogForwardService
        );
        if (leaderElection != null) {
            ReflectionTestUtils.setField(service, "leaderElection", leaderElection);
        }
        return service;
    }

    private JobInstance runningInstance(String instanceCode, String jobCode, String execNode) {
        JobInstance instance = new JobInstance();
        instance.setId(instanceCode);
        instance.setInstanceCode(instanceCode);
        instance.setJobCode(jobCode);
        instance.setJobName(jobCode);
        instance.setType(TaskConstants.TASK_TYPE_ETL);
        instance.setStatus(TaskConstants.TASK_STATUS_RUNNING);
        instance.setTenantId("1");
        instance.setExecNode(execNode);
        return instance;
    }

    private ETLTask streamTask(String taskId, String jobId) {
        ETLTask task = new ETLTask();
        task.setId(taskId);
        task.setJobId(jobId);
        task.setTaskName("stream-task");
        task.setType(TaskConstants.ETL_TASK_KIND_STREAM);
        return task;
    }
}
