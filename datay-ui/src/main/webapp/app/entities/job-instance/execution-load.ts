import { jobTypeLabel } from '@/shared/job/job-type';
import { type IJobExecutionLoad, type IJobExecutionLoadBucket } from '@/shared/model/job-execution-load.model';

export type ExecutionLoadDimension = 'status' | 'type';

export interface ExecutionLoadSeriesDefinition {
  key: string;
  label: string;
  color: string;
}

export interface ExecutionLoadSegment extends ExecutionLoadSeriesDefinition {
  count: number;
  /** 占当前小时总量的百分比，用于堆叠段高度。 */
  percent: number;
}

export interface ExecutionLoadHour {
  label: string;
  dateLabel: string;
  rangeLabel: string;
  total: number;
  /** 占纵轴最大值的百分比，用于整根柱子的高度。 */
  heightPercent: number;
  segments: ExecutionLoadSegment[];
}

export interface ExecutionLoadLegendItem extends ExecutionLoadSeriesDefinition {
  count: number;
}

export interface ExecutionLoadSummary {
  totalCount: number;
  peakLabel: string;
  peakCount: number;
  /** 失败率（失败 + 超时），保留 1 位小数。 */
  failureRate: number;
}

export interface ExecutionLoadView {
  hours: ExecutionLoadHour[];
  legend: ExecutionLoadLegendItem[];
  summary: ExecutionLoadSummary;
  yTicks: number[];
  niceMax: number;
}

const TYPE_COLORS = [
  '#1677ff',
  '#722ed1',
  '#00b42a',
  '#ff7d00',
  '#0fc6c2',
  '#eb2f96',
  '#2f54eb',
  '#f7ba1e',
  '#f53f3f',
  '#13c2c2',
  '#a0d911',
];

interface StatusSeriesDefinition extends ExecutionLoadSeriesDefinition {
  matches: (status: string) => boolean;
}

/**
 * 状态归并为 5 类，避免图例过多；失败率口径同时包含 FAILED 与 TIMEOUT。
 * OTHER 必须放在最后，作为兜底分类。
 */
const STATUS_SERIES: StatusSeriesDefinition[] = [
  {
    key: 'SUCCESSFUL',
    label: '成功',
    color: '#00b42a',
    matches: status => status === 'SUCCESSFUL' || status === 'SUCCESS',
  },
  {
    key: 'FAILED',
    label: '失败',
    color: '#f53f3f',
    matches: status => status === 'FAILED' || status === 'TIMEOUT',
  },
  {
    key: 'RUNNING',
    label: '运行中',
    color: '#1677ff',
    matches: status => status === 'RUNNING',
  },
  {
    key: 'WAITING',
    label: '等待中',
    color: '#ff7d00',
    matches: status => status === 'APPENDING' || status === 'WAITING',
  },
  {
    key: 'OTHER',
    label: '其他',
    color: '#86909c',
    matches: () => true,
  },
];

const normalizeStatus = (status: string): string => (status ?? '').trim().toUpperCase();

const resolveStatusKey = (status: string): string => STATUS_SERIES.find(series => series.matches(normalizeStatus(status)))?.key ?? 'OTHER';

const resolveTypeKey = (type: string): string => (type ?? '').trim() || 'UNKNOWN';

const resolveTypeLabel = (key: string): string => (key === 'UNKNOWN' ? '未知' : jobTypeLabel(key));

const resolveKey = (raw: string, dimension: ExecutionLoadDimension): string =>
  dimension === 'status' ? resolveStatusKey(raw) : resolveTypeKey(raw);

interface CountSource {
  statusCounts?: Record<string, number> | null;
  typeCounts?: Record<string, number> | null;
}

const resolveCounts = (source: CountSource, dimension: ExecutionLoadDimension) =>
  (dimension === 'status' ? source.statusCounts : source.typeCounts) ?? {};

const countBucket = (bucket: IJobExecutionLoadBucket, dimension: ExecutionLoadDimension): Map<string, number> => {
  const counts = new Map<string, number>();
  for (const [raw, value] of Object.entries(resolveCounts(bucket, dimension))) {
    const key = resolveKey(raw, dimension);
    counts.set(key, (counts.get(key) ?? 0) + (Number(value) || 0));
  }
  return counts;
};

const sumByKey = (buckets: IJobExecutionLoadBucket[], dimension: ExecutionLoadDimension): Map<string, number> => {
  const totals = new Map<string, number>();
  for (const bucket of buckets) {
    for (const [key, count] of countBucket(bucket, dimension)) {
      totals.set(key, (totals.get(key) ?? 0) + count);
    }
  }
  return totals;
};

