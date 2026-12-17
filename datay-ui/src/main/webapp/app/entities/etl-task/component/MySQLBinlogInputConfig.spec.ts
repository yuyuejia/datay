import { mount } from '@vue/test-utils';
import { nextTick } from 'vue';
import { describe, expect, it, vi } from 'vitest';

import MySQLBinlogInputConfig from './MySQLBinlogInputConfig.vue';

vi.mock('@/components/DataSourceSelector.vue', () => ({
  default: { name: 'DataSourceSelector', template: '<div class="data-source-selector-stub" />' },
}));

vi.mock('@/components/DataSourceTableSelector.vue', () => ({
  default: {
    name: 'DataSourceTableSelector',
    props: ['dataSourceId', 'schema', 'selectedTable', 'selectedTables', 'multiple'],
    emits: ['selected'],
    template: '<div class="data-source-table-selector-stub" />',
  },
}));

const mountConfig = (config: Record<string, unknown> = {}) =>
  mount(MySQLBinlogInputConfig, {
    props: {
      node: { id: 'n1', data: { config } },
    },
  });

const tableSelector = (wrapper: ReturnType<typeof mountConfig>) => {
  const selector = wrapper.findComponent({ name: 'DataSourceTableSelector' });
  expect(selector.exists()).toBe(true);
  return selector;
};

describe('MySQLBinlogInputConfig 表选择', () => {
  it('回显已保存的 tables 并启用多选', () => {
    const wrapper = mountConfig({ sourceId: 'ds1', schema: 'test', tables: 'T1,T2' });
    const selector = tableSelector(wrapper);

    expect(selector.props('multiple')).toBe(true);
    expect(selector.props('selectedTables')).toEqual([{ table: 'T1' }, { table: 'T2' }]);
  });

  it('未选择表时保存为空字符串（默认全部表）', async () => {
    const wrapper = mountConfig({ sourceId: 'ds1', schema: 'test' });

    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({ tables: '' });
  });

  it('选择多张表后保存为逗号分隔字符串，并保留兼容正则', async () => {
    const wrapper = mountConfig({ sourceId: 'ds1', schema: 'test', tableNamePattern: 'CDC_.*' });

    tableSelector(wrapper).vm.$emit('selected', [{ table: 'A' }, { table: 'B' }]);
    await nextTick();

    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({
      tables: 'A,B',
      tableNamePattern: 'CDC_.*',
    });
  });
});
