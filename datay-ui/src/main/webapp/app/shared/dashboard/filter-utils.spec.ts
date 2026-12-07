import { describe, expect, it, vi } from 'vitest';

import { filtersFromQuery, initFilterValues } from './filter-utils';
import type { DashboardFilter } from './types';

const filters: DashboardFilter[] = [
  { id: 'region', type: 'select', defaultValue: '华东' },
  { id: 'cities', type: 'multiSelect' },
  { id: 'date', type: 'dateRange' },
  { id: 'keyword', type: 'input' },
];

describe('filter-utils', () => {
  it('initializes defaults by filter type', () => {
    expect(initFilterValues(filters)).toEqual({
      region: '华东',
      cities: [],
      date: null,
      keyword: undefined,
    });
  });

  it('keeps range defaults as objects', () => {
    const rangeFilters: DashboardFilter[] = [{ id: 'date', type: 'dateRange', defaultValue: { start: '2026-01-01', end: '2026-01-31' } }];
    expect(initFilterValues(rangeFilters)).toEqual({ date: { start: '2026-01-01', end: '2026-01-31' } });
  });

  it('restores values from query string', () => {
    expect(filtersFromQuery(filters, '?f_region=华南&f_cities=广州,深圳&f_keyword=手机')).toEqual({
      region: '华南',
      cities: ['广州', '深圳'],
      keyword: '手机',
    });
  });

  it('ignores unknown and missing query params', () => {
    expect(filtersFromQuery(filters, '?other=1')).toEqual({});
    expect(filtersFromQuery(undefined, '?f_region=华南')).toEqual({});
  });

  it('restores range filters from query string', () => {
    const rangeFilters: DashboardFilter[] = [
      { id: 'date', type: 'dateRange' },
      { id: 'amount', type: 'numberRange' },
    ];

    expect(filtersFromQuery(rangeFilters, '?f_date=2026-10-01,2026-10-31&f_amount=100,200')).toEqual({
      date: { start: '2026-10-01', end: '2026-10-31' },
      amount: { min: 100, max: 200 },
    });
    expect(filtersFromQuery(rangeFilters, '?f_date=2026-10-01~2026-10-31&f_amount=100~200')).toEqual({
      date: { start: '2026-10-01', end: '2026-10-31' },
      amount: { min: 100, max: 200 },
    });
    expect(filtersFromQuery(rangeFilters, '?f_date=2026-10-01')).toEqual({
      date: { start: '2026-10-01' },
    });
  });

  it('keeps datetime precision and fills missing time from query string', () => {
    const datetimeFilters: DashboardFilter[] = [{ id: 'created', type: 'dateRange', dateGranularity: 'datetime' }];

    expect(filtersFromQuery(datetimeFilters, '?f_created=' + encodeURIComponent('2026-01-01 00:00:00,2026-01-31 23:59:59'))).toEqual({
      created: { start: '2026-01-01 00:00:00', end: '2026-01-31 23:59:59' },
    });
    expect(filtersFromQuery(datetimeFilters, '?f_created=2026-10-01,2026-10-31')).toEqual({
      created: { start: '2026-10-01 00:00:00', end: '2026-10-31 23:59:59' },
    });
  });

  it('truncates datetime query values for date granularity', () => {
    const dateFilters: DashboardFilter[] = [{ id: 'created', type: 'dateRange' }];
    expect(filtersFromQuery(dateFilters, '?f_created=' + encodeURIComponent('2026-01-01 08:30:00,2026-01-31 18:45:59'))).toEqual({
      created: { start: '2026-01-01', end: '2026-01-31' },
    });
  });

  it('normalizes date range defaults by granularity', () => {
    const datetimeFilters: DashboardFilter[] = [
      {
        id: 'created',
        type: 'dateRange',
        dateGranularity: 'datetime',
        defaultValue: { start: '2026-01-01', end: '2026-01-31' },
      },
    ];
    expect(initFilterValues(datetimeFilters)).toEqual({
      created: { start: '2026-01-01 00:00:00', end: '2026-01-31 23:59:59' },
    });
  });

  it('resolves dynamic date range presets before fixed defaults', () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(2026, 11, 7, 10, 0, 0));
    try {
      const presetFilters: DashboardFilter[] = [
        { id: 'today', type: 'dateRange', defaultPreset: 'today' },
        { id: 'yesterday', type: 'dateRange', defaultPreset: 'yesterday' },
        { id: 'month', type: 'dateRange', dateGranularity: 'datetime', defaultPreset: 'thisMonth' },
        {
          id: 'fixed',
          type: 'dateRange',
          defaultPreset: 'today',
          defaultValue: { start: '2020-01-01', end: '2020-01-02' },
        },
      ];

      expect(initFilterValues(presetFilters)).toEqual({
        today: { start: '2026-12-07', end: '2026-12-07' },
        yesterday: { start: '2026-12-06', end: '2026-12-06' },
        month: { start: '2026-12-01 00:00:00', end: '2026-12-07 23:59:59' },
        fixed: { start: '2026-12-07', end: '2026-12-07' },
      });
    } finally {
      vi.useRealTimers();
    }
  });

  it('restores JSON range and multi-select values from query string', () => {
    const jsonFilters: DashboardFilter[] = [
      { id: 'date', type: 'dateRange' },
      { id: 'amount', type: 'numberRange' },
      { id: 'cities', type: 'multiSelect' },
    ];
    const search =
      '?f_date=' +
      encodeURIComponent('["2026-10-01","2026-10-31"]') +
      '&f_amount=' +
      encodeURIComponent('{"min":100,"max":200}') +
      '&f_cities=' +
      encodeURIComponent('["广州","深圳"]');

    expect(filtersFromQuery(jsonFilters, search)).toEqual({
      date: { start: '2026-10-01', end: '2026-10-31' },
      amount: { min: 100, max: 200 },
      cities: ['广州', '深圳'],
    });
  });

  it('drops malformed range values instead of leaking strings into filters', () => {
    const rangeFilters: DashboardFilter[] = [{ id: 'amount', type: 'numberRange' }];
    expect(filtersFromQuery(rangeFilters, '?f_amount=not-a-number')).toEqual({ amount: null });
  });
});
