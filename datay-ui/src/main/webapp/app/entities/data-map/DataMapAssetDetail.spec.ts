import { flushPromises, mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';

import DataSourceService from '@/entities/data-source/data-source.service';
import DataMapAssetDetail from './DataMapAssetDetail.vue';
import type { DataMapAssetDetail as DataMapAssetDetailModel } from './data-map.service';

vi.mock('vue-router', () => ({
  useRouter: () => ({ push: vi.fn() }),
}));

const mountDetail = (detail: DataMapAssetDetailModel) =>
  mount(DataMapAssetDetail, {
    props: { detail },
    global: {
      stubs: {
        'font-awesome-icon': true,
        'el-table': {
          props: ['data'],
          template: '<div class="field-table"><span v-for="row in data" :key="row.id">{{ row.name }}</span></div>',
        },
        'el-table-column': true,
      },
    },
  });

const detailWithTable = (overrides: Partial<DataMapAssetDetailModel['node']> = {}): DataMapAssetDetailModel => ({
  node: {
    id: 'table:ds-1:ads_daily_sales',
    type: 'TABLE',
    name: 'ads_daily_sales',
    table: 'ads_daily_sales',
    dataSourceId: 'ds-1',
    dataSourceName: '入门数仓(DuckDB)',
    schema: null as unknown as undefined,
    degree: 1,
    layer: 0,
    meta: {},
    ...overrides,
  },
  fields: [],
  graph: {
    scope: 'subgraph',
    nodes: [],
    links: [],
    categories: [],
    totalNodes: 0,
    totalLinks: 0,
    truncated: false,
  },
});

describe('DataMapAssetDetail', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('loads physical fields through the data source default schema when table node schema is missing', async () => {
    const find = vi.spyOn(DataSourceService.prototype, 'find').mockResolvedValue({
      id: 'ds-1',
      schemaName: 'main',
    } as any);
    const getFields = vi
      .spyOn(DataSourceService.prototype, 'getFields')
      .mockResolvedValue({ data: [{ name: 'order_id', type: 'BIGINT', nullable: false }] });

    const wrapper = mountDetail(detailWithTable());
    await flushPromises();

    expect(find).toHaveBeenCalledWith('ds-1');
    expect(getFields).toHaveBeenCalledWith('ds-1', 'main', 'ads_daily_sales', undefined);
    expect(wrapper.text()).toContain('order_id');
    expect(wrapper.text()).toContain('字段 (1)');
  });

  it('uses indexed fields without querying physical columns', async () => {
    const find = vi.spyOn(DataSourceService.prototype, 'find');
    const getFields = vi.spyOn(DataSourceService.prototype, 'getFields');
    const detail = detailWithTable({ schema: 'main' });
    detail.fields = [
      {
        id: 'table:ds-1:main.ads_daily_sales.order_id',
        type: 'COLUMN',
        name: 'order_id',
        degree: 0,
        layer: 0,
      },
    ];

    const wrapper = mountDetail(detail);
    await flushPromises();

    expect(find).not.toHaveBeenCalled();
    expect(getFields).not.toHaveBeenCalled();
    expect(wrapper.text()).toContain('字段 (1)');
  });
});
