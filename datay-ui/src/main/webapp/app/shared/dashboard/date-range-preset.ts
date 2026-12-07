import type { DateGranularity, DateRangePreset } from './types';

export interface DateRangePresetOption {
  value: DateRangePreset;
  label: string;
}

/** 日期范围筛选器可选的动态默认值；顺序即下拉展示顺序。 */
export const DATE_RANGE_PRESET_OPTIONS: ReadonlyArray<DateRangePresetOption> = [
  { value: 'today', label: '今天' },
  { value: 'yesterday', label: '昨天' },
  { value: 'last7Days', label: '最近 7 天' },
  { value: 'last30Days', label: '最近 30 天' },
  { value: 'thisWeek', label: '本周' },
  { value: 'lastWeek', label: '上周' },
  { value: 'thisMonth', label: '本月' },
  { value: 'lastMonth', label: '上月' },
  { value: 'thisYear', label: '今年' },
  { value: 'lastYear', label: '去年' },
];

const PRESET_LABELS = new Map(DATE_RANGE_PRESET_OPTIONS.map(option => [option.value, option.label] as const));

export const isDateRangePreset = (value: unknown): value is DateRangePreset =>
  typeof value === 'string' && PRESET_LABELS.has(value as DateRangePreset);

export const dateRangePresetLabel = (preset?: string | null): string =>
  preset && isDateRangePreset(preset) ? (PRESET_LABELS.get(preset) ?? preset) : (preset ?? '');

const pad = (value: number): string => String(value).padStart(2, '0');

const formatDate = (date: Date): string => `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;

/** 归一到当天零点，避免时分秒影响加减天数。 */
const startOfDay = (date: Date): Date => new Date(date.getFullYear(), date.getMonth(), date.getDate());

const addDays = (date: Date, days: number): Date => {
  const next = new Date(date);
  next.setDate(next.getDate() + days);
  return next;
};

/** 以周一为一周起点。 */
const startOfWeek = (date: Date): Date => addDays(startOfDay(date), -((date.getDay() + 6) % 7));

const startOfMonth = (date: Date): Date => new Date(date.getFullYear(), date.getMonth(), 1);

const lastDayOfMonth = (date: Date): Date => new Date(date.getFullYear(), date.getMonth() + 1, 0);

/**
 * 按当前日期解析动态默认值预设。
 *
 * <p>日期粒度输出 YYYY-MM-DD；日期时间粒度开始补 00:00:00、结束补 23:59:59。
 * 未知预设返回 null，调用方回退到固定默认值。
 */
export function resolveDateRangePreset(
  preset: string | null | undefined,
  granularity: DateGranularity = 'date',
  now: Date = new Date(),
): { start: string; end: string } | null {
  if (!isDateRangePreset(preset)) {
    return null;
  }
  const today = startOfDay(now);
  let start: Date;
  let end: Date;
  switch (preset) {
    case 'today':
      start = today;
      end = today;
      break;
    case 'yesterday':
      start = addDays(today, -1);
      end = start;
      break;
    case 'last7Days':
      start = addDays(today, -6);
      end = today;
      break;
    case 'last30Days':
      start = addDays(today, -29);
      end = today;
      break;
    case 'thisWeek':
      start = startOfWeek(today);
      end = today;
      break;
    case 'lastWeek':
      start = addDays(startOfWeek(today), -7);
      end = addDays(start, 6);
      break;
    case 'thisMonth':
      start = startOfMonth(today);
      end = today;
      break;
    case 'lastMonth': {
      start = new Date(today.getFullYear(), today.getMonth() - 1, 1);
      end = lastDayOfMonth(start);
      break;
    }
    case 'thisYear':
      start = new Date(today.getFullYear(), 0, 1);
      end = today;
      break;
    case 'lastYear':
      start = new Date(today.getFullYear() - 1, 0, 1);
      end = new Date(today.getFullYear() - 1, 11, 31);
      break;
    default:
      return null;
  }
  if (granularity === 'datetime') {
    return { start: `${formatDate(start)} 00:00:00`, end: `${formatDate(end)} 23:59:59` };
  }
  return { start: formatDate(start), end: formatDate(end) };
}
