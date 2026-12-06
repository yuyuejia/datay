import { flushPromises, mount } from '@vue/test-utils';
import { describe, expect, it, vi } from 'vitest';

import ExecutionLoadPanel from './ExecutionLoadPanel.vue';
import { type IJobExecutionLoad } from '@/shared/model/job-execution-load.model';

const sampleLoad = (): IJobExecutionLoad => ({
  hours: 2,
  startTime: '2026-12-01T10:00:00+08:00',
  endTime: '2026-12-01T12:00:00+08:00',
  totalCount: 3,
  buckets: [
    {
      start: '2026-12-01T10:00:00+08:00',
      end: '2026-12-01T11:00:00+08:00',
      label: '10:00',
      total: 2,
      statusCounts: { SUCCESSFUL: 2 },
      typeCounts: { SQL: 2 },
    },
    {
      start: '2026-12-01T11:00:00+08:00',
      end: '2026-12-01T12:00:00+08:00',
      label: '11:00',
      total: 1,
      statusCounts: { FAILED: 1 },
      typeCounts: { ETL: 1 },
    },
  ],
});

const mountPanel = (load: IJobExecutionLoad) => {
  const getExecutionLoad = vi.fn().mockResolvedValue(load);
  const wrapper = mount(ExecutionLoadPanel, {
    global: {
      stubs: { 'font-awesome-icon': true },
      provide: {
        jobInstanceService: () => ({ getExecutionLoad }),
      },
    },
  });
  return { wrapper, getExecutionLoad };
};

describe('ExecutionLoadPanel', () => {
  it('loads and renders the execution load summary', async () => {
    const { wrapper, getExecutionLoad } = mountPanel(sampleLoad());
    await flushPromises();

    expect(getExecutionLoad).toHaveBeenCalledTimes(1);
    expect(getExecutionLoad.mock.calls[0][0]).toBe(24);
    expect(wrapper.text()).toContain('最近24 小时执行总数');
    expect(wrapper.text()).toContain('10:00');
    expect(wrapper.text()).toContain('33.3%');
  });

  it('switches between status and type dimensions without reloading', async () => {
    const { wrapper, getExecutionLoad } = mountPanel(sampleLoad());
    await flushPromises();

    expect(wrapper.text()).toContain('成功');
    expect(wrapper.text()).not.toContain('SQL 任务');

    const typeButton = wrapper.findAll('.load-switch-btn')[1];
    await typeButton.trigger('click');

    expect(wrapper.text()).toContain('SQL 任务');
    expect(wrapper.text()).toContain('ETL 任务');
    expect(getExecutionLoad).toHaveBeenCalledTimes(1);
  });

  it('collapses and expands the chart', async () => {
    const { wrapper } = mountPanel(sampleLoad());
    await flushPromises();

    expect(wrapper.find('.load-body').element.style.display).not.toBe('none');
    await wrapper.find('.load-toggle').trigger('click');
    expect(wrapper.find('.load-body').element.style.display).toBe('none');
    expect(wrapper.find('.load-toggle').text()).toBe('展开');
    await wrapper.find('.load-toggle').trigger('click');
    expect(wrapper.find('.load-body').element.style.display).not.toBe('none');
    expect(wrapper.find('.load-toggle').text()).toBe('收起');
  });

  it('shows an empty state when there is no load data', async () => {
    const { wrapper } = mountPanel({ ...sampleLoad(), totalCount: 0, buckets: [] });
    await flushPromises();

    expect(wrapper.text()).toContain('近 24 小时暂无任务执行记录');
  });
});
