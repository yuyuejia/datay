import axios from 'axios';

import buildPaginationQueryOpts from '@/shared/sort/sorts';
import { type IJob } from '@/shared/model/job.model';
import type { ITaskOnlineDependencyPayload } from '@/shared/model/task-dependency.model';
import ETLTaskService from '@/entities/etl-task/etl-task.service';
import DataSyncService from '@/entities/data-sync/data-sync.service';

const baseApiUrl = 'api/jobs';

/**
 * Service for the DAG task orchestration (任务编排). A DAG orchestration is
 * persisted as a regular Job whose type is {@code DAG}.
 */
export default class DagJobService {
  /**
   * Query jobs. Supported extra query params: {@code type}, {@code typeNot}.
   */
  retrieve(paginationQuery?: any): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}?${buildPaginationQueryOpts(paginationQuery)}`)
        .then(res => {
          resolve(res);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  /** List the DAG orchestration jobs (paged). */
  retrieveDagJobs(paginationQuery?: any): Promise<any> {
    return this.retrieve({ ...paginationQuery, type: 'DAG' });
  }

  /** List all jobs used as candidate nodes on the design canvas, including nested DAG orchestrations. */
  retrieveCandidates(): Promise<IJob[]> {
    const etlTaskService = new ETLTaskService();
    const dataSyncService = new DataSyncService();
    return Promise.all([
      this.retrieve({
        page: 0,
        size: 1000,
        sort: ['type,asc', 'jobName,asc'],
        typeNot: 'DAG',
      }),
      this.retrieve({
        page: 0,
        size: 1000,
        sort: ['jobName,asc'],
        type: 'DAG',
      }),
      etlTaskService.retrieve({
        page: 0,
        size: 1000,
        sort: ['id,asc'],
        type: 'BATCH',
      }),
      dataSyncService.retrieve({
        page: 0,
        size: 1000,
        sort: ['id,asc'],
      }),
    ]).then(([jobRes, dagRes, batchTaskRes, dataSyncRes]) => {
      const batchJobIds = new Set<string>(
        (batchTaskRes.data || [])
          .map((task: any) => task?.jobId)
          .filter(Boolean)
          .map((jobId: any) => String(jobId)),
      );
      const dataSyncJobIds = new Set<string>(
        (dataSyncRes?.data || [])
          .map((task: any) => task?.jobCode)
          .filter(Boolean)
          .map((jobCode: any) => String(jobCode)),
      );
      return [...(jobRes.data || []), ...(dagRes.data || [])]
        .filter(
          (job: IJob) =>
            job.type !== 'METADATA_COLLECT' &&
            (job.type !== 'ETL' || batchJobIds.has(String(job.id)) || dataSyncJobIds.has(String(job.id))),
        )
        .map((job: IJob) => (job.type === 'ETL' && dataSyncJobIds.has(String(job.id)) ? { ...job, displayType: 'DATA_SYNC' } : job));
    });
  }

  /** 移动任务编排到指定目录；传 null 表示移动到根目录。 */
  moveToDirectory(id: string, directoryId: string | null): Promise<IJob> {
    return new Promise<IJob>((resolve, reject) => {
      axios
        .patch(`${baseApiUrl}/${id}/directory`, { directoryId })
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  find(id: string): Promise<IJob> {
    return new Promise<IJob>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${id}`)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  create(entity: IJob): Promise<IJob> {
    return new Promise<IJob>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}`, entity)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  update(entity: IJob): Promise<IJob> {
    return new Promise<IJob>((resolve, reject) => {
      axios
        .put(`${baseApiUrl}/${entity.id}`, entity)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  delete(id: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .delete(`${baseApiUrl}/${id}`)
        .then(res => {
          resolve(res);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  run(id: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}/${id}/run`)
        .then(res => {
          resolve(res);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  online(
    id: string,
    cron?: string,
    retryCount?: number,
    timeoutSeconds?: number,
    priority?: number,
    dependencies?: ITaskOnlineDependencyPayload[],
  ): Promise<IJob> {
    return new Promise<IJob>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}/${id}/online`, { dependencies }, { params: { cron, retryCount, timeoutSeconds, priority } })
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  offline(id: string): Promise<IJob> {
    return new Promise<IJob>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}/${id}/offline`)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }
}
