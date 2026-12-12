import axios from 'axios';

const baseApiUrl = 'api/data-quality-reports';

export interface IDataQualityDimension {
  dimension?: string;
  label?: string;
  totalRules?: number;
  passRules?: number;
  warnRules?: number;
  failRules?: number;
  passRate?: number | null;
  covered?: boolean;
}

export interface IDataQualityReportSummary {
  totalTasks?: number;
  executedTasks?: number;
  passTasks?: number;
  warnTasks?: number;
  failTasks?: number;
  notRunTasks?: number;
  totalRules?: number;
  passRules?: number;
  warnRules?: number;
  failRules?: number;
  checkedRows?: number;
  invalidRows?: number;
  passRate?: number;
  dimensions?: IDataQualityDimension[];
}

export interface IDataQualityReportTaskRow {
  taskId?: string;
  taskName?: string;
  dataSourceId?: string;
  schemaName?: string;
  tableName?: string;
  jobId?: string;
  jobInstanceId?: string;
  instanceCode?: string;
  startTime?: string;
  status?: string;
  overallStatus?: string;
  totalRules?: number;
  passRules?: number;
  warnRules?: number;
  failRules?: number;
  checkedRows?: number;
  invalidRows?: number;
  runCount?: number;
}

export interface IDataQualityReportRuleRow {
  taskId?: string;
  taskName?: string;
  schemaName?: string;
  tableName?: string;
  ruleKey?: string;
  ruleName?: string;
  columnName?: string;
  ruleType?: string;
  severity?: string;
  checkedRows?: number;
  invalidRows?: number;
  invalidRatio?: number;
  status?: string;
  message?: string;
}

export interface IDataQualityReportTrendPoint {
  date?: string;
  totalTasks?: number;
  passTasks?: number;
  warnTasks?: number;
  failTasks?: number;
  passRate?: number;
  failedRules?: number;
}

export interface IDataQualityReportInstance {
  id?: string;
  reportId?: string;
  reportName?: string;
  instanceCode?: string;
  title?: string;
  periodStart?: string;
  periodEnd?: string;
  status?: string;
  overallStatus?: string;
  generatedTime?: string;
  tenantId?: string;
  summary?: IDataQualityReportSummary;
  tasks?: IDataQualityReportTaskRow[];
  failedRules?: IDataQualityReportRuleRow[];
  trend?: IDataQualityReportTrendPoint[];
}

export interface IDataQualityReportContentConfig {
  showSummary?: boolean;
  showTrend?: boolean;
  showDimensions?: boolean;
  showTaskDetail?: boolean;
  showFailedRules?: boolean;
  failedRuleTopN?: number;
}

export interface IDataQualityReport {
  id?: string;
  reportName?: string;
  reportDesc?: string;
  taskIds?: string[];
  windowType?: string;
  windowDays?: number;
  contentConfig?: IDataQualityReportContentConfig;
  enabled?: boolean;
  createTime?: string;
  updateTime?: string;
  creater?: string;
  tenantId?: string;
  taskCount?: number;
  lastGeneratedTime?: string;
  lastOverallStatus?: string;
  lastInstance?: IDataQualityReportInstance;
}

export default class DataQualityReportService {
  retrieve(params: Record<string, any> = {}): Promise<any> {
    return axios.get(baseApiUrl, { params });
  }

  find(id: string): Promise<IDataQualityReport> {
    return axios.get(`${baseApiUrl}/${id}`).then(res => res.data);
  }

  create(report: IDataQualityReport): Promise<IDataQualityReport> {
    return axios.post(baseApiUrl, report).then(res => res.data);
  }

  update(report: IDataQualityReport): Promise<IDataQualityReport> {
    return axios.put(`${baseApiUrl}/${report.id}`, report).then(res => res.data);
  }

  delete(id: string): Promise<any> {
    return axios.delete(`${baseApiUrl}/${id}`);
  }

  generate(id: string): Promise<IDataQualityReportInstance> {
    return axios.post(`${baseApiUrl}/${id}/generate`).then(res => res.data);
  }

  getInstances(reportId: string, page = 0, size = 50): Promise<any> {
    return axios.get(`${baseApiUrl}/${reportId}/instances`, { params: { page, size, sort: ['generatedTime,desc'] } });
  }

  getInstance(instanceId: string): Promise<IDataQualityReportInstance> {
    return axios.get(`${baseApiUrl}/instances/${instanceId}`).then(res => res.data);
  }

  async downloadInstance(instanceId: string, fileName?: string): Promise<void> {
    const response = await axios.get(`${baseApiUrl}/instances/${instanceId}/export`, { responseType: 'blob' });
    const objectUrl = window.URL.createObjectURL(response.data as Blob);
    const link = document.createElement('a');
    link.href = objectUrl;
    link.download = fileName || `data-quality-report-${instanceId}.csv`;
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
    window.URL.revokeObjectURL(objectUrl);
  }
}
