export interface IDataModel {
  id?: string;
  name?: string | null;
  code?: string | null;
  description?: string | null;
  directoryId?: string | null;
  modelType?: string | null;
  dimensionKind?: string | null;
  levelCount?: number | null;
  timeFieldName?: string | null;
  /** 时间维度选中的时间粒度（逗号分隔，如 YEAR,QUARTER,MONTH,DAY）。 */
  timeLevels?: string | null;
  /** 时间维度预置数据起始日期（yyyy-MM-dd）。 */
  timeStart?: string | null;
  /** 时间维度预置数据结束日期（yyyy-MM-dd）。 */
  timeEnd?: string | null;
  isRegistered?: boolean | null;
  project?: string | null;
  tenantId?: string | null;
  dataSourceId?: string | null;
  schemaName?: string | null;
  tableName?: string | null;
  /** 维度模型的默认显示字段（图表/筛选优先展示，通常为名称字段）。 */
  displayFieldName?: string | null;
  /** 上次物化使用的数据库特定配置。 */
  materializeOptions?: Record<string, string> | null;
  createTime?: Date | null;
  updateTime?: Date | null;
}

export class DataModel implements IDataModel {
  constructor(
    public id?: string,
    public name?: string | null,
    public code?: string | null,
    public description?: string | null,
    public directoryId?: string | null,
    public modelType?: string | null,
    public dimensionKind?: string | null,
    public levelCount?: number | null,
    public timeFieldName?: string | null,
    public timeLevels?: string | null,
    public timeStart?: string | null,
    public timeEnd?: string | null,
    public isRegistered?: boolean | null,
    public project?: string | null,
    public tenantId?: string | null,
    public dataSourceId?: string | null,
    public schemaName?: string | null,
    public tableName?: string | null,
    public displayFieldName?: string | null,
    public materializeOptions?: Record<string, string> | null,
    public createTime?: Date | null,
    public updateTime?: Date | null,
  ) {}
}
