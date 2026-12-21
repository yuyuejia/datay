import { defineComponent } from 'vue';
import { mount } from '@vue/test-utils';

import DataTableWidget from './DataTableWidget.vue';
import type { DashboardWidget, DatasetResult } from './types';

const ElTableStub = defineComponent({
  name: 'ElTableStub',
  props: {
    data: { type: Array, default: () => [] },
    cellStyle: { type: Function, default: undefined },
  },
  template: '<div class="el-table-stub"><slot /></div>',
});

const ElTableColumnStub = defineComponent({
  name: 'ElTableColumnStub',
  props: {
    label: { type: String, default: '' },
  },
  template: '<div class="el-table-column-stub" :data-label="label" />',
});

const result: DatasetResult = {
  columns: ['region', 'amount'],
  columnLabels: { region: '区域', amount: '销售额' },
  rows: [
    { region: '华东', amount: 120.5 },
    { region: '华南', amount: 80 },
    { region: '华北', amount: 45.25 },
  ],
};

const widget = (overrides: Partial<DashboardWidget> = {}): DashboardWidget => ({
  id: 'table1',
  title: '明细',
  type: 'table',
  layout: { x: 0, y: 0, w: 12, h: 8 },
  encode: {
    limit: 2,
    columns: [
      { field: 'region', label: '区域' },
      { field: 'amount', label: '销售额', format: { precision: 1 } },
    ],
  },
  ...overrides,
});

const mountTable = (overrides: Partial<DashboardWidget> = {}, resultOverride: DatasetResult = result) =>
  mount(DataTableWidget, {
    props: { widget: widget(overrides), result: resultOverride },
    global: {
      stubs: {
        'el-table': ElTableStub,
        'el-table-column': ElTableColumnStub,
        'el-pagination': true,
        'el-button': true,
      },
    },
  });

describe('DataTableWidget', () => {
  it('按 encode 排序与截断后传给表格', () => {
    const wrapper = mountTable({
      encode: {
        sortField: 'amount',
        sortOrder: 'desc',
        limit: 2,
        columns: [{ field: 'region' }, { field: 'amount' }],
      },
    });

    const table = wrapper.findComponent(ElTableStub);
    expect(table.props('data')).toEqual([
      { region: '华东', amount: 120.5 },
      { region: '华南', amount: 80 },
    ]);
  });

  it('配置显示列时列标题优先显示字段描述', () => {
    const wrapper = mountTable({
      encode: {
        limit: 100,
        columns: [{ field: 'region', label: 'region' }, { field: 'amount' }],
      },
    });

    const labels = wrapper.findAll('.el-table-column-stub').map(column => column.attributes('data-label'));
    expect(labels).toEqual(['区域', '销售额']);
  });

  it('无字段描述时列标题回退自定义标题或字段名', () => {
    const wrapper = mountTable(
      {
        encode: {
          limit: 100,
          columns: [{ field: 'region', label: 'region' }, { field: 'amount', label: '自定义金额' }, { field: 'quantity' }],
        },
      },
      {
        columns: ['region', 'amount', 'quantity'],
        columnLabels: { region: '区域' },
        rows: [],
      },
    );

    const labels = wrapper.findAll('.el-table-column-stub').map(column => column.attributes('data-label'));
    expect(labels).toEqual(['区域', '自定义金额', 'quantity']);
  });

  it('条件格式通过 cell-style 作用到单元格', () => {
    const wrapper = mountTable({
      encode: { limit: 100, columns: [{ field: 'region' }, { field: 'amount' }] },
      formatRules: [{ field: 'amount', operator: 'gt', value: 100, background: '#fef0f0', color: '#f56c6c', bold: true }],
    });

    const cellStyle = wrapper.findComponent(ElTableStub).props('cellStyle') as (args: any) => Record<string, any>;
    expect(cellStyle({ row: { region: '华东', amount: 120.5 }, column: { property: 'amount' } })).toEqual({
      color: '#f56c6c',
      backgroundColor: '#fef0f0',
      fontWeight: 600,
    });
    expect(cellStyle({ row: { region: '华南', amount: 80 }, column: { property: 'amount' } })).toEqual({});
  });
});
