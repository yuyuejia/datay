import { mount } from '@vue/test-utils';
import { describe, expect, it, vi } from 'vitest';

import InfluxDBInputConfig from './InfluxDBInputConfig.vue';

vi.mock('@/components/DataSourceSelector.vue', () => ({
  default: {
    name: 'DataSourceSelector',
    props: ['type', 'datasourceId', 'schema', 'dataSourceType'],
    emits: ['selected'],
    template: '<div class="data-source-selector-stub" />',
  },
}));

const mountConfig = (config: Record<string, unknown> = {}) =>
  mount(InfluxDBInputConfig, {
    props: {
      node: { id: 'n1', data: { config } },
    },
  });

describe('InfluxDBInputConfig 配置界面', () => {
  it('全量同步默认不设置起止时间，保存时读取所有数据', async () => {
    const wrapper = mountConfig({ sourceId: 'ds1', schema: 'iot_demo', measurement: 'cpu' });

    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({
      sourceId: 'ds1',
      schema: 'iot_demo',
      measurement: 'cpu',
      syncMode: 'full',
      start: '',
      stop: '',
      allTime: true,
      incrColumn: '',
    });
  });

  it('增量同步默认增量字段为 time，并保留已保存的起止时间', async () => {
    const wrapper = mountConfig({
      sourceId: 'ds1',
      schema: 'iot_demo',
      measurement: 'cpu',
      syncMode: 'incremental',
      start: '2024-01-01T00:00:00Z',
      stop: '2024-01-02T00:00:00Z',
    });

    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({
      syncMode: 'incremental',
      start: '2024-01-01T00:00:00Z',
      stop: '2024-01-02T00:00:00Z',
      allTime: false,
      incrColumn: 'time',
    });
  });

  it('兼容旧配置：填写 incrColumn 时按增量同步回显', async () => {
    const wrapper = mountConfig({
      sourceId: 'ds1',
      schema: 'iot_demo',
      measurement: 'cpu',
      incrColumn: 'count',
    });

    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({
      syncMode: 'incremental',
      incrColumn: 'count',
      start: '',
      stop: '',
      allTime: true,
    });
  });

  it('兼容旧配置：allTime=true 时清空起止时间并读取所有数据', async () => {
    const wrapper = mountConfig({
      sourceId: 'ds1',
      schema: 'iot_demo',
      measurement: 'cpu',
      start: '-30d',
      stop: '2024-01-02T00:00:00Z',
      allTime: 'true',
      incrColumn: 'time',
    });

    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({
      syncMode: 'incremental',
      start: '',
      stop: '',
      allTime: true,
      incrColumn: 'time',
    });
  });

  it('显式全量同步时忽略残留的增量字段', async () => {
    const wrapper = mountConfig({
      sourceId: 'ds1',
      schema: 'iot_demo',
      measurement: 'cpu',
      syncMode: 'full',
      incrColumn: 'time',
    });

    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({
      syncMode: 'full',
      incrColumn: '',
    });
  });

  it('默认收起高级配置，已保存自定义查询时自动展开', () => {
    const collapsed = mountConfig({ sourceId: 'ds1', schema: 'iot_demo', measurement: 'cpu' });
    expect(collapsed.findComponent({ name: 'ElCollapse' }).props('modelValue')).toEqual([]);

    const expanded = mountConfig({
      sourceId: 'ds1',
      schema: 'iot_demo',
      measurement: 'cpu',
      query: 'SELECT * FROM "cpu"',
    });
    expect(expanded.findComponent({ name: 'ElCollapse' }).props('modelValue')).toEqual(['advanced']);
  });
});
