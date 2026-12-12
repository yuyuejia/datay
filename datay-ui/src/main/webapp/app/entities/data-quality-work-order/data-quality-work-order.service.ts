import axios from 'axios';

const baseApiUrl = 'api/data-quality-work-orders';

export type DataQualityWorkOrderStatus = 'PENDING' | 'ASSIGNED' | 'PROCESSING' | 'PENDING_VERIFY' | 'CLOSED' | 'CANCELLED';

export interface IDataQualityWorkOrderLog {
  id?: string;
  orderId?: string;
  action?: string;
  fromStatus?: string;
  toStatus?: string;
  operator?: string;
  comment?: string;
  createTime?: string;
}

export interface IDataQualityWorkOrder {
  id?: string;
  orderNo?: string;
  title?: string;
  description?: string;
  assetType?: string;
  assetNodeId?: string;
  assetName?: string;
  assetPath?: string;
  dataOwner?: string;
  dataSteward?: string;
  severity?: string;
  source?: string;
  sourceRefId?: string;
  sourceRefName?: string;
  sourceRefKey?: string;
  status?: DataQualityWorkOrderStatus;
  assignee?: string;
  verifier?: string;
  reporter?: string;
  dueTime?: string;
  assignTime?: string;
  acceptTime?: string;
  submitTime?: string;
  resolveTime?: string;
  closeTime?: string;
  rootCause?: string;
  fixAction?: string;
  verifyComment?: string;
  createTime?: string;
  updateTime?: string;
  creater?: string;
  updater?: string;
  overdue?: boolean;
  ageHours?: number;
  logs?: IDataQualityWorkOrderLog[];
}

export interface IDataQualityWorkOrderAction {
  assignee?: string;
  verifier?: string;
  comment?: string;
  rootCause?: string;
  fixAction?: string;
  verifyComment?: string;
  pass?: boolean;
  dueTime?: string;
}

export interface IDataQualityWorkOrderSummary {
  total: number;
  pending: number;
  assigned: number;
  processing: number;
  pendingVerify: number;
  closed: number;
  cancelled: number;
  overdue: number;
  myPending: number;
  avgResolveHours?: number | null;
  bySeverity: Record<string, number>;
}

export interface IDataQualityWorkOrderUserOption {
  login: string;
  firstName?: string;
  lastName?: string;
  displayName?: string;
}

export default class DataQualityWorkOrderService {
  retrieve(params: Record<string, any> = {}): Promise<any> {
    return axios.get(baseApiUrl, { params });
  }

  summary(): Promise<IDataQualityWorkOrderSummary> {
    return axios.get(`${baseApiUrl}/summary`).then(res => res.data);
  }

  candidates(): Promise<IDataQualityWorkOrderUserOption[]> {
    return axios.get(`${baseApiUrl}/candidates`).then(res => res.data);
  }

  byAsset(assetNodeId: string): Promise<IDataQualityWorkOrder[]> {
    return axios.get(`${baseApiUrl}/assets/${encodeURIComponent(assetNodeId)}`).then(res => res.data);
  }

  find(id: string): Promise<IDataQualityWorkOrder> {
    return axios.get(`${baseApiUrl}/${id}`).then(res => res.data);
  }

  logs(id: string): Promise<IDataQualityWorkOrderLog[]> {
    return axios.get(`${baseApiUrl}/${id}/logs`).then(res => res.data);
  }

  create(payload: IDataQualityWorkOrder): Promise<IDataQualityWorkOrder> {
    return axios.post(baseApiUrl, payload).then(res => res.data);
  }

  update(id: string, payload: IDataQualityWorkOrder): Promise<IDataQualityWorkOrder> {
    return axios.put(`${baseApiUrl}/${id}`, payload).then(res => res.data);
  }

  assign(id: string, payload: IDataQualityWorkOrderAction): Promise<IDataQualityWorkOrder> {
    return axios.post(`${baseApiUrl}/${id}/assign`, payload).then(res => res.data);
  }

  accept(id: string, payload: IDataQualityWorkOrderAction = {}): Promise<IDataQualityWorkOrder> {
    return axios.post(`${baseApiUrl}/${id}/accept`, payload).then(res => res.data);
  }

  submit(id: string, payload: IDataQualityWorkOrderAction): Promise<IDataQualityWorkOrder> {
    return axios.post(`${baseApiUrl}/${id}/submit`, payload).then(res => res.data);
  }

  verify(id: string, payload: IDataQualityWorkOrderAction): Promise<IDataQualityWorkOrder> {
    return axios.post(`${baseApiUrl}/${id}/verify`, payload).then(res => res.data);
  }

  close(id: string, payload: IDataQualityWorkOrderAction = {}): Promise<IDataQualityWorkOrder> {
    return axios.post(`${baseApiUrl}/${id}/close`, payload).then(res => res.data);
  }

  cancel(id: string, payload: IDataQualityWorkOrderAction = {}): Promise<IDataQualityWorkOrder> {
    return axios.post(`${baseApiUrl}/${id}/cancel`, payload).then(res => res.data);
  }

  reopen(id: string, payload: IDataQualityWorkOrderAction = {}): Promise<IDataQualityWorkOrder> {
    return axios.post(`${baseApiUrl}/${id}/reopen`, payload).then(res => res.data);
  }

  remove(id: string): Promise<void> {
    return axios.delete(`${baseApiUrl}/${id}`).then(res => res.data);
  }
}
