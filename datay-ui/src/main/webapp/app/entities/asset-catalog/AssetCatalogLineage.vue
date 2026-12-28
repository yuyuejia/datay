<template>
  <LineageGraph
    :nodes="nodes"
    :edges="edges"
    :loading="loading"
    :error="error"
    :root-id="rootId"
    :root-label="rootLabel"
    empty-text="暂无血缘关系"
    @refresh="load"
    @node-click="onNodeClick"
  />
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';

import LineageGraph from '@/shared/lineage/LineageGraph.vue';
import DataSourceService from '@/entities/data-source/data-source.service';
import { resolveTableSchema } from '@/entities/data-source/data-source-schema';
import DataModelService from '@/entities/data-model/data-model.service';
import MetricService from '@/entities/metric/metric.service';
import type { DataMapAssetDetail, DataMapNode } from '@/entities/data-map/data-map.service';
import type { AssetCatalogLineageNode } from './asset-catalog.service';

const props = withDefaults(
  defineProps<{
    detail?: DataMapAssetDetail | null;
  }>(),
  {
    detail: null,
  },
);

const emit = defineEmits<{
  'select-node': [node: AssetCatalogLineageNode];
}>();

const dataSourceService = new DataSourceService();
const dataModelService = new DataModelService();
const metricService = new MetricService();

const loading = ref(false);
const error = ref('');
const nodes = ref<any[]>([]);
const edges = ref<any[]>([]);
const rootId = ref('');
const rootLabel = ref('当前资产');

const LINEAGE_TYPE_TO_ASSET_TYPE: Record<string, string> = {
  MODEL: 'DATA_MODEL',
  TABLE: 'TABLE',
  SYNC: 'DATA_SYNC',
  ETL: 'ETL_TASK',
  METRIC: 'METRIC',
  DATASET: 'DATASET',
  DASHBOARD: 'DASHBOARD',
};

const ASSET_TYPE_TO_LINEAGE_TYPE: Record<string, string> = {
  DATA_MODEL: 'MODEL',
  TABLE: 'TABLE',
  DATA_SYNC: 'SYNC',
  ETL_TASK: 'ETL',
  METRIC: 'METRIC',
  DATASET: 'DATASET',
  DASHBOARD: 'DASHBOARD',
};

const reset = () => {
  nodes.value = [];
  edges.value = [];
  rootId.value = '';
};

const loadTableLineage = async (node: DataMapAssetDetail['node']) => {
  if (!node.dataSourceId || !node.table) {
    return false;
  }
  const schema = await resolveTableSchema(dataSourceService, node.dataSourceId, node.schema);
  if (!schema) {
    return false;
  }
  const lineage = await dataSourceService.getTableLineage(node.dataSourceId, schema, node.table);
  nodes.value = lineage?.nodes || [];
  edges.value = lineage?.edges || [];
  rootId.value = lineage?.currentTableId || node.id;
  rootLabel.value = node.type === 'COLUMN' ? '所在表' : '当前表';
  return nodes.value.length > 0;
};

const resolveModelId = (detail: DataMapAssetDetail): string | null => {
  const node = detail.node;
  if (node.type === 'DATA_MODEL' && node.id.startsWith('model:')) {
    return node.id.slice('model:'.length);
  }
  if (node.type === 'MODEL_FIELD') {
    const parentEdge = (detail.graph?.links || []).find(
      edge => edge.target === node.id && edge.relation === 'CONTAINS' && edge.source.startsWith('model:'),
    );
    if (parentEdge) {
      return parentEdge.source.slice('model:'.length);
    }
  }
  return null;
};

const loadModelLineage = async (detail: DataMapAssetDetail) => {
  const modelId = resolveModelId(detail);
  if (!modelId) {
    return false;
  }
  const lineage = await dataModelService.lineage(modelId);
  nodes.value = lineage?.nodes || [];
  edges.value = lineage?.edges || [];
  rootId.value = lineage?.currentModelId ? `model:${lineage.currentModelId}` : `model:${modelId}`;
  rootLabel.value = detail.node.type === 'MODEL_FIELD' ? '所在模型' : '当前模型';
  return nodes.value.length > 0;
};

const loadMetricLineage = async (node: DataMapAssetDetail['node']) => {
  if (!node.id.startsWith('metric:')) {
    return false;
  }
  const metricId = node.id.slice('metric:'.length);
  const lineage = await metricService.lineage(metricId);
  nodes.value = lineage?.nodes || [];
  edges.value = lineage?.edges || [];
  rootId.value = lineage?.currentMetricId ? `metric:${lineage.currentMetricId}` : node.id;
  rootLabel.value = '当前指标';
  return nodes.value.length > 0;
};

const loadDataMapFallback = (detail: DataMapAssetDetail) => {
  const root = detail.node;
  const links = (detail.graph?.links || []).filter(edge => edge.relation !== 'CONTAINS' && edge.relation !== 'CHECKS');
  if (links.length === 0) {
    reset();
    rootId.value = root.id;
    return false;
  }

  const nodeMap = new Map((detail.graph?.nodes || []).map(node => [node.id, node]));
  const included = new Set<string>([root.id]);
  for (const edge of links) {
    if (edge.target === root.id) {
      included.add(edge.source);
    }
    if (edge.source === root.id) {
      included.add(edge.target);
    }
  }

  const fallbackNodes: DataMapNode[] = [];
  for (const id of included) {
    const node = nodeMap.get(id);
    if (node) {
      fallbackNodes.push(node);
    }
  }
  nodes.value = fallbackNodes.map(node => ({
    ...node,
    type: ASSET_TYPE_TO_LINEAGE_TYPE[node.type] || node.type,
  }));
  edges.value = links.filter(edge => included.has(edge.source) && included.has(edge.target));
  rootId.value = root.id;
  rootLabel.value = '当前资产';
  return nodes.value.length > 0;
};

const load = async () => {
  if (!props.detail) {
    reset();
    return;
  }
  loading.value = true;
  error.value = '';
  try {
    const detail = props.detail;
    const node = detail.node;
    let loaded = false;
    if ((node.type === 'TABLE' || node.type === 'COLUMN') && node.dataSourceId && node.table) {
      loaded = await loadTableLineage(node);
    } else if (node.type === 'DATA_MODEL' || node.type === 'MODEL_FIELD') {
      loaded = await loadModelLineage(detail);
    } else if (node.type === 'METRIC') {
      loaded = await loadMetricLineage(node);
    }
    if (!loaded) {
      loadDataMapFallback(detail);
    }
  } catch (err: any) {
    error.value = err?.response?.data?.message || err?.response?.data?.detail || err?.message || '血缘加载失败';
    reset();
  } finally {
    loading.value = false;
  }
};

const onNodeClick = (node: any) => {
  if (!node?.id) {
    return;
  }
  emit('select-node', {
    id: node.id,
    name: node.name || node.id,
    type: LINEAGE_TYPE_TO_ASSET_TYPE[node.type] || node.type,
  });
};

watch(() => props.detail, load, { immediate: true });
</script>
