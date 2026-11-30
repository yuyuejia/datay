import type { Scene3DMapping, Scene3DPoi, Scene3DSpec } from '../types';

export interface Scene3DPoiState {
  id: string;
  label: string;
  value?: number;
  status?: string;
  color: string;
  /** 标记点缩放：有数值时按 1..1.6 映射。 */
  scale: number;
  /** 标签第二行：数值 + 单位，或 labelField 覆盖文案。 */
  valueText: string;
}

export interface Scene3DStatusLegendItem {
  key: string;
  label: string;
  color: string;
}

const STATUS_COLORS: Record<string, { color: string; label: string }> = {
  normal: { color: '#22d3ee', label: '正常' },
  warning: { color: '#f59e0b', label: '预警' },
  alarm: { color: '#ef4444', label: '告警' },
  offline: { color: '#64748b', label: '离线' },
  ok: { color: '#22c55e', label: '正常' },
  error: { color: '#ef4444', label: '异常' },
  正常: { color: '#22d3ee', label: '正常' },
  预警: { color: '#f59e0b', label: '预警' },
  告警: { color: '#ef4444', label: '告警' },
  离线: { color: '#64748b', label: '离线' },
  异常: { color: '#ef4444', label: '异常' },
};

export const SCENE3D_STATUS_LEGEND: Scene3DStatusLegendItem[] = [
  { key: 'normal', label: '正常', color: STATUS_COLORS.normal.color },
  { key: 'warning', label: '预警', color: STATUS_COLORS.warning.color },
  { key: 'alarm', label: '告警', color: STATUS_COLORS.alarm.color },
  { key: 'offline', label: '离线', color: STATUS_COLORS.offline.color },
];

export function resolveScene3DStatus(status?: string): { color: string; label: string } | undefined {
  if (!status) {
    return undefined;
  }
  const key = String(status).trim().toLowerCase();
  return STATUS_COLORS[key] ?? STATUS_COLORS[String(status).trim()];
}

function toNumber(value: unknown): number | undefined {
  if (value === null || value === undefined || value === '') {
    return undefined;
  }
  const parsed = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(parsed) ? parsed : undefined;
}

function formatNumber(value: number): string {
  if (Number.isInteger(value)) {
    return String(value);
  }
  return String(Math.round(value * 100) / 100);
}

function thresholdColor(value: number | undefined, mapping: Scene3DMapping): string | undefined {
  const thresholds = mapping.thresholds ?? [];
  if (value === undefined || thresholds.length === 0) {
    return undefined;
  }
  const sorted = [...thresholds].sort((left, right) => left.upTo - right.upTo);
  for (const threshold of sorted) {
    if (value <= threshold.upTo) {
      return threshold.color;
    }
  }
  return sorted[sorted.length - 1]?.color;
}

/**
 * 把数据集行映射为每个 POI 的显示状态。
 *
 * <p>映射优先级：statusField 状态色 > thresholds 数值色 > POI 自带颜色 > 主题色。
 * 数值同时用于标记点缩放和标签第二行文案。
 */
export function buildScene3DPoiStates(
  spec: Scene3DSpec,
  rows: Array<Record<string, any>> | undefined,
  themeColor = '#2fa8ff',
): Record<string, Scene3DPoiState> {
  const mapping = spec.mapping ?? {};
  const pois = spec.pois ?? [];
  const keyField = mapping.keyField || 'poi_id';
  const rowByKey = new Map<string, Record<string, any>>();
  for (const row of rows ?? []) {
    const key = row?.[keyField];
    if (key !== null && key !== undefined && String(key) !== '') {
      rowByKey.set(String(key), row);
    }
  }

  const values = (rows ?? [])
    .map(row => (mapping.valueField ? toNumber(row?.[mapping.valueField]) : undefined))
    .filter((value): value is number => value !== undefined);
  const minValue = values.length > 0 ? Math.min(...values) : 0;
  const maxValue = values.length > 0 ? Math.max(...values) : 0;

  const states: Record<string, Scene3DPoiState> = {};
  for (const poi of pois) {
    const row = rowByKey.get(poi.id);
    const value = row && mapping.valueField ? toNumber(row[mapping.valueField]) : undefined;
    const status = row && mapping.statusField ? String(row[mapping.statusField] ?? '') : '';
    const statusMeta = resolveScene3DStatus(status);
    const color = statusMeta?.color ?? thresholdColor(value, mapping) ?? poi.color ?? themeColor;
    const labelOverride = row && mapping.labelField ? String(row[mapping.labelField] ?? '') : '';
    const valueText = labelOverride || (value !== undefined ? `${formatNumber(value)}${mapping.unit ?? ''}` : '');
    const scale = value !== undefined && maxValue > minValue ? 1 + ((value - minValue) / (maxValue - minValue)) * 0.6 : 1;
    states[poi.id] = {
      id: poi.id,
      label: poi.label,
      ...(value !== undefined ? { value } : {}),
      ...(status ? { status } : {}),
      color,
      scale,
      valueText,
    };
  }
  return states;
}

/** 当前数据里实际出现的状态，用于图例只展示有意义的项。 */
export function collectScene3DStatuses(states: Record<string, Scene3DPoiState>): Scene3DStatusLegendItem[] {
  const keys = new Set<string>();
  Object.values(states).forEach(state => {
    const meta = resolveScene3DStatus(state.status);
    if (meta) {
      keys.add(meta.label);
    }
  });
  return SCENE3D_STATUS_LEGEND.filter(item => keys.has(item.label));
}

/** 无数据时给演示场景一组可读的默认状态。 */
export function buildDemoScene3DPoiStates(pois: Scene3DPoi[], themeColor = '#2fa8ff'): Record<string, Scene3DPoiState> {
  const demoStatus: Record<string, string> = {
    site: 'normal',
    plume: 'warning',
    geology: 'normal',
    prediction: 'normal',
    risk: 'alarm',
  };
  const states: Record<string, Scene3DPoiState> = {};
  for (const poi of pois) {
    const meta = resolveScene3DStatus(demoStatus[poi.id]);
    states[poi.id] = {
      id: poi.id,
      label: poi.label,
      color: meta?.color ?? poi.color ?? themeColor,
      scale: poi.id === 'risk' ? 1.35 : 1,
      valueText: '',
    };
  }
  return states;
}
