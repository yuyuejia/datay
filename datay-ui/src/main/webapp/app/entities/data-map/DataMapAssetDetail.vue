<template>
  <div class="data-map-detail" v-loading="loading">
    <template v-if="detail">
      <div v-if="!hideHeader" class="data-map-detail-header">
        <div class="data-map-detail-title">
          <el-tag size="small" effect="plain">{{ typeLabel(detail.node.type) }}</el-tag>
          <span class="data-map-detail-name" :title="detail.node.name">{{ detail.node.name }}</span>
        </div>
        <div class="data-map-detail-actions">
          <el-button size="small" text @click="emit('focus', detail.node)">
            <font-awesome-icon icon="project-diagram" />
            聚焦
          </el-button>
          <el-button v-if="detail.link" size="small" text @click="openLink">
            <font-awesome-icon icon="arrow-right" />
            打开
          </el-button>
          <el-button size="small" text @click="emit('close')">
            <font-awesome-icon icon="times" />
          </el-button>
        </div>
      </div>

      <div class="data-map-detail-sections">
        <section class="data-map-detail-section">
          <div class="data-map-detail-section-header">
            <span class="data-map-detail-section-title">概览</span>
          </div>
          <el-descriptions :column="wide ? 3 : 1" size="small" border>
            <el-descriptions-item :label="detail.node.type === 'TABLE' ? '表名' : '名称'">
              {{ detail.node.table || detail.node.name }}
            </el-descriptions-item>
            <el-descriptions-item label="资产类型">{{ typeLabel(detail.node.type) }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.node.dataSourceName" label="数据源">
              {{ detail.node.dataSourceName }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.node.schema" label="Schema">{{ detail.node.schema }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.node.meta?.catalog" label="目录">
              {{ detail.node.meta.catalog }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.node.meta?.type" label="数据库类型">
              {{ detail.node.meta.type }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.node.type === 'TABLE' || displayFields.length > 0" label="字段数">
              {{ displayFields.length }}
            </el-descriptions-item>
            <el-descriptions-item label="关系数">{{ detail.node.degree }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.node.status" label="状态">{{ detail.node.status }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.node.code" label="编码">{{ detail.node.code }}</el-descriptions-item>
            <el-descriptions-item
              v-if="detail.node.type === 'TABLE' || detail.node.description"
              :label="detail.node.type === 'TABLE' ? '表注释' : '描述'"
              :span="wide ? 3 : 1"
            >
              {{ detail.node.description || '-' }}
            </el-descriptions-item>
            <el-descriptions-item v-if="overviewTags?.length" label="标签" :span="wide ? 3 : 1">
              <div class="data-map-detail-tags">
                <el-tag v-for="tag in overviewTags" :key="`${tag.key}:${tag.value}`" size="small" effect="plain">
                  {{ tag.key }}: {{ tag.value }}
                </el-tag>
              </div>
            </el-descriptions-item>
            <el-descriptions-item v-for="entry in metaEntries" :key="entry.key" :label="entry.label">
              {{ entry.value }}
            </el-descriptions-item>
          </el-descriptions>
        </section>

        <section class="data-map-detail-section">
          <div class="data-map-detail-section-header">
            <span class="data-map-detail-section-title">字段 ({{ displayFields.length }})</span>
          </div>
          <div v-loading="fieldsLoading" class="data-map-detail-fields">
            <el-alert v-if="fieldsError" :title="fieldsError" type="warning" :closable="false" show-icon />
            <el-table v-if="displayFields.length" :data="displayFields" size="small" stripe border>
              <el-table-column prop="name" label="字段名" min-width="140" show-overflow-tooltip />
              <el-table-column label="类型" min-width="120" show-overflow-tooltip>
                <template #default="scope">{{ scope.row.meta?.dataType || scope.row.meta?.fieldType || '-' }}</template>
              </el-table-column>
              <el-table-column v-if="wide" label="可空" width="70" align="center">
                <template #default="scope">{{ scope.row.meta?.nullable === false ? '否' : '是' }}</template>
              </el-table-column>
              <el-table-column label="主键" width="70" align="center">
                <template #default="scope">
                  <font-awesome-icon v-if="scope.row.meta?.primaryKey" icon="check" class="data-map-detail-primary-key" />
                  <span v-else>-</span>
                </template>
              </el-table-column>
              <el-table-column v-if="wide" label="默认值" min-width="100" show-overflow-tooltip>
                <template #default="scope">{{ scope.row.meta?.defaultValue ?? '-' }}</template>
              </el-table-column>
              <el-table-column prop="description" label="注释" min-width="140" show-overflow-tooltip />
            </el-table>
            <el-empty v-else-if="!fieldsLoading" description="暂无字段信息" :image-size="64" />
          </div>
        </section>

        <section v-if="!hideRelations" class="data-map-detail-section">
          <div class="data-map-detail-section-header">
            <span class="data-map-detail-section-title">上下游 ({{ relatedEdges.length }})</span>
          </div>
          <div v-if="relatedEdges.length" class="data-map-detail-relations">
            <div v-for="edge in relatedEdges" :key="edge.id" class="data-map-detail-relation" @click="selectRelated(edge)">
              <el-tag size="small" :type="edge.upstream ? 'warning' : 'success'" effect="plain">
                {{ edge.upstream ? '上游' : '下游' }}
              </el-tag>
              <span class="data-map-detail-relation-label">{{ edge.label || edge.relation }}</span>
              <span class="data-map-detail-relation-node">
                <span class="data-map-detail-relation-type">{{ typeLabel(edge.node?.type) }}</span>
                {{ edge.node?.name || edge.nodeId }}
              </span>
            </div>
          </div>
          <el-empty v-else description="暂无上下游关系" :image-size="64" />
        </section>
      </div>
    </template>
    <el-empty v-else-if="!loading" description="点击关系图中的节点查看资产详情" :image-size="72" />
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRouter } from 'vue-router';

import DataSourceService from '@/entities/data-source/data-source.service';
import { resolveTableSchema } from '@/entities/data-source/data-source-schema';
import { DATA_MAP_TYPE_LABELS } from './data-map-graph-option';
import type { DataMapAssetDetail, DataMapEdge, DataMapNode } from './data-map.service';

const props = withDefaults(
  defineProps<{
    detail?: DataMapAssetDetail | null;
    loading?: boolean;
    typeLabels?: Record<string, string>;
    hideHeader?: boolean;
    hideRelations?: boolean;
    wide?: boolean;
    overviewTags?: Array<{ key: string; value: string }>;
  }>(),
  {
    detail: null,
    loading: false,
    typeLabels: () => ({}),
    hideHeader: false,
    hideRelations: false,
    wide: false,
    overviewTags: () => [],
  },
);

const emit = defineEmits<{
  close: [];
  focus: [node: DataMapNode];
  'select-node': [node: DataMapNode];
}>();

const router = useRouter();

const dataSourceService = new DataSourceService();
const physicalFields = ref<DataMapNode[]>([]);
const fieldsLoading = ref(false);
const fieldsError = ref('');
let fieldsRequestId = 0;

const displayFields = computed<DataMapNode[]>(() => {
  const indexedFields = props.detail?.fields || [];
  return indexedFields.length > 0 ? indexedFields : physicalFields.value;
});

const toColumnNode = (tableNode: DataMapNode, column: any, index: number): DataMapNode => ({
  id: `${tableNode.id}.${column.name}`,
  type: 'COLUMN',
  name: column.name,
  code: column.name,
  description: column.comment || '',
  qualifiedName: tableNode.qualifiedName ? `${tableNode.qualifiedName}.${column.name}` : undefined,
  dataSourceId: tableNode.dataSourceId,
  dataSourceName: tableNode.dataSourceName,
  schema: tableNode.schema,
  table: tableNode.table,
  degree: 0,
  status: undefined,
  updatedAt: undefined,
  layer: 0,
  meta: {
    dataType: column.type,
    fieldType: column.type,
    ordinal: index + 1,
    length: column.length,
    precision: column.precision,
    scale: column.scale,
    nullable: column.nullable,
    primaryKey: column.primaryKey,
    defaultValue: column.defaultValue,
    typeDefinition: column.typeDefinition,
    comment: column.comment,
  },
});

watch(
  () => props.detail?.node,
  async node => {
    const requestId = ++fieldsRequestId;
    physicalFields.value = [];
    fieldsError.value = '';
    if (!node || (props.detail?.fields?.length || 0) > 0) {
      fieldsLoading.value = false;
      return;
    }
    if (node.type !== 'TABLE' || !node.dataSourceId || !node.table) {
      fieldsLoading.value = false;
      return;
    }
    fieldsLoading.value = true;
    try {
      const schema = await resolveTableSchema(dataSourceService, node.dataSourceId, node.schema);
      if (requestId !== fieldsRequestId) {
        return;
      }
      if (!schema) {
        throw new Error('无法确定表的 Schema，字段信息加载失败');
      }
      const response = await dataSourceService.getFields(node.dataSourceId, schema, node.table, node.meta?.catalog as string | undefined);
      if (requestId !== fieldsRequestId) {
        return;
      }
      const columns = Array.isArray(response?.data) ? response.data : [];
      physicalFields.value = columns.map((column: any, index: number) => toColumnNode(node, column, index));
    } catch (error: any) {
      if (requestId !== fieldsRequestId) {
        return;
      }
      fieldsError.value = error?.response?.data?.detail || error?.response?.data?.message || error?.message || '字段信息加载失败';
    } finally {
      if (requestId === fieldsRequestId) {
        fieldsLoading.value = false;
      }
    }
  },
  { immediate: true },
);

const typeLabel = (type?: string) => (type ? props.typeLabels?.[type] || DATA_MAP_TYPE_LABELS[type] || type : '');

const META_LABELS: Record<string, string> = {
  type: '数据库类型',
  hostname: '主机',
  port: '端口',
  database: '数据库',
  defaultSchema: '默认 Schema',
  comment: '注释',
  collectedAt: '采集时间',
  catalog: 'Catalog',
  dataType: '字段类型',
  ordinal: '序号',
  length: '长度',
  precision: '精度',
  scale: '小数位',
  nullable: '可空',
  primaryKey: '主键',
  partitionKey: '分区键',
  defaultValue: '默认值',
  modelType: '模型类型',
  dimensionKind: '维度类型',
  metricType: '指标类型',
  unit: '单位',
  taskType: '任务类型',
  cron: '调度',
  datasetType: '数据集类型',
  sourceType: '来源类型',
  fieldType: '字段类型',
};

const SENSITIVE_KEYS = new Set(['password', 'username', 'secret', 'token', 'extraParams', 'whereClause', 'sql', 'sqlText', 'filterConfig']);

const HANDLED_META_KEYS = new Set(['catalog', 'type']);

const metaEntries = computed(() => {
  const meta = props.detail?.node?.meta || {};
  return Object.entries(meta)
    .filter(([key, value]) => value != null && value !== '' && !SENSITIVE_KEYS.has(key))
    .filter(([key]) => META_LABELS[key] && !HANDLED_META_KEYS.has(key))
    .map(([key, value]) => ({
      key,
      label: META_LABELS[key],
      value: formatValue(value),
    }));
});

type RelatedEdge = DataMapEdge & { upstream: boolean; node?: DataMapNode; nodeId: string };

const relatedEdges = computed<RelatedEdge[]>(() => {
  const detail = props.detail;
  if (!detail) {
    return [];
  }
  const nodeMap = new Map((detail.graph?.nodes || []).map(node => [node.id, node]));
  const result: RelatedEdge[] = [];
  for (const edge of detail.graph?.links || []) {
    if (edge.target === detail.node.id) {
      result.push({ ...edge, upstream: true, nodeId: edge.source, node: nodeMap.get(edge.source) });
    } else if (edge.source === detail.node.id) {
      result.push({ ...edge, upstream: false, nodeId: edge.target, node: nodeMap.get(edge.target) });
    }
  }
  return result;
});

const selectRelated = (edge: RelatedEdge) => {
  if (edge.node) {
    emit('select-node', edge.node);
  }
};

const openLink = () => {
  if (props.detail?.link) {
    router.push(props.detail.link);
  }
};

const formatValue = (value: unknown) => {
  if (typeof value === 'boolean') {
    return value ? '是' : '否';
  }
  if (typeof value === 'object') {
    return JSON.stringify(value);
  }
  return String(value);
};
</script>

<style scoped>
.data-map-detail {
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.data-map-detail-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}

.data-map-detail-title {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 8px;
}

.data-map-detail-name {
  font-size: 15px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.data-map-detail-actions {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
}

.data-map-detail-sections {
  flex: 1;
  min-height: 0;
  overflow: auto;
  display: flex;
  flex-direction: column;
  gap: 18px;
  padding-right: 4px;
}

.data-map-detail-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.data-map-detail-section-header {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.data-map-detail-section-title {
  color: var(--el-text-color-primary);
  font-size: 13px;
  font-weight: 600;
}

.data-map-detail-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.data-map-detail-fields {
  min-height: 120px;
}

.data-map-detail-fields :deep(.el-alert) {
  margin-bottom: 8px;
}

.data-map-detail-primary-key {
  color: var(--el-color-warning);
}

.data-map-detail-relations {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.data-map-detail-relation {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  cursor: pointer;
}

.data-map-detail-relation:hover {
  border-color: var(--el-color-primary);
  background: #f0f7ff;
}

.data-map-detail-relation-label {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  flex: 0 0 auto;
}

.data-map-detail-relation-node {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--el-text-color-primary);
}

.data-map-detail-relation-type {
  color: var(--el-color-primary);
  font-size: 11px;
  margin-right: 4px;
}
</style>
