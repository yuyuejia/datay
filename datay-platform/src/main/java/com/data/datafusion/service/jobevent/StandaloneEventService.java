package com.data.datafusion.service.jobevent;

import com.data.datafusion.config.DeploymentProperties;
import com.data.datafusion.config.SpringUtil;
import com.data.datafusion.domain.Job;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.springframework.core.env.Environment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class StandaloneEventService implements IEventService {

    private final Logger log = LoggerFactory.getLogger(StandaloneEventService.class);

    private static LinkedBlockingQueue<JobStatusEvent> startJobQueue;

    private ExecutorService startJobEventExecutor = Executors.newSingleThreadExecutor();

    private static LinkedBlockingQueue<JobStatusEvent> jobStatusQueue;
    private ExecutorService jobStatusEventExecutor = Executors.newSingleThreadExecutor();

    private static LinkedBlockingQueue<Job> addJobQueue;
    private ExecutorService addJobEventExecutor = Executors.newSingleThreadExecutor();

    private static LinkedBlockingQueue<Job> deleteJobQueue;
    private ExecutorService deleteJobEventExecutor = Executors.newSingleThreadExecutor();

    private static StandaloneEventService instance;

    public static synchronized StandaloneEventService getInstance() {
        if (instance == null) {
            instance = new StandaloneEventService();
            instance.init();
        }
        return instance;
    }

    //    @PostConstruct
    public void init() {
        startJobQueue = new LinkedBlockingQueue<>(10000);
        jobStatusQueue = new LinkedBlockingQueue<>(10000);
        addJobQueue = new LinkedBlockingQueue<>(10000);
        deleteJobQueue = new LinkedBlockingQueue<>(10000);

        DeploymentProperties deployment = DeploymentProperties.get();

        // standalone 单机部署，调度与执行同进程，两类事件都需要消费
        if (deployment.isWorkerEnabled()) {
            startJobEventExecutor.execute(new StartJobEventHandler());
        }
        if (deployment.isSchedulerEnabled()) {
            jobStatusEventExecutor.execute(new JobStatusEventHandler());
            addJobEventExecutor.execute(new AddJobEventHandler());
            deleteJobEventExecutor.execute(new DeleteJobEventHandler());
        }
    }

    public void pushStartJobEvent(JobStatusEvent startJobEvent) {
        try {
            startJobQueue.put(startJobEvent);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public JobStatusEvent takeStartJobEvent() {
        try {
            return startJobQueue.take();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    public void pushJobStatusEvent(JobStatusEvent jobStatusEvent) {
        try {
            jobStatusQueue.put(jobStatusEvent);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public JobStatusEvent takeJobStatusEvent() throws InterruptedException {
        return jobStatusQueue.take();
    }

    @Override
    public JobStatusEvent pollJobStatusEvent(long timeout, TimeUnit unit) throws InterruptedException {
        return jobStatusQueue.poll(timeout, unit);
    }

    @Override
    public JobStatusRetryStore statusRetryStore() {
        Environment environment = SpringUtil.getEnvironment();
        String directory = environment == null ? "./data/job-status-retry" :
            environment.getProperty("development.scheduler.job-status-retry-dir", "./data/job-status-retry");
        return JobStatusRetryStore.local(Path.of(directory));
    }

    @Override
    public void addJob(Job job) {
        try {
            addJobQueue.put(job);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void updateJob(Job job) {}

    @Override
    public void deleteJob(Job job) {
        try {
            deleteJobQueue.put(job);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public Job takeAddJobEvent() {
        try {
            return addJobQueue.take();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public Job takeDeleteJobEvent() {
        try {
            return deleteJobQueue.take();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }
}
