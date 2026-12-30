import type { DataMapEdge, DataMapNode } from './data-map.service';

export const DEFAULT_DATA_MAP_RENDER_LIMIT = 2000;
/** 0 表示不在客户端限制渲染节点数。 */
export const UNLIMITED_DATA_MAP_RENDER_LIMIT = 0;

const MODEL_LINKED_TYPES = new Set([
  'DATA_MODEL',
  'MODEL_FIELD',
  'METRIC',
  'DATASET',
  'DASHBOARD',
  'DATA_API',
  'ETL_TASK',
  'DATA_SYNC',
  'QUALITY_TASK',
]);

/**
 * 渲染上限裁剪时的类型优先级，数值越小越优先：
 * 数据源 → Schema → 模型 → 任务 → 指标 → 字段 → 物理表 → 字段列。
 * 数据集、看板、API 服务属于模型消费资产，与模型同档。
 */
const TYPE_RENDER_WEIGHT: Record<string, number> = {
  DATASOURCE: 0,
  SCHEMA: 1,
  DATA_MODEL: 2,
  DATASET: 2,
  DASHBOARD: 2,
  DATA_API: 2,
  ETL_TASK: 3,
  DATA_SYNC: 3,
  QUALITY_TASK: 3,
  METRIC: 4,
  MODEL_FIELD: 5,
  TABLE: 6,
  COLUMN: 7,
};
const UNKNOWN_TYPE_WEIGHT = 8;

export interface DataMapGraphRenderInput {
  nodes: DataMapNode[];
  links: DataMapEdge[];
  categories?: string[];
  truncated?: boolean;
}

export interface DataMapGraphRenderOptions {
  /** true 时跳过未建模物理表和孤立字段列清理，完整显示。 */
  showUnmodeledTables: boolean;
  types: string[];
  schema: string;
  keyword: string;
  /** 0 表示不限制；其余按类型权重和当前连接度保留。 */
  maxNodes: number;
}

export interface DataMapGraphRenderResult {
  nodes: DataMapNode[];
  links: DataMapEdge[];
  categories: string[];
  truncated: boolean;
}

/**
 * 数据地图客户端渲染链：
 * 1. 隐藏未建模末端物理表及失去全部邻居的字段列；
 * 2. 叠加类型 / Schema / 关键词筛选；
 * 3. 超过渲染上限时按类型权重、当前连接度裁剪。
 *
 * 每一步只移除节点及其关联边，不修改输入数据。
 */
export function renderDataMapGraph(source: DataMapGraphRenderInput, options: DataMapGraphRenderOptions): DataMapGraphRenderResult {
  const normalized = normalizeGraph(source);
  let current = options.showUnmodeledTables ? normalized : pruneUnmodeledTables(normalized);
  current = filterGraph(current, options);
  const capped = capGraph(current, options.maxNodes);

  return {
    ...capped,
    categories: collectCategories(capped.nodes, source.categories || []),
    truncated: Boolean(source.truncated || capped.truncated),
  };
}

interface NormalizedGraph {
  nodes: DataMapNode[];
  links: DataMapEdge[];
}

function normalizeGraph(source: DataMapGraphRenderInput): NormalizedGraph {
  const nodeIds = new Set(source.nodes.map(node => node.id));
  return {
    nodes: [...source.nodes],
    links: source.links.filter(link => nodeIds.has(link.source) && nodeIds.has(link.target)),
  };
}

function buildAdjacency(nodes: DataMapNode[], links: DataMapEdge[]): Map<string, Set<string>> {
  const adjacency = new Map<string, Set<string>>();
  for (const node of nodes) {
    adjacency.set(node.id, new Set());
  }
  for (const link of links) {
    if (!adjacency.has(link.source) || !adjacency.has(link.target)) {
      continue;
    }
    adjacency.get(link.source)!.add(link.target);
    adjacency.get(link.target)!.add(link.source);
  }
  return adjacency;
}

function retainNodes(graph: NormalizedGraph, removed: Set<string>): NormalizedGraph {
  if (removed.size === 0) {
    return graph;
  }
  const nodes = graph.nodes.filter(node => !removed.has(node.id));
  const nodeIds = new Set(nodes.map(node => node.id));
  return {
    nodes,
    links: graph.links.filter(link => nodeIds.has(link.source) && nodeIds.has(link.target)),
  };
}

