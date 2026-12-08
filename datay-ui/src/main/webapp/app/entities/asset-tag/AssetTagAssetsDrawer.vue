<template>
  <el-drawer v-model="visible" :title="drawerTitle" size="70%" append-to-body>
    <div class="asset-tag-assets-drawer" v-loading="loading">
      <div class="asset-tag-assets-summary">
        <span
          >共 <strong>{{ total }}</strong> 个资产</span
        >
        <span v-if="tag" class="asset-tag-assets-hint">
          {{ tag.tagKey }}
          <template v-if="value"> / {{ value.tagValue }}</template>
        </span>
      </div>

      <el-table :data="assets" size="small" border empty-text="该标签下暂无资产">
        <el-table-column label="资产名称" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="asset-tag-asset-name">
              <font-awesome-icon :icon="assetIcon(row.assetType)" class="asset-tag-asset-icon" />
              <span>{{ row.name || row.assetNodeId }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="110">
          <template #default="{ row }">{{ typeLabel(row.assetType) }}</template>
        </el-table-column>
        <el-table-column label="数据源" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ row.dataSourceName || '-' }}</template>
        </el-table-column>
        <el-table-column label="限定名" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">{{ row.qualifiedName || '-' }}</template>
        </el-table-column>
        <el-table-column label="标签值" min-width="180">
          <template #default="{ row }">
            <div class="asset-tag-value-chips">
              <el-tag v-for="valueName in row.tagValues || []" :key="valueName" size="small" effect="plain">
                {{ valueName }}
              </el-tag>
              <span v-if="!row.tagValues?.length">-</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100" align="center">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openDetail(row)">查看详情</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-if="total > size"
        class="asset-tag-assets-pagination"
        background
        layout="total, prev, pager, next"
        :total="total"
        :page-size="size"
        :current-page="page + 1"
        @current-change="onPageChange"
      />
    </div>

    <el-drawer v-model="detailVisible" :title="detailTitle" size="70%" append-to-body>
      <div class="asset-tag-asset-detail" v-loading="detailLoading">
        <DataMapAssetDetail
          v-if="selectedAssetDetail"
          :detail="selectedAssetDetail.detail"
          :overview-tags="detailTags"
          hide-header
          hide-relations
          wide
        />
        <el-empty v-else-if="!detailLoading" description="暂无资产详情" :image-size="72" />
      </div>
    </el-drawer>
  </el-drawer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';

import DataMapAssetDetail from '@/entities/data-map/DataMapAssetDetail.vue';
import { DATA_MAP_TYPE_LABELS } from '@/entities/data-map/data-map-graph-option';
import AssetCatalogService, { type AssetCatalogAssetDetail } from '@/entities/asset-catalog/asset-catalog.service';
import AssetTagService, { type AssetTag, type AssetTagAsset, type AssetTagValue } from './asset-tag.service';

const props = withDefaults(
  defineProps<{
    modelValue: boolean;
    tag?: AssetTag | null;
    value?: AssetTagValue | null;
  }>(),
  {
    tag: null,
    value: null,
  },
);

const emit = defineEmits<{
  'update:modelValue': [value: boolean];
}>();

const visible = computed({
  get: () => props.modelValue,
  set: value => emit('update:modelValue', value),
});

const service = new AssetTagService();
const assetCatalogService = new AssetCatalogService();
const assets = ref<AssetTagAsset[]>([]);
const total = ref(0);
const page = ref(0);
const size = ref(10);
const loading = ref(false);

const detailVisible = ref(false);
const detailLoading = ref(false);
const selectedAssetDetail = ref<AssetCatalogAssetDetail | null>(null);

const drawerTitle = computed(() => {
  const name = props.tag?.tagName || props.tag?.tagKey || '标签';
  return props.value ? `${name}：${props.value.tagValue}` : `${name}（全部值）`;
});

const detailTitle = computed(() => {
  const node = selectedAssetDetail.value?.detail.node;
  return node ? `${node.name} - 资产详情` : '资产详情';
});

const detailTags = computed(() =>
  (selectedAssetDetail.value?.attributes?.tagAssignments || []).map(tag => ({
    key: tag.tagName || tag.tagKey,
    value: tag.tagValue,
  })),
);

const typeLabel = (type?: string) => (type ? DATA_MAP_TYPE_LABELS[type] || type : '-');

const assetIcon = (type?: string) => {
  switch (type) {
    case 'DATASOURCE':
      return 'database';
    case 'SCHEMA':
    case 'TABLE':
    case 'COLUMN':
      return 'table';
    case 'DATA_MODEL':
    case 'MODEL_FIELD':
      return 'cubes';
    case 'METRIC':
    case 'DATASET':
    case 'DASHBOARD':
      return 'chart-line';
    case 'DATA_API':
      return 'code';
    case 'QUALITY_TASK':
      return 'check-circle';
    case 'ETL_TASK':
    case 'DATA_SYNC':
      return 'sync';
    default:
      return 'list';
  }
};

const errorMessage = (error: any, fallback: string) =>
  error?.response?.data?.detail || error?.response?.data?.message || error?.message || fallback;

const loadAssets = async () => {
  if (!props.tag?.id) {
    assets.value = [];
    total.value = 0;
    return;
  }
  loading.value = true;
  try {
    const result = await service.assets({
      tagId: props.tag.id,
      valueId: props.value?.id,
      page: page.value,
      size: size.value,
    });
    assets.value = result.content || [];
    total.value = result.totalElements || 0;
    page.value = result.page ?? page.value;
  } catch (error: any) {
    assets.value = [];
    total.value = 0;
    ElMessage.error(errorMessage(error, '加载标签资产失败'));
  } finally {
    loading.value = false;
  }
};

const onPageChange = (currentPage: number) => {
  page.value = Math.max(currentPage - 1, 0);
  loadAssets();
};

const openDetail = async (asset: AssetTagAsset) => {
  detailVisible.value = true;
  detailLoading.value = true;
  selectedAssetDetail.value = null;
  try {
    selectedAssetDetail.value = await assetCatalogService.detail(asset.assetNodeId);
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '加载资产详情失败'));
  } finally {
    detailLoading.value = false;
  }
};

watch(
  () => [props.modelValue, props.tag?.id, props.value?.id],
  values => {
    if (values[0]) {
      page.value = 0;
      detailVisible.value = false;
      selectedAssetDetail.value = null;
      loadAssets();
    }
  },
  { immediate: true },
);

watch(visible, value => {
  if (!value) {
    detailVisible.value = false;
    selectedAssetDetail.value = null;
  }
});
</script>

<style scoped>
.asset-tag-assets-drawer {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 240px;
}

.asset-tag-assets-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 8px 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-lighter);
  font-size: 13px;
}

.asset-tag-assets-summary strong {
  color: var(--el-color-primary);
}

.asset-tag-assets-hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.asset-tag-asset-name {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.asset-tag-asset-icon {
  color: var(--el-color-success);
  flex-shrink: 0;
}

.asset-tag-value-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.asset-tag-assets-pagination {
  display: flex;
  justify-content: flex-end;
}

.asset-tag-asset-detail {
  min-height: 240px;
}
</style>
