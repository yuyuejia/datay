<template>
  <el-dialog
    :model-value="modelValue"
    title="挂载资产"
    width="820px"
    destroy-on-close
    @update:model-value="value => emit('update:modelValue', value)"
    @open="onOpen"
  >
    <div class="mount-dialog-toolbar">
      <el-input
        v-model="keyword"
        placeholder="搜索资产名称、编码或限定名"
        clearable
        class="mount-dialog-search"
        @keyup.enter="search"
        @clear="search"
      >
        <template #prefix>
          <font-awesome-icon icon="search" />
        </template>
      </el-input>
      <el-select
        v-model="selectedTypes"
        multiple
        collapse-tags
        collapse-tags-tooltip
        clearable
        placeholder="全部类型"
        class="mount-dialog-types"
        @change="search"
      >
        <el-option v-for="(label, type) in assetTypes" :key="type" :label="label" :value="type" />
      </el-select>
      <el-button type="primary" :loading="loading" @click="search">
        <font-awesome-icon icon="search" />
        搜索
      </el-button>
    </div>

    <el-alert
      v-if="directoryLabel"
      :title="`挂载到：${directoryLabel}`"
      type="info"
      :closable="false"
      show-icon
      class="mount-dialog-target"
    />

    <el-table v-loading="loading" :data="nodes" height="360" size="small" border @selection-change="onSelectionChange">
      <el-table-column type="selection" width="44" />
      <el-table-column prop="name" label="资产" min-width="220" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="mount-asset-name">
            <font-awesome-icon :icon="assetIcon(row.type)" class="mount-asset-icon" />
            <span>{{ row.name }}</span>
          </div>
          <div v-if="row.qualifiedName" class="mount-asset-qualified">{{ row.qualifiedName }}</div>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="120">
        <template #default="{ row }">
          <el-tag size="small" effect="plain">{{ typeLabel(row.type) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="dataSourceName" label="数据源" width="150" show-overflow-tooltip />
      <el-table-column prop="description" label="描述" min-width="180" show-overflow-tooltip />
    </el-table>

    <el-empty v-if="!loading && nodes.length === 0" description="没有匹配的资产" :image-size="64" />

    <template #footer>
      <div class="mount-dialog-footer">
        <span class="mount-dialog-selected">已选 {{ selected.length }} 个资产</span>
        <div>
          <el-button @click="emit('update:modelValue', false)">取消</el-button>
          <el-button type="primary" :loading="submitting" :disabled="selected.length === 0" @click="submit"> 挂载 </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { ElMessage } from 'element-plus';

import DataMapService, { type DataMapNode } from '@/entities/data-map/data-map.service';
import AssetCatalogService from './asset-catalog.service';

const props = withDefaults(
  defineProps<{
    modelValue: boolean;
    directoryId?: string | null;
    directoryLabel?: string;
    assetTypes?: Record<string, string>;
  }>(),
  {
    directoryId: null,
    directoryLabel: '',
    assetTypes: () => ({}),
  },
);

const emit = defineEmits<{
  'update:modelValue': [value: boolean];
  mounted: [];
}>();

const dataMapService = new DataMapService();
const service = new AssetCatalogService();

const keyword = ref('');
const selectedTypes = ref<string[]>([]);
const nodes = ref<DataMapNode[]>([]);
const selected = ref<DataMapNode[]>([]);
const loading = ref(false);
const submitting = ref(false);

watch(
  () => props.modelValue,
  value => {
    if (value) {
      keyword.value = '';
      selectedTypes.value = [];
      nodes.value = [];
      selected.value = [];
    }
  },
);

const onOpen = () => {
  if (nodes.value.length === 0) {
    search();
  }
};

const search = async () => {
  loading.value = true;
  try {
    const result = await dataMapService.search({
      q: keyword.value.trim(),
      types: selectedTypes.value.join(','),
      limit: 80,
    });
    nodes.value = result.items.map(item => item.node);
  } catch (error: any) {
    ElMessage.error(error?.response?.data?.detail || error?.response?.data?.message || error?.message || '搜索资产失败');
  } finally {
    loading.value = false;
  }
};

const onSelectionChange = (rows: DataMapNode[]) => {
  selected.value = rows;
};

const submit = async () => {
  if (selected.value.length === 0) {
    return;
  }
  submitting.value = true;
  try {
    await service.mount(
      props.directoryId ?? null,
      selected.value.map(node => ({ assetType: node.type, assetNodeId: node.id })),
    );
    ElMessage.success(`已挂载 ${selected.value.length} 个资产`);
    emit('mounted');
    emit('update:modelValue', false);
  } catch (error: any) {
    ElMessage.error(error?.response?.data?.detail || error?.response?.data?.message || error?.message || '挂载资产失败');
  } finally {
    submitting.value = false;
  }
};

const typeLabel = (type?: string) => (type ? props.assetTypes?.[type] || type : '');

const assetIcon = (type?: string) => {
  switch (type) {
    case 'DATASOURCE':
      return 'database';
    case 'TABLE':
    case 'COLUMN':
      return 'table';
    case 'DATA_MODEL':
    case 'MODEL_FIELD':
      return 'cubes';
    case 'METRIC':
    case 'DATASET':
      return 'chart-line';
    case 'DATA_API':
      return 'code';
    case 'DASHBOARD':
      return 'chart-line';
    default:
      return 'list';
  }
};
</script>

<style scoped>
.mount-dialog-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.mount-dialog-search {
  flex: 1;
}

.mount-dialog-types {
  width: 220px;
}

.mount-dialog-target {
  margin-bottom: 12px;
}

.mount-asset-name {
  display: flex;
  align-items: center;
  gap: 6px;
  font-weight: 500;
}

.mount-asset-icon {
  color: var(--el-color-primary);
}

.mount-asset-qualified {
  margin-top: 2px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mount-dialog-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
}

.mount-dialog-selected {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
