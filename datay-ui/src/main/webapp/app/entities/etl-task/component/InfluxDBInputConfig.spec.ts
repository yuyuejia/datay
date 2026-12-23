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

vi.mock('@/components/DataSourceTableSelector.vue', () => ({
  default: {
    name: 'DataSourceTableSelector',
    props: ['dataSourceId', 'schema', 'selectedTable', 'selectedTables', 'multiple'],
    emits: ['selected'],
    template: '<div class="data-source-table-selector-stub" />',
  },
}));

vi.mock('@/components/DataSourceTableFieldSelector.vue', () => ({
  default: {
    name: 'DataSourceTableFieldSelector',
    props: ['dataSourceId', 'schema', 'table', 'selectedFields', 'selectedField', 'multiple'],
    emits: ['selected'],
    template: '<div class="data-source-table-field-selector-stub" />',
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

  it('measurement 使用表选择组件，选择后保存真实表名', async () => {
    const wrapper = mountConfig({ sourceId: 'ds1', schema: 'deviceinfo', measurement: 'sixdevice' });
    const selector = wrapper.findComponent({ name: 'DataSourceTableSelector' });

    expect(selector.props()).toMatchObject({
      dataSourceId: 'ds1',
      schema: 'deviceinfo',
      selectedTable: 'sixdevice',
      multiple: false,
    });

    selector.vm.$emit('selected', { table: 'sixDevice' });
    await wrapper.vm.$nextTick();
    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({ measurement: 'sixDevice' });
  });

  it('支持手动输入表名', async () => {
    const wrapper = mountConfig({ sourceId: 'ds1', schema: 'deviceinfo', measurement: '' });
    const selector = wrapper.findComponent({ name: 'DataSourceTableSelector' });

    selector.vm.$emit('selected', { table: 'manualMeasurement' });
    await wrapper.vm.$nextTick();
    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({ measurement: 'manualMeasurement' });
  });

  it('填写自定义查询时可清空表选择', async () => {
    const wrapper = mountConfig({
      sourceId: 'ds1',
      schema: 'deviceinfo',
      measurement: 'cpu',
      query: 'SELECT * FROM "cpu"',
    });
    const selector = wrapper.findComponent({ name: 'DataSourceTableSelector' });

    selector.vm.$emit('selected', null);
    await wrapper.vm.$nextTick();
    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({
      measurement: '',
      query: 'SELECT * FROM "cpu"',
    });
  });

  it('切换数据源或 Schema 时清空旧的表选择', async () => {
    const wrapper = mountConfig({
      sourceId: 'ds1',
      schema: 'deviceinfo',
      measurement: 'cpu',
      fields: ['host'],
      query: 'SELECT * FROM "cpu"',
    });
    const dataSourceSelector = wrapper.findComponent({ name: 'DataSourceSelector' });

    dataSourceSelector.vm.$emit('selected', { dataSourceId: 'ds2', schema: 'other' });
    await wrapper.vm.$nextTick();
    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({
      sourceId: 'ds2',
      schema: 'other',
      measurement: '',
      fields: [],
    });
  });

  it('同步字段使用多选字段组件并保存选中的字段名', async () => {
    const wrapper = mountConfig({
      sourceId: 'ds1',
      schema: 'deviceinfo',
      measurement: 'sixDevice',
      fields: ['MsgId', 'msgId'],
    });
    const selector = wrapper.findComponent({ name: 'DataSourceTableFieldSelector' });

    expect(selector.props()).toMatchObject({
      dataSourceId: 'ds1',
      schema: 'deviceinfo',
      table: 'sixDevice',
      multiple: true,
      selectedFields: [{ name: 'MsgId' }, { name: 'msgId' }],
    });
    expect(selector.classes()).toContain('influx-field-selector');

    selector.vm.$emit('selected', [{ name: 'MsgId' }, { name: 'scada_value' }]);
    await wrapper.vm.$nextTick();
    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({
      measurement: 'sixDevice',
      fields: ['MsgId', 'scada_value'],
    });
  });

  it('兼容逗号分隔与对象数组形式的旧字段配置', () => {
    const comma = mountConfig({
      sourceId: 'ds1',
      schema: 'deviceinfo',
      measurement: 'sixDevice',
      fields: 'MsgId, scada_value',
    });
    expect(
      comma.findComponent({ name: 'DataSourceTableFieldSelector' }).props('selectedFields'),
    ).toEqual([{ name: 'MsgId' }, { name: 'scada_value' }]);

    const objects = mountConfig({
      sourceId: 'ds1',
      schema: 'deviceinfo',
      measurement: 'sixDevice',
      fields: [{ name: 'MsgId' }, { name: 'msgId' }],
    });
    expect(
      objects.findComponent({ name: 'DataSourceTableFieldSelector' }).props('selectedFields'),
    ).toEqual([{ name: 'MsgId' }, { name: 'msgId' }]);
  });

  it('切换 measurement 时清空旧的字段选择', async () => {
    const wrapper = mountConfig({
      sourceId: 'ds1',
      schema: 'deviceinfo',
      measurement: 'cpu',
      fields: ['host'],
    });
    const tableSelector = wrapper.findComponent({ name: 'DataSourceTableSelector' });

    tableSelector.vm.$emit('selected', { table: 'mem' });
    await wrapper.vm.$nextTick();
    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({
      measurement: 'mem',
      fields: [],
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
