import { mount } from '@vue/test-utils';
import { ElDatePicker } from 'element-plus';
import { describe, expect, it, vi } from 'vitest';

import DashboardFilters from './DashboardFilters.vue';
import type { DashboardFilter, FilterValues } from './types';

const inputFilter: DashboardFilter = { id: 'keyword', type: 'input', label: '关键字' };

const mountFilters = (options: { manualQuery?: boolean; filters?: DashboardFilter[]; modelValue?: FilterValues } = {}) =>
  mount(DashboardFilters, {
    props: {
      filters: options.filters ?? [inputFilter],
      modelValue: options.modelValue ?? { keyword: '' },
      manualQuery: options.manualQuery,
    },
  });

const findButton = (wrapper: ReturnType<typeof mountFilters>, label: string) =>
  wrapper.findAll('button').find(button => button.text() === label);

describe('DashboardFilters manual query', () => {
  it('只更新草稿值，点击查询后才触发 search', async () => {
    const wrapper = mountFilters({ manualQuery: true });
    const input = wrapper.find('input');

    await input.setValue('华东');

    expect(wrapper.emitted('update:modelValue')).toBeUndefined();
    expect(wrapper.emitted('search')).toBeUndefined();

    await findButton(wrapper, '查询')!.trigger('click');

    expect(wrapper.emitted('search')).toEqual([[{ keyword: '华东' }]]);
    expect(wrapper.emitted('update:modelValue')).toBeUndefined();

    wrapper.unmount();
  });

  it('输入框回车等价点击查询', async () => {
    const wrapper = mountFilters({ manualQuery: true });
    const input = wrapper.find('input');

    await input.setValue('华南');
    await input.trigger('keyup.enter');

    expect(wrapper.emitted('search')).toEqual([[{ keyword: '华南' }]]);

    wrapper.unmount();
  });

  it('重置会恢复默认值并立即查询', async () => {
    const wrapper = mountFilters({
      manualQuery: true,
      filters: [{ ...inputFilter, defaultValue: '全部' }],
      modelValue: { keyword: '全部' },
    });

    await wrapper.find('input').setValue('华东');
    expect(wrapper.emitted('search')).toBeUndefined();

    await findButton(wrapper, '重置')!.trigger('click');

    expect(wrapper.emitted('search')).toEqual([[{ keyword: '全部' }]]);

    wrapper.unmount();
  });

  it('非手动模式下保持即时更新，且不显示查询按钮', async () => {
    const wrapper = mountFilters();
    const input = wrapper.find('input');

    await input.setValue('华北');

    expect(wrapper.emitted('update:modelValue')).toEqual([[{ keyword: '华北' }]]);
    expect(wrapper.emitted('search')).toBeUndefined();
    expect(findButton(wrapper, '查询')).toBeUndefined();

    wrapper.unmount();
  });
});

describe('DashboardFilters date range', () => {
  it('renders date pickers by default', () => {
    const filter: DashboardFilter = { id: 'created', type: 'dateRange', targets: [] };
    const wrapper = mountFilters({ filters: [filter], modelValue: { created: null } });
    const pickers = wrapper.findAllComponents(ElDatePicker);

    expect(pickers).toHaveLength(2);
    expect(pickers[0].props('type')).toBe('date');
    expect(pickers[0].props('format')).toBe('YYYY-MM-DD');
    expect(pickers[0].props('valueFormat')).toBe('YYYY-MM-DD');
    expect(pickers[0].props('placeholder')).toBe('开始日期');
    expect(pickers[1].props('placeholder')).toBe('结束日期');

    wrapper.unmount();
  });

  it('renders datetime pickers and emits second precision values', async () => {
    const filter: DashboardFilter = { id: 'created', type: 'dateRange', dateGranularity: 'datetime', targets: [] };
    const wrapper = mountFilters({ filters: [filter], modelValue: { created: null } });
    const pickers = wrapper.findAllComponents(ElDatePicker);

    expect(pickers).toHaveLength(2);
    expect(pickers[0].props('type')).toBe('datetime');
    expect(pickers[0].props('format')).toBe('YYYY-MM-DD HH:mm:ss');
    expect(pickers[0].props('valueFormat')).toBe('YYYY-MM-DD HH:mm:ss');
    expect(pickers[0].props('placeholder')).toBe('开始时间');
    expect(pickers[1].props('placeholder')).toBe('结束时间');

    const listenerProps = pickers[0].vm.$.vnode.props as Record<string, ((value: string) => void) | undefined>;
    const updateStart = listenerProps['onUpdate:modelValue'] ?? listenerProps['onUpdate:model-value'];
    expect(updateStart).toBeTypeOf('function');
    updateStart!('2026-01-01 08:30:00');
    await wrapper.vm.$nextTick();

    expect(wrapper.emitted('update:modelValue')).toEqual([[{ created: { start: '2026-01-01 08:30:00', end: '' } }]]);

    wrapper.unmount();
  });

  it('重置时按日期时间粒度归一化默认值', async () => {
    const filter: DashboardFilter = {
      id: 'created',
      type: 'dateRange',
      dateGranularity: 'datetime',
      defaultValue: { start: '2026-01-01', end: '2026-01-31' },
      targets: [],
    };
    const wrapper = mountFilters({
      manualQuery: true,
      filters: [filter],
      modelValue: { created: { start: '2026-02-01 08:00:00', end: '2026-02-02 09:00:00' } },
    });

    await findButton(wrapper, '重置')!.trigger('click');

    expect(wrapper.emitted('search')).toEqual([[{ created: { start: '2026-01-01 00:00:00', end: '2026-01-31 23:59:59' } }]]);

    wrapper.unmount();
  });

  it('重置时按当前日期解析动态默认值', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(2026, 11, 7, 9, 0, 0));
    try {
      const filter: DashboardFilter = {
        id: 'created',
        type: 'dateRange',
        defaultPreset: 'today',
        targets: [],
      };
      const wrapper = mountFilters({
        manualQuery: true,
        filters: [filter],
        modelValue: { created: { start: '2026-01-01', end: '2026-01-02' } },
      });

      await findButton(wrapper, '重置')!.trigger('click');

      expect(wrapper.emitted('search')).toEqual([[{ created: { start: '2026-12-07', end: '2026-12-07' } }]]);

      wrapper.unmount();
    } finally {
      vi.useRealTimers();
    }
  });
});
