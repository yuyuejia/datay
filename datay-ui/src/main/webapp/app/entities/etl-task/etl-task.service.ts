import axios from 'axios';

import buildPaginationQueryOpts from '@/shared/sort/sorts';

import { type IETLTask, type IETLTaskImportResult, type IETLTaskTransfer } from '@/shared/model/etl-task.model';
import type { IJobInstance } from '@/shared/model/job-instance.model';
import type { ITaskOnlineDependencyPayload } from '@/shared/model/task-dependency.model';

const baseApiUrl = 'api/etl-tasks';

export default class ETLTaskService {
  find(id: string): Promise<IETLTask> {
    return new Promise<IETLTask>((resolve, reject) => {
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

  /** 导出单个 ETL 任务为可移植的 JSON。 */
  exportTask(id: string): Promise<IETLTaskTransfer> {
    return new Promise<IETLTaskTransfer>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${id}/export`)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  /** 从导出的 JSON 导入一个新的 ETL 任务（离线）。 */
  importTask(transfer: IETLTaskTransfer): Promise<IETLTaskImportResult> {
    return new Promise<IETLTaskImportResult>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}/import`, transfer)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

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

  create(entity: IETLTask): Promise<IETLTask> {
    return new Promise<IETLTask>((resolve, reject) => {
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

  update(entity: IETLTask): Promise<IETLTask> {
    return new Promise<IETLTask>((resolve, reject) => {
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

  partialUpdate(entity: IETLTask): Promise<IETLTask> {
    return new Promise<IETLTask>((resolve, reject) => {
      axios
        .patch(`${baseApiUrl}/${entity.id}`, entity)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  /** 移动任务到指定目录；传 null 表示移动到未分类。 */
  moveToDirectory(id: string, directoryId: string | null): Promise<IETLTask> {
    return new Promise<IETLTask>((resolve, reject) => {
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

  run(id: string): Promise<IJobInstance> {
    return new Promise<IJobInstance>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}/${id}/run`)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  debug(task: any, rowLimit: number, targetNodeId?: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}/debug`, { task, rowLimit, targetNodeId: targetNodeId || null })
        .then(res => {
          resolve(res.data);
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
  ): Promise<IETLTask> {
    return new Promise<IETLTask>((resolve, reject) => {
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

  offline(id: string): Promise<IETLTask> {
    return new Promise<IETLTask>((resolve, reject) => {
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

  getTaskInstances(taskId: string, paginationQuery?: any): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${taskId}/instances?${buildPaginationQueryOpts(paginationQuery)}`)
        .then(res => {
          resolve(res);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  /** 终止运行中的任务实例。 */
  stopTaskInstance(instanceCode: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      if (!instanceCode) {
        reject(new Error('任务实例编码为空，无法终止'));
        return;
      }
      axios
        .post(`api/worker/${encodeURIComponent(instanceCode)}/stop`)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  getTaskLog(
    jobCode: string,
    jobInstanceCode: string,
    offset: number = 0,
    maxSize: number = 10485760,
    tailLines: number = 0,
  ): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`api/worker/log`, {
          params: {
            jobCode,
            jobInstanceCode,
            offset,
            maxSize,
            tailLines,
          },
        })
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }
}
