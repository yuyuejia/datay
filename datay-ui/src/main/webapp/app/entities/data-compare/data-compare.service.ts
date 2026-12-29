import axios from 'axios';

const baseApiUrl = 'api/data-compare-tasks';
const resultApiUrl = 'api/data-compare-results';

export interface IDataCompareTable {
  leftTable?: string;
  rightTable?: string;
  leftWhere?: string;
  rightWhere?: string;
  keyColumns?: string;
  compareColumns?: string;
}

export interface IDataCompareTableResult {
  index?: number;
  leftTable?: string;
  rightTable?: string;
  leftRowCount?: number | null;
  rightRowCount?: number | null;
  sameRowCount?: number | null;
  diffRowCount?: number | null;
  onlyLeftCount?: number | null;
  onlyRightCount?: number | null;
  valueDiffCount?: number | null;
  resultPath?: string;
  summaryPath?: string;
  resultFormat?: string;
  downloadUrl?: string;
  summaryUrl?: string;
}

export interface IDataCompareResult {
  id?: string;
  taskId?: string;
  taskName?: string;
  jobId?: string;
  jobInstanceId?: string;
  instanceCode?: string;
  status?: string;
  startTime?: string;
  endTime?: string;
  leftRowCount?: number | null;
  rightRowCount?: number | null;
  sameRowCount?: number | null;
  diffRowCount?: number | null;
  onlyLeftCount?: number | null;
  onlyRightCount?: number | null;
  valueDiffCount?: number | null;
  compareRecordCount?: boolean;
  compareDetail?: boolean;
  outputDir?: string;
  resultPath?: string;
  summaryPath?: string;
  resultFormat?: string;
  jobMessage?: string;
  createTime?: string;
  downloadUrl?: string;
  tables?: IDataCompareTableResult[];
}

export interface IDataCompareTask {
  id?: string;
  taskName?: string;
  taskDesc?: string;
  leftDataSourceId?: string;
  leftSchema?: string;
  leftTable?: string;
  leftWhere?: string;
  rightDataSourceId?: string;
  rightSchema?: string;
  rightTable?: string;
  rightWhere?: string;
  keyColumns?: string;
  compareColumns?: string;
  compareRecordCount?: boolean;
  compareDetail?: boolean;
  ignoreCase?: boolean;
  trimWhitespace?: boolean;
  outputFormat?: string;
  outputDir?: string;
  jobId?: string;
  cron?: string;
  status?: string;
  lastStatus?: string;
  lastRunTime?: string;
  createTime?: string;
  updateTime?: string;
  creater?: string;
  tables?: IDataCompareTable[];
  lastResult?: IDataCompareResult;
}

export type CompensationDirection = 'LEFT_TO_RIGHT' | 'RIGHT_TO_LEFT';
export type CompensationSelectionMode = 'ROWS' | 'ALL';

export interface IDataCompareCompensationRequest {
  tableIndex?: number;
  diffType: 'ONLY_LEFT' | 'ONLY_RIGHT' | 'VALUE_DIFF';
  direction?: CompensationDirection;
  selectionMode?: CompensationSelectionMode;
  rowIds?: number[];
  requestId?: string;
}

export interface IDataCompareCompensationStatement {
  rowId?: number;
  sql?: string;
  parameters?: Array<{ name?: string; type?: string; value?: any }>;
}

export interface IDataCompareCompensationPreview {
  action?: 'INSERT' | 'UPDATE' | 'DELETE';
  diffType?: string;
  direction?: CompensationDirection;
  sourceSide?: string;
  targetSide?: string;
  sourceDataSourceName?: string;
  targetDataSourceName?: string;
  sourceSchema?: string;
  targetSchema?: string;
  sourceTable?: string;
  targetTable?: string;
  selectionMode?: CompensationSelectionMode;
  totalCount?: number;
  truncatedStatements?: boolean;
  statements?: IDataCompareCompensationStatement[];
  warnings?: string[];
}

export interface IDataCompareCompensationFailure {
  rowId?: number | string;
  keys?: Record<string, any>;
  message?: string;
}

export interface IDataCompareCompensation {
  id?: string;
  resultId?: string;
  taskId?: string;
  tableIndex?: number;
  leftTable?: string;
  rightTable?: string;
  diffType?: string;
  direction?: CompensationDirection;
  action?: string;
  selectionMode?: CompensationSelectionMode;
  status?: 'PENDING' | 'RUNNING' | 'SUCCESS' | 'PARTIAL_SUCCESS' | 'FAILED' | string;
  totalCount?: number;
  successCount?: number;
  skippedCount?: number;
  failedCount?: number;
  message?: string;
  createTime?: string;
  startTime?: string;
  endTime?: string;
  failureDetails?: IDataCompareCompensationFailure[];
}

export default class DataCompareService {
  retrieve(params: Record<string, any> = {}): Promise<any> {
    return axios.get(baseApiUrl, { params });
  }

  find(id: string): Promise<IDataCompareTask> {
    return axios.get(`${baseApiUrl}/${id}`).then(res => res.data);
  }

  create(task: IDataCompareTask): Promise<IDataCompareTask> {
    return axios.post(baseApiUrl, task).then(res => res.data);
  }

  update(task: IDataCompareTask): Promise<IDataCompareTask> {
    return axios.put(`${baseApiUrl}/${task.id}`, task).then(res => res.data);
  }

  delete(id: string): Promise<any> {
    return axios.delete(`${baseApiUrl}/${id}`);
  }

