export interface IJob {
  id?: string;
  jobName?: string | null;
  jobGroup?: string | null;
  directoryId?: string | null;
  type?: string | null;
  /** 仅前端展示用的任务分类（如数据迁移任务的底层 Job 类型同样为 ETL）。 */
  displayType?: string | null;
  cron?: string | null;
  retryCount?: number | null;
  timeoutSeconds?: number | null;
  priority?: number | null;
  jobContext?: string | null;
  status?: string | null;
  updateTime?: Date | null;
  createTime?: Date | null;
  project?: string | null;
  tenantId?: string | null;
}

export class Job implements IJob {
  constructor(
    public id?: string,
    public jobName?: string | null,
    public jobGroup?: string | null,
    public directoryId?: string | null,
    public type?: string | null,
    public cron?: string | null,
    public jobContext?: string | null,
    public status?: string | null,
    public updateTime?: Date | null,
    public createTime?: Date | null,
    public project?: string | null,
    public tenantId?: string | null,
    public retryCount?: number | null,
    public timeoutSeconds?: number | null,
    public priority?: number | null,
  ) {}
}
