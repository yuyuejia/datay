import { DATE_RANGE_PRESET_OPTIONS, dateRangePresetLabel, resolveDateRangePreset } from './date-range-preset';

// 2026-12-07 是周一。
const monday = new Date(2026, 11, 7, 15, 30, 45);

describe('date-range-preset', () => {
  it('exposes supported presets with labels', () => {
    expect(DATE_RANGE_PRESET_OPTIONS.map(option => option.value)).toEqual([
      'today',
      'yesterday',
      'last7Days',
      'last30Days',
      'thisWeek',
      'lastWeek',
      'thisMonth',
      'lastMonth',
      'thisYear',
      'lastYear',
    ]);
    expect(dateRangePresetLabel('today')).toBe('今天');
    expect(dateRangePresetLabel(undefined)).toBe('');
  });

  it('resolves each preset relative to the reference date', () => {
    expect(resolveDateRangePreset('today', 'date', monday)).toEqual({ start: '2026-12-07', end: '2026-12-07' });
    expect(resolveDateRangePreset('yesterday', 'date', monday)).toEqual({ start: '2026-12-06', end: '2026-12-06' });
    expect(resolveDateRangePreset('last7Days', 'date', monday)).toEqual({ start: '2026-12-01', end: '2026-12-07' });
    expect(resolveDateRangePreset('last30Days', 'date', monday)).toEqual({ start: '2026-11-08', end: '2026-12-07' });
    expect(resolveDateRangePreset('thisWeek', 'date', monday)).toEqual({ start: '2026-12-07', end: '2026-12-07' });
    expect(resolveDateRangePreset('lastWeek', 'date', monday)).toEqual({ start: '2026-11-30', end: '2026-12-06' });
    expect(resolveDateRangePreset('thisMonth', 'date', monday)).toEqual({ start: '2026-12-01', end: '2026-12-07' });
    expect(resolveDateRangePreset('lastMonth', 'date', monday)).toEqual({ start: '2026-11-01', end: '2026-11-30' });
    expect(resolveDateRangePreset('thisYear', 'date', monday)).toEqual({ start: '2026-01-01', end: '2026-12-07' });
    expect(resolveDateRangePreset('lastYear', 'date', monday)).toEqual({ start: '2025-01-01', end: '2025-12-31' });
  });

  it('treats Monday as the start of the week', () => {
    const sunday = new Date(2026, 11, 13);
    expect(resolveDateRangePreset('thisWeek', 'date', sunday)).toEqual({ start: '2026-12-07', end: '2026-12-13' });
    expect(resolveDateRangePreset('lastWeek', 'date', sunday)).toEqual({ start: '2026-11-30', end: '2026-12-06' });
  });

  it('fills time boundaries for datetime granularity', () => {
    expect(resolveDateRangePreset('today', 'datetime', monday)).toEqual({
      start: '2026-12-07 00:00:00',
      end: '2026-12-07 23:59:59',
    });
    expect(resolveDateRangePreset('lastMonth', 'datetime', monday)).toEqual({
      start: '2026-11-01 00:00:00',
      end: '2026-11-30 23:59:59',
    });
  });

  it('returns null for unknown preset', () => {
    expect(resolveDateRangePreset('tomorrow', 'date', monday)).toBeNull();
    expect(resolveDateRangePreset(undefined, 'date', monday)).toBeNull();
  });
});