const buildSeries = (totals: Map<string, number>, dimension: ExecutionLoadDimension): ExecutionLoadSeriesDefinition[] => {
  if (dimension === 'status') {
    return STATUS_SERIES.filter(series => (totals.get(series.key) ?? 0) > 0).map(series => ({
      key: series.key,
      label: series.label,
      color: series.color,
    }));
  }

  // 类型维度按总量倒序展示；颜色按排序后的顺序分配，保证不同租户下同一类型颜色稳定。
  return Array.from(totals.entries())
    .filter(([, count]) => count > 0)
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
    .map(([key], index) => ({
      key,
      label: resolveTypeLabel(key),
      color: TYPE_COLORS[index % TYPE_COLORS.length],
    }));
};

const buildAxis = (maxValue: number): { niceMax: number; yTicks: number[] } => {
  if (maxValue <= 0) {
    return { niceMax: 0, yTicks: [0] };
  }

  const rawStep = maxValue / 4;
  const magnitude = 10 ** Math.floor(Math.log10(rawStep));
  const normalized = rawStep / magnitude;
  const stepFactor = normalized <= 1 ? 1 : normalized <= 2 ? 2 : normalized <= 5 ? 5 : 10;
  const step = Math.max(1, Math.ceil(stepFactor * magnitude));
  const niceMax = Math.ceil(maxValue / step) * step;

  const yTicks: number[] = [];
  for (let value = 0; value <= niceMax; value += step) {
    yTicks.push(value);
  }
  return { niceMax, yTicks };
};

const formatHour = (iso?: string | null): string => {
  if (!iso) return '';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return '';
  return `${String(date.getHours()).padStart(2, '0')}:00`;
};

const formatDate = (iso?: string | null): string => {
  if (!iso) return '';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return '';
  return `${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
};

/** 基于小时标签推算下一个整点，避免依赖另一套时区格式化逻辑。 */
const nextHourLabel = (label: string): string => {
  const hour = Number.parseInt(label.slice(0, 2), 10);
  if (Number.isNaN(hour)) return '';
  return `${String((hour + 1) % 24).padStart(2, '0')}:00`;
};

export const emptyExecutionLoadView = (): ExecutionLoadView => ({
  hours: [],
  legend: [],
  summary: { totalCount: 0, peakLabel: '-', peakCount: 0, failureRate: 0 },
  yTicks: [0],
  niceMax: 0,
});

/**
 * 将接口返回的小时桶转换为图表可直接渲染的视图模型。
 * 纯函数便于单测，且切换维度时无需重新请求接口。
 */
export const buildExecutionLoadView = (
  data: IJobExecutionLoad | null | undefined,
  dimension: ExecutionLoadDimension,
): ExecutionLoadView => {
  const buckets = data?.buckets ?? [];
  if (!buckets.length) {
    return emptyExecutionLoadView();
  }

  const totals = sumByKey(buckets, dimension);
  const series = buildSeries(totals, dimension);
  const maxTotal = buckets.reduce((max, bucket) => Math.max(max, Number(bucket.total) || 0), 0);
  const { niceMax, yTicks } = buildAxis(maxTotal);

  const hours: ExecutionLoadHour[] = buckets.map(bucket => {
    const total = Number(bucket.total) || 0;
    const counts = countBucket(bucket, dimension);
    const segments = series
      .map(definition => {
        const count = counts.get(definition.key) ?? 0;
        return {
          ...definition,
          count,
          percent: total > 0 ? (count / total) * 100 : 0,
        };
      })
      .filter(segment => segment.count > 0);
    const label = bucket.label ?? formatHour(bucket.start);
    return {
      label,
      dateLabel: formatDate(bucket.start),
      rangeLabel: `${label}–${nextHourLabel(label)}`,
      total,
      heightPercent: niceMax > 0 ? Math.min(100, (total / niceMax) * 100) : 0,
      segments,
    };
  });

  const legend = series.map(definition => ({
    ...definition,
    count: totals.get(definition.key) ?? 0,
  }));

  const peak = buckets.reduce(
    (best, bucket) => {
      const total = Number(bucket.total) || 0;
      return total > best.total ? { total, label: bucket.label ?? formatHour(bucket.start) } : best;
    },
    { total: 0, label: '-' },
  );

  let failureCount = 0;
  let statusTotal = 0;
  for (const bucket of buckets) {
    for (const [raw, value] of Object.entries(bucket.statusCounts ?? {})) {
      const count = Number(value) || 0;
      statusTotal += count;
      if (resolveStatusKey(raw) === 'FAILED') {
        failureCount += count;
      }
    }
  }

  return {
    hours,
    legend,
    summary: {
      totalCount: Number(data?.totalCount) || hours.reduce((sum, hour) => sum + hour.total, 0),
      peakLabel: peak.label,
      peakCount: peak.total,
      failureRate: statusTotal > 0 ? Math.round((failureCount / statusTotal) * 1000) / 10 : 0,
    },
    yTicks,
    niceMax,
  };
};
