export interface IJobExecutionLoadBucket {
  start: string;
  end: string;
  label: string;
  total: number;
  /** 原始任务状态 -> 实例数量。 */
  statusCounts: Record<string, number>;
  /** 原始任务类型 -> 实例数量。 */
  typeCounts: Record<string, number>;
}

export interface IJobExecutionLoad {
  hours: number;
  startTime: string;
  endTime: string;
  totalCount: number;
  buckets: IJobExecutionLoadBucket[];
}