  execute(id: string): Promise<IDataCompareResult> {
    return axios.post(`${baseApiUrl}/${id}/execute`).then(res => res.data);
  }

  online(id: string, cron: string): Promise<IDataCompareTask> {
    return axios.post(`${baseApiUrl}/${id}/online`, null, { params: { cron } }).then(res => res.data);
  }

  offline(id: string): Promise<IDataCompareTask> {
    return axios.post(`${baseApiUrl}/${id}/offline`).then(res => res.data);
  }

  getResults(taskId: string, page = 0, size = 20): Promise<any> {
    return axios.get(`${baseApiUrl}/${taskId}/results`, { params: { page, size, sort: ['createTime,desc'] } });
  }

  getResult(id: string): Promise<IDataCompareResult> {
    return axios.get(`${resultApiUrl}/${id}`).then(res => res.data);
  }

  getResultByInstanceId(jobInstanceId: string): Promise<IDataCompareResult> {
    return axios.get(`${resultApiUrl}/by-instance-id/${encodeURIComponent(jobInstanceId)}`).then(res => res.data);
  }

  getResultByInstanceCode(instanceCode: string): Promise<IDataCompareResult> {
    return axios.get(`${resultApiUrl}/by-instance-code/${encodeURIComponent(instanceCode)}`).then(res => res.data);
  }

  previewResult(id: string, limit = 100, tableIndex = 0, diffType?: string): Promise<any> {
    const params: Record<string, any> = { limit, tableIndex };
    if (diffType) {
      params.diffType = diffType;
    }
    return axios.get(`${resultApiUrl}/${id}/preview`, { params }).then(res => res.data);
  }

  previewCompensation(resultId: string, payload: IDataCompareCompensationRequest): Promise<IDataCompareCompensationPreview> {
    return axios.post(`${resultApiUrl}/${encodeURIComponent(resultId)}/compensation/preview`, payload).then(res => res.data);
  }

  executeCompensation(resultId: string, payload: IDataCompareCompensationRequest): Promise<IDataCompareCompensation> {
    return axios.post(`${resultApiUrl}/${encodeURIComponent(resultId)}/compensation/execute`, payload).then(res => res.data);
  }

  getCompensation(resultId: string, compensationId: string): Promise<IDataCompareCompensation> {
    return axios
      .get(`${resultApiUrl}/${encodeURIComponent(resultId)}/compensation/${encodeURIComponent(compensationId)}`)
      .then(res => res.data);
  }

  getDownloadUrl(result: IDataCompareResult): string {
    if (result?.downloadUrl) {
      return this.apiUrl(result.downloadUrl);
    }
    if (result?.resultPath) {
      return `api/files/download?path=${encodeURIComponent(result.resultPath)}`;
    }
    return '';
  }

  getSummaryDownloadUrl(jobInstanceId: string): string {
    return this.apiUrl(`${resultApiUrl}/by-instance-id/${encodeURIComponent(jobInstanceId)}/summary`);
  }

  async downloadResultFile(result: IDataCompareResult, table?: IDataCompareTableResult): Promise<void> {
    const url = table?.downloadUrl ? this.apiUrl(table.downloadUrl) : this.getDownloadUrl(result);
    if (!url) {
      throw new Error('结果文件地址为空');
    }
    const path = table?.resultPath || result.resultPath;
    const fileName = path?.split('/').pop() || `diff_result_${result.jobInstanceId || ''}.csv`;
    await this.downloadBlob(url, fileName);
  }

  async downloadSummaryFile(jobInstanceId: string, table?: IDataCompareTableResult): Promise<void> {
    if (table?.summaryUrl) {
      const fileName = table.summaryPath?.split('/').pop() || `summary_${jobInstanceId}.csv`;
      await this.downloadBlob(this.apiUrl(table.summaryUrl), fileName);
      return;
    }
    await this.downloadBlob(this.getSummaryDownloadUrl(jobInstanceId), `summary_${jobInstanceId}.csv`);
  }

  async downloadAllResultFiles(result: IDataCompareResult): Promise<void> {
    if (!result?.jobInstanceId) {
      throw new Error('结果实例为空');
    }
    const url = this.apiUrl(`${resultApiUrl}/by-instance-id/${encodeURIComponent(result.jobInstanceId)}/download/all`);
    await this.downloadBlob(url, `diff_result_${result.jobInstanceId}.zip`);
  }

  async downloadAllSummaryFiles(jobInstanceId: string): Promise<void> {
    if (!jobInstanceId) {
      throw new Error('结果实例为空');
    }
    const url = this.apiUrl(`${resultApiUrl}/by-instance-id/${encodeURIComponent(jobInstanceId)}/summary/all`);
    await this.downloadBlob(url, `summary_${jobInstanceId}.zip`);
  }

  /**
   * 结果文件接口受 JWT 保护，必须通过 axios 携带 Authorization 下载，
   * 不能使用 window.open。
   */
  private async downloadBlob(url: string, fileName: string): Promise<void> {
    const response = await axios.get(url, { responseType: 'blob' });
    const blob = response.data as Blob;
    const objectUrl = window.URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = objectUrl;
    link.download = fileName;
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
    window.URL.revokeObjectURL(objectUrl);
  }

  /**
   * axios 拦截器会统一补 SERVER_API_URL（"/"），因此这里保持不带前导斜杠的 api/...。
   */
  private apiUrl(url: string): string {
    return (url || '').replace(/^\/+/, '');
  }
}
