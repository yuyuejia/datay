package com.data.datafusion.service.jobevent;

import com.data.datafusion.domain.Job;
import java.util.concurrent.TimeUnit;

public interface IEventService {
    void pushStartJobEvent(JobStatusEvent startJobEvent);

    JobStatusEvent takeStartJobEvent();

    void pushJobStatusEvent(JobStatusEvent jobStatusEvent);

    JobStatusEvent takeJobStatusEvent() throws InterruptedException;
    JobStatusEvent pollJobStatusEvent(long timeout, TimeUnit unit) throws InterruptedException;
    JobStatusRetryStore statusRetryStore();

    void addJob(Job job);

    void updateJob(Job job);

    void deleteJob(Job job);

    Job takeAddJobEvent();

    Job takeDeleteJobEvent();
}
