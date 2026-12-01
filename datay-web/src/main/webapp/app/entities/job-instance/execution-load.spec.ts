import { describe, expect, it } from 'vitest';

import { buildExecutionLoadView, emptyExecutionLoadView } from './execution-load';
import { type IJobExecutionLoad, type IJobExecutionLoadBucket } from '@/shared/model/job-execution-load.model';

const bucket = (
  label: string,
  total: number,
  statusCounts: Record<string, number>,
  typeCounts: Record<string, number>,
): IJobExecutionLoadBucket => ({
  start: `2026-12-01T${label.slice(0, 2)}:00:00+08:00`,
  end: `2026-12-01T${label.slice(0, 2)}:59:59+08:00`,
  label,
  total,
  statusCounts,
  typeCounts,
});

const load = (buckets: IJobExecutionLoadBucket[]): IJobExecutionLoad => ({
  hours: buckets.length,
  startTime: '2026-12-01T00:00:00+08:00',
  endTime: '2026-12-02T00:00:00+08:00',
  totalCount: buckets.reduce((sum, item) => sum + item.total, 0),
  buckets,
});

describe('execution load view', () => {
  it('returns an empty view when there is no data', () => {
    expect(buildExecutionLoadView(null, 'status')).toEqual(emptyExecutionLoadView());
    expect(buildExecutionLoadView(load([]), 'type')).toEqual(emptyExecutionLoadView());
  });

  it('groups statuses and calculates summary and heights', () => {
    const view = buildExecutionLoadView(
      load([
        bucket('10:00', 3, { SUCCESSFUL: 2, FAILED: 1 }, { SQL: 2, ETL: 1 }),
        bucket('11:00', 2, { TIMEOUT: 1, RUNNING: 1 }, { SQL: 1, DAG: 1 }),
      ]),
      'status',
    );

    expect(view.legend.map(item => item.label)).toEqual(['成功', '失败', '运行中']);
    expect(view.legend.map(item => item.count)).toEqual([2, 2, 1]);
    expect(view.summary).toEqual({
      totalCount: 5,
      peakLabel: '10:00',
      peakCount: 3,
      failureRate: 40,
    });

    const first = view.hours[0];
    expect(first.label).toBe('10:00');
    expect(first.total).toBe(3);
    expect(first.heightPercent).toBe(100);
    expect(first.segments.map(segment => [segment.key, segment.count])).toEqual([
      ['SUCCESSFUL', 2],
      ['FAILED', 1],
    ]);
    expect(first.segments[0].percent).toBeCloseTo(66.67, 1);
    expect(first.segments[1].percent).toBeCloseTo(33.33, 1);
    expect(view.hours[1].heightPercent).toBeCloseTo(66.67, 1);
    expect(view.yTicks).toEqual([0, 1, 2, 3]);
    expect(view.niceMax).toBe(3);
  });

  it('sorts types by total and falls back to unknown labels', () => {
    const view = buildExecutionLoadView(
      load([bucket('10:00', 4, { SUCCESSFUL: 4 }, { SQL: 2, ETL: 1, '': 1 }), bucket('11:00', 1, { RUNNING: 1 }, { SQL: 1 })]),
      'type',
    );

    expect(view.legend.map(item => item.label)).toEqual(['SQL 任务', 'ETL 任务', '未知']);
    expect(view.legend.map(item => item.count)).toEqual([3, 1, 1]);
    expect(view.hours[0].segments.map(segment => segment.label)).toEqual(['SQL 任务', 'ETL 任务', '未知']);
  });

  it('handles a single bucket and zero totals without dividing by zero', () => {
    const view = buildExecutionLoadView(load([bucket('10:00', 0, {}, {})]), 'status');

    expect(view.hours).toHaveLength(1);
    expect(view.hours[0].heightPercent).toBe(0);
    expect(view.hours[0].segments).toEqual([]);
    expect(view.summary.peakLabel).toBe('-');
    expect(view.summary.failureRate).toBe(0);
    expect(view.yTicks).toEqual([0]);
  });
});
