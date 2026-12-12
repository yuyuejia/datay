export interface WorkOrderAssetRef {
  assetNodeId: string;
  assetName?: string;
  assetPath?: string;
  assetType?: string;
  dataOwner?: string;
  dataSteward?: string;
}

export const WORK_ORDER_STATUS_OPTIONS = [
  { value: 'PENDING', label: '待派单' },
  { value: 'ASSIGNED', label: '待接单' },
  { value: 'PROCESSING', label: '处理中' },
  { value: 'PENDING_VERIFY', label: '待复核' },
  { value: 'CLOSED', label: '已关闭' },
  { value: 'CANCELLED', label: '已取消' },
];

export const WORK_ORDER_STATUS_LABELS: Record<string, string> = Object.fromEntries(
  WORK_ORDER_STATUS_OPTIONS.map(item => [item.value, item.label]),
);

export const WORK_ORDER_STATUS_TAG_TYPES: Record<string, string> = {
  PENDING: 'warning',
  ASSIGNED: 'primary',
  PROCESSING: 'primary',
  PENDING_VERIFY: 'warning',
  CLOSED: 'success',
  CANCELLED: 'info',
};

export const WORK_ORDER_SEVERITY_OPTIONS = [
  { value: 'CRITICAL', label: '紧急' },
  { value: 'HIGH', label: '高' },
  { value: 'MEDIUM', label: '中' },
  { value: 'LOW', label: '低' },
];

export const WORK_ORDER_SEVERITY_LABELS: Record<string, string> = Object.fromEntries(
  WORK_ORDER_SEVERITY_OPTIONS.map(item => [item.value, item.label]),
);

export const WORK_ORDER_SEVERITY_TAG_TYPES: Record<string, string> = {
  CRITICAL: 'danger',
  HIGH: 'warning',
  MEDIUM: 'primary',
  LOW: 'info',
};

export const WORK_ORDER_SOURCE_LABELS: Record<string, string> = {
  ASSET_CATALOG: '资产目录',
  QUALITY_TASK: '质量检核',
  QUALITY_REPORT: '质量报告',
  MANUAL: '手工发起',
};

export const WORK_ORDER_ACTION_LABELS: Record<string, string> = {
  CREATE: '发起工单',
  ASSIGN: '派单',
  ACCEPT: '接单',
  SUBMIT: '提交处理',
  VERIFY_PASS: '复核通过',
  VERIFY_REJECT: '复核驳回',
  CLOSE: '关闭工单',
  CANCEL: '取消工单',
  REOPEN: '重新打开',
  UPDATE: '更新工单',
};

export const WORK_ORDER_ACTION_TAG_TYPES: Record<string, string> = {
  CREATE: 'primary',
  ASSIGN: 'primary',
  ACCEPT: 'primary',
  SUBMIT: 'warning',
  VERIFY_PASS: 'success',
  VERIFY_REJECT: 'danger',
  CLOSE: 'success',
  CANCEL: 'info',
  REOPEN: 'warning',
  UPDATE: 'info',
};

export const formatWorkOrderDate = (value?: string | number | null): string => {
  if (!value) {
    return '-';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return '-';
  }
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
};

export const extractErrorMessage = (error: any, fallback: string): string =>
  error?.response?.data?.detail || error?.response?.data?.title || error?.message || fallback;
