import { describe, expect, it } from 'vitest';

import { DEFAULT_DATA_MAP_RENDER_LIMIT, renderDataMapGraph } from './data-map-graph-render';
import type { DataMapEdge, DataMapNode } from './data-map.service';

const node = (overrides: Partial<DataMapNode> & Pick<DataMapNode, 'id' | 'type'>): DataMapNode => ({
  name: overrides.id,
  degree: 0,
  layer: 0,
  ...overrides,
});

const edge = (id: string, source: string, target: string): DataMapEdge => ({
  id,
  source,
  target,
  relation: 'RELATED',
});

const options = (overrides: Partial<Parameters<typeof renderDataMapGraph>[1]> = {}) => ({
  showUnmodeledTables: false,
  types: [],
  schema: '',
  keyword: '',
  maxNodes: 0,
  ...overrides,
});

describe('renderDataMapGraph', () => {
  it('hides unmodeled tables and columns without surviving neighbors, and restores them on demand', () => {
    const nodes = [
      node({ id: 'ds', type: 'DATASOURCE' }),
      node({ id: 'table:plain', type: 'TABLE' }),
      node({ id: 'col:plain', type: 'COLUMN' }),
      node({ id: 'table:modeled', type: 'TABLE' }),
      node({ id: 'col:modeled', type: 'COLUMN' }),
      node({ id: 'model', type: 'DATA_MODEL' }),
      node({ id: 'col:isolated', type: 'COLUMN' }),
    ];
    const links = [
      edge('e1', 'ds', 'table:plain'),
      edge('e2', 'table:plain', 'col:plain'),
      edge('e3', 'ds', 'table:modeled'),
      edge('e4', 'table:modeled', 'col:modeled'),
      edge('e5', 'table:modeled', 'model'),
    ];

    const hidden = renderDataMapGraph({ nodes, links }, options());

    expect(hidden.nodes.map(item => item.id)).toEqual(['ds', 'table:modeled', 'col:modeled', 'model']);
    expect(hidden.links.map(item => item.id)).toEqual(['e3', 'e4', 'e5']);

    const shown = renderDataMapGraph({ nodes, links }, options({ showUnmodeledTables: true }));
    expect(shown.nodes).toHaveLength(nodes.length);
    expect(shown.links).toHaveLength(links.length);
  });

  it('stacks type, schema and case-insensitive keyword filters and removes dangling edges', () => {
    const nodes = [
      node({
        id: 'metric:orders',
        type: 'METRIC',
        name: '订单金额',
        qualifiedName: 'Sales.Orders.Amount',
        schema: 'sales',
      }),
      node({
        id: 'table:orders',
        type: 'TABLE',
        name: 'fact_orders',
        qualifiedName: 'Sales.Orders.Fact',
        schema: 'sales',
      }),
      node({
        id: 'metric:users',
        type: 'METRIC',
        name: '订单用户数',
        qualifiedName: 'Sales.Users.Count',
        schema: 'sales',
      }),
      node({
        id: 'metric:orders_other_schema',
        type: 'METRIC',
        name: '订单金额',
        qualifiedName: 'Sales.Orders.Amount',
        schema: 'marketing',
      }),
    ];
    const links = [
      edge('e1', 'metric:orders', 'table:orders'),
      edge('e2', 'metric:orders', 'metric:users'),
      edge('e3', 'metric:orders_other_schema', 'table:orders'),
    ];

    const byQualifiedName = renderDataMapGraph(
      { nodes, links },
      options({ types: ['METRIC'], schema: 'sales', keyword: '  orders.amount ' }),
    );
    expect(byQualifiedName.nodes.map(item => item.id)).toEqual(['metric:orders']);
    expect(byQualifiedName.links).toEqual([]);

    const byName = renderDataMapGraph({ nodes, links }, options({ types: ['METRIC'], schema: 'sales', keyword: '订单' }));
    expect(byName.nodes.map(item => item.id)).toEqual(['metric:orders', 'metric:users']);
    expect(byName.links.map(item => item.id)).toEqual(['e2']);
  });

  it('caps nodes by type priority, then current connection degree', () => {
    const nodes = [
      node({ id: 'table:stale-high-degree', type: 'TABLE', degree: 999 }),
      node({ id: 'table:connected', type: 'TABLE', degree: 0 }),
      node({ id: 'table:other', type: 'TABLE', degree: 0 }),
      node({ id: 'metric:low-degree', type: 'METRIC', degree: 0 }),
    ];
    const links = [edge('stale', 'table:stale-high-degree', 'metric:low-degree'), edge('current', 'table:connected', 'table:other')];

    const capped = renderDataMapGraph(
      { nodes, links, categories: ['TABLE', 'METRIC'] },
      options({ showUnmodeledTables: true, types: ['TABLE'], maxNodes: 2 }),
    );

    expect(capped.truncated).toBe(true);
    expect(capped.nodes.map(item => item.id).sort()).toEqual(['table:connected', 'table:other']);
    expect(capped.links.map(item => item.id)).toEqual(['current']);
    expect(capped.categories).toEqual(['TABLE']);

    const metricFirst = renderDataMapGraph({ nodes, links }, options({ showUnmodeledTables: true, maxNodes: 1 }));
    expect(metricFirst.nodes.map(item => item.id)).toEqual(['metric:low-degree']);
    expect(metricFirst.links).toEqual([]);

    const unlimited = renderDataMapGraph({ nodes, links }, options({ showUnmodeledTables: true, maxNodes: 0 }));
    expect(unlimited.nodes).toHaveLength(4);
    expect(unlimited.truncated).toBe(false);
  });

  it('keeps a table when it is directly linked to any modeling or metric asset type', () => {
    const linkedTypes = [
      'DATA_MODEL',
      'MODEL_FIELD',
      'METRIC',
      'DATASET',
      'DASHBOARD',
      'DATA_API',
      'ETL_TASK',
      'DATA_SYNC',
      'QUALITY_TASK',
    ];

    for (const type of linkedTypes) {
      const result = renderDataMapGraph(
        {
          nodes: [node({ id: 'table:1', type: 'TABLE' }), node({ id: 'asset:1', type })],
          links: [edge('e1', 'table:1', 'asset:1')],
        },
        options(),
      );
      expect(result.nodes.map(item => item.id)).toContain('table:1');
    }
  });

  it('applies the default 2000 node limit and reports truncation', () => {
    const nodes = Array.from({ length: DEFAULT_DATA_MAP_RENDER_LIMIT + 1 }, (_, index) =>
      node({ id: `model:${index}`, type: 'DATA_MODEL' }),
    );

    const result = renderDataMapGraph({ nodes, links: [] }, options({ maxNodes: DEFAULT_DATA_MAP_RENDER_LIMIT }));

    expect(DEFAULT_DATA_MAP_RENDER_LIMIT).toBe(2000);
    expect(result.nodes).toHaveLength(2000);
    expect(result.truncated).toBe(true);
  });

  it('preserves source truncation and ignores edges referencing missing nodes', () => {
    const result = renderDataMapGraph(
      {
        nodes: [node({ id: 'model', type: 'DATA_MODEL' })],
        links: [edge('missing', 'model', 'not-loaded')],
        truncated: true,
      },
      options(),
    );

    expect(result.nodes).toHaveLength(1);
    expect(result.links).toEqual([]);
    expect(result.truncated).toBe(true);
  });
});
