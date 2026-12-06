import axios from 'axios';

import type { Aggregation, DashboardSpec, DatasetResult, FilterValues } from './types';

const baseApiUrl = 'api/analysis-dashboards';

export interface AnalysisDashboard {
  id?: string;
  name: string;
  code?: string;
  description?: string;
  dataSourceId?: string;
  /** 所属目录 id，对应 dp_etl_task_directory（task_type=ANALYSIS_DASHBOARD）。 */
  directoryId?: string;
  spec?: string;
  status?: string;
  createTime?: string;
  updateTime?: string;
}

export interface FilterOptionResult {
  values: string[];
  total: number;
}

export interface BatchDatasetResult {
  datasets: Record<string, DatasetResult>;
  widgets?: Record<string, DatasetResult>;
  errors?: Record<string, string>;
  widgetErrors?: Record<string, string>;
}

export interface DashboardQuery {
  id: string;
  datasetId: string;
  sortField?: string;
  sortOrder?: 'asc' | 'desc';
  limit?: number;
  offset?: number;
  /** 服务端聚合分组字段。 */
  groupFields?: string[];
  /** 服务端聚合度量。 */
  aggregations?: Array<{ field: string; agg: Aggregation }>;
  /** 联动等运行时附加条件；由服务端并入数据集查询，不写入数据集定义。 */
  conditions?: Array<{ field: string; values: Array<string | number> }>;
}

/** 图表明细下钻请求体：点击维度 + 当前筛选器 + 分页排序。 */
export interface DrillQuery {
  datasetId: string;
  dimensions: Array<{ field: string; values: Array<string | number> }>;
  filterValues?: FilterValues;
  limit?: number;
  offset?: number;
  sortField?: string;
  sortOrder?: 'asc' | 'desc';
}

/**
 * 分析看板服务：看板 CRUD、数据集取数、筛选器选项、spec 预检。
 *
 * 同时被主应用（设计 / 管理页）与独立看板页引用。
 */
export default class DashboardService {
  list(params: { page?: number; size?: number; search?: string; directoryId?: string } = {}): Promise<AnalysisDashboard[]> {
    const query: Record<string, any> = {
      page: params.page ?? 0,
      size: params.size ?? 20,
    };
    if (params.search) {
      query.search = params.search;
    }
    if (params.directoryId) {
      query.directoryId = params.directoryId;
    }
    return axios.get(baseApiUrl, { params: query, headers: { 'Cache-Control': 'no-cache' } }).then(res => res.data);
  }

  get(id: string): Promise<AnalysisDashboard> {
    return axios.get(`${baseApiUrl}/${id}`).then(res => res.data);
  }

  getByCode(code: string): Promise<AnalysisDashboard> {
    return axios.get(`${baseApiUrl}/by-code/${encodeURIComponent(code)}`).then(res => res.data);
  }

  create(dto: AnalysisDashboard): Promise<AnalysisDashboard> {
    return axios.post(baseApiUrl, dto).then(res => res.data);
  }

  update(id: string, dto: AnalysisDashboard): Promise<AnalysisDashboard> {
    return axios.put(`${baseApiUrl}/${id}`, dto).then(res => res.data);
  }

  remove(id: string): Promise<void> {
    return axios.delete(`${baseApiUrl}/${id}`).then(() => undefined);
  }

  /** 移动看板到指定目录；directoryId 为 null 表示移动到未分类。 */
  moveToDirectory(id: string, directoryId: string | null): Promise<AnalysisDashboard> {
    return axios.patch(`${baseApiUrl}/${id}/directory`, { directoryId }).then(res => res.data);
  }

  queryDataset(id: string, datasetId: string, filterValues?: FilterValues): Promise<DatasetResult> {
    return axios.post(`${baseApiUrl}/${id}/datasets/${encodeURIComponent(datasetId)}/query`, filterValues ?? {}).then(res => res.data);
  }

  previewDataset(spec: DashboardSpec, datasetId: string, filterValues?: FilterValues, dataSourceId?: string): Promise<DatasetResult> {
    return axios
      .post(`${baseApiUrl}/preview-dataset`, {
        spec,
        datasetId,
        filterValues: filterValues ?? {},
        dataSourceId,
      })
      .then(res => res.data);
  }

  queryDatasets(id: string, datasetIds: string[], filterValues?: FilterValues): Promise<BatchDatasetResult> {
    return axios
      .post(`${baseApiUrl}/${id}/query`, {
        datasetIds,
        filterValues: filterValues ?? {},
      })
      .then(res => res.data);
  }

  queryWidgets(id: string, datasetIds: string[], queries: DashboardQuery[], filterValues?: FilterValues): Promise<BatchDatasetResult> {
    return axios
      .post(`${baseApiUrl}/${id}/query`, {
        datasetIds,
        queries,
        filterValues: filterValues ?? {},
      })
      .then(res => res.data);
  }

  previewDatasets(
    spec: DashboardSpec,
    datasetIds: string[],
    filterValues?: FilterValues,
    dataSourceId?: string,
  ): Promise<BatchDatasetResult> {
    return axios
      .post(`${baseApiUrl}/preview-query`, {
        spec,
        datasetIds,
        filterValues: filterValues ?? {},
        dataSourceId,
      })
      .then(res => res.data);
  }

  previewWidgets(
    spec: DashboardSpec,
    datasetIds: string[],
    queries: DashboardQuery[],
    filterValues?: FilterValues,
    dataSourceId?: string,
  ): Promise<BatchDatasetResult> {
    return axios
      .post(`${baseApiUrl}/preview-query`, {
        spec,
        datasetIds,
        queries,
        filterValues: filterValues ?? {},
        dataSourceId,
      })
      .then(res => res.data);
  }

  /** 已保存看板的图表明细下钻。 */
  drill(id: string, body: DrillQuery): Promise<DatasetResult> {
    return axios.post(`${baseApiUrl}/${id}/drill`, body).then(res => res.data);
  }

  /** 未保存看板的图表明细下钻预览。 */
  previewDrill(spec: DashboardSpec, body: DrillQuery, dataSourceId?: string): Promise<DatasetResult> {
    return axios.post(`${baseApiUrl}/preview-drill`, { ...body, spec, dataSourceId }).then(res => res.data);
  }

  loadFilterOptions(id: string, filterId: string, keyword?: string): Promise<FilterOptionResult> {
    return axios
      .get(`${baseApiUrl}/${id}/filters/${encodeURIComponent(filterId)}/options`, { params: keyword ? { keyword } : {} })
      .then(res => res.data);
  }

  previewFilterOptions(spec: DashboardSpec, filterId: string, keyword?: string): Promise<FilterOptionResult> {
    return axios.post(`${baseApiUrl}/preview-filter-options`, { spec, filterId, keyword }).then(res => res.data);
  }

  validateSpec(spec: DashboardSpec | string): Promise<DashboardSpec> {
    return axios.post(`${baseApiUrl}/validate-spec`, { spec }).then(res => res.data);
  }

  /** 解析看板 DTO 中的 spec 字符串。 */
  static parseSpec(dashboard: AnalysisDashboard): DashboardSpec {
    if (!dashboard?.spec) {
      throw new Error('看板定义为空');
    }
    return typeof dashboard.spec === 'string' ? JSON.parse(dashboard.spec) : (dashboard.spec as unknown as DashboardSpec);
  }
}