function pruneUnmodeledTables(graph: NormalizedGraph): NormalizedGraph {
  const typeById = new Map(graph.nodes.map(node => [node.id, node.type]));
  const linkedTableIds = new Set<string>();
  for (const link of graph.links) {
    const sourceType = typeById.get(link.source);
    const targetType = typeById.get(link.target);
    if (sourceType === 'TABLE' && targetType && MODEL_LINKED_TYPES.has(targetType)) {
      linkedTableIds.add(link.source);
    }
    if (targetType === 'TABLE' && sourceType && MODEL_LINKED_TYPES.has(sourceType)) {
      linkedTableIds.add(link.target);
    }
  }

  const removed = new Set(graph.nodes.filter(node => node.type === 'TABLE' && !linkedTableIds.has(node.id)).map(node => node.id));
  const adjacency = buildAdjacency(graph.nodes, graph.links);

  // 物理表移除后，字段列的邻居可能全部消失；反复清理直到稳定，避免残留孤立字段列。
  let changed = true;
  while (changed) {
    changed = false;
    for (const node of graph.nodes) {
      if (node.type !== 'COLUMN' || removed.has(node.id)) {
        continue;
      }
      const neighbors = adjacency.get(node.id);
      if (!neighbors || Array.from(neighbors).every(id => removed.has(id))) {
        removed.add(node.id);
        changed = true;
      }
    }
  }

  return retainNodes(graph, removed);
}

function filterGraph(graph: NormalizedGraph, options: DataMapGraphRenderOptions): NormalizedGraph {
  const allowedTypes = options.types.length > 0 ? new Set(options.types) : null;
  const schema = options.schema;
  const keyword = options.keyword.trim().toLowerCase();
  const removed = new Set<string>();

  for (const node of graph.nodes) {
    if (allowedTypes && !allowedTypes.has(node.type)) {
      removed.add(node.id);
      continue;
    }
    if (schema && node.schema !== schema) {
      removed.add(node.id);
      continue;
    }
    if (keyword) {
      const nameMatched = (node.name || '').toLowerCase().includes(keyword);
      const qualifiedNameMatched = (node.qualifiedName || '').toLowerCase().includes(keyword);
      if (!nameMatched && !qualifiedNameMatched) {
        removed.add(node.id);
      }
    }
  }

  return retainNodes(graph, removed);
}

function capGraph(graph: NormalizedGraph, maxNodes: number): NormalizedGraph & { truncated: boolean } {
  if (maxNodes <= 0 || graph.nodes.length <= maxNodes) {
    return { ...graph, truncated: false };
  }

  const degreeById = new Map<string, number>();
  for (const link of graph.links) {
    degreeById.set(link.source, (degreeById.get(link.source) || 0) + 1);
    degreeById.set(link.target, (degreeById.get(link.target) || 0) + 1);
  }

  const ranked = graph.nodes
    .map((node, index) => ({ node, index }))
    .sort((left, right) => {
      const byWeight =
        (TYPE_RENDER_WEIGHT[left.node.type] ?? UNKNOWN_TYPE_WEIGHT) - (TYPE_RENDER_WEIGHT[right.node.type] ?? UNKNOWN_TYPE_WEIGHT);
      if (byWeight !== 0) {
        return byWeight;
      }
      const byDegree = (degreeById.get(right.node.id) || 0) - (degreeById.get(left.node.id) || 0);
      return byDegree !== 0 ? byDegree : left.index - right.index;
    });
  const keptIds = new Set(ranked.slice(0, maxNodes).map(item => item.node.id));
  const removed = new Set(graph.nodes.filter(node => !keptIds.has(node.id)).map(node => node.id));
  return { ...retainNodes(graph, removed), truncated: true };
}

function collectCategories(nodes: DataMapNode[], sourceCategories: string[]): string[] {
  const presentTypes = new Set(nodes.map(node => node.type));
  const categories: string[] = [];
  const added = new Set<string>();
  for (const type of sourceCategories) {
    if (presentTypes.has(type) && !added.has(type)) {
      categories.push(type);
      added.add(type);
    }
  }
  for (const node of nodes) {
    if (!added.has(node.type)) {
      categories.push(node.type);
      added.add(node.type);
    }
  }
  return categories;
}
