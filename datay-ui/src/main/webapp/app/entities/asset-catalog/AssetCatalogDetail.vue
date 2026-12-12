<template>
  <div class="asset-catalog-detail" v-loading="loading">
    <template v-if="assetDetail">
      <div class="asset-catalog-detail-header">
        <div class="asset-catalog-detail-title">
          <el-tag size="small" effect="plain">{{ typeLabel(assetDetail.detail.node.type) }}</el-tag>
          <span class="asset-catalog-detail-name" :title="assetDetail.detail.node.name">
            {{ assetDetail.detail.node.name }}
          </span>
        </div>
        <div class="asset-catalog-detail-actions">
          <el-button v-if="assetDetail.detail.link" size="small" text @click="openLink">
            <font-awesome-icon icon="arrow-right" />
            打开来源
          </el-button>
          <el-button size="small" text @click="emit('close')">
            <font-awesome-icon icon="times" />
          </el-button>
        </div>
      </div>

      <el-tabs v-model="activeTab" class="asset-catalog-detail-tabs">
        <el-tab-pane label="资产详情" name="detail">
          <DataMapAssetDetail
            :detail="assetDetail.detail"
            :type-labels="typeLabels"
            :overview-tags="overviewTags"
            hide-header
            hide-relations
            wide
          />
        </el-tab-pane>

        <el-tab-pane label="数据血缘" name="lineage" lazy>
          <AssetCatalogLineage :detail="assetDetail.detail" @select-node="onSelectRelatedNode" />
        </el-tab-pane>

        <el-tab-pane label="数据质量" name="quality" lazy>
          <AssetCatalogQuality
            :asset-node-id="assetDetail.detail.node.id"
            :asset-node="assetDetail.detail.node"
            :attributes="assetDetail.attributes"
          />
        </el-tab-pane>

        <el-tab-pane name="attributes">
          <template #label>
            管理属性
            <span v-if="hasAttributes" class="asset-catalog-attribute-dot" />
          </template>
          <AssetCatalogAttributePanel
            :asset-node-id="assetDetail.detail.node.id"
            :asset-type="assetDetail.detail.node.type"
            :attributes="assetDetail.attributes"
            :meta="meta"
            :editable="editable"
            @saved="onAttributesSaved"
          />
        </el-tab-pane>

        <el-tab-pane :label="`挂载位置 (${locations.length})`" name="locations">
          <el-table v-if="locations.length" :data="locations" size="small" border>
            <el-table-column prop="directoryName" label="业务目录" min-width="180" show-overflow-tooltip />
            <el-table-column label="操作" width="110" align="center">
              <template #default="{ row }">
                <el-button v-if="editable" link type="danger" size="small" @click="emit('unmount', row)"> 移除挂载 </el-button>
                <span v-else class="asset-catalog-location-readonly">只读</span>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-else description="该资产尚未挂载到业务目录" :image-size="64" />
        </el-tab-pane>
      </el-tabs>
    </template>
    <el-empty v-else-if="!loading" description="请选择资产查看详情" :image-size="72" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';

import DataMapAssetDetail from '@/entities/data-map/DataMapAssetDetail.vue';
import { useAssetTagStore } from '@/entities/asset-tag/asset-tag.store';
import type { AssetCatalogLineageNode } from './asset-catalog.service';
import AssetCatalogAttributePanel from './AssetCatalogAttributePanel.vue';
import AssetCatalogLineage from './AssetCatalogLineage.vue';
import AssetCatalogQuality from './AssetCatalogQuality.vue';
import type { AssetCatalogAssetDetail, AssetCatalogAttribute, AssetCatalogLocation, AssetCatalogMeta } from './asset-catalog.service';

const props = withDefaults(
  defineProps<{
    assetDetail?: AssetCatalogAssetDetail | null;
    loading?: boolean;
    meta?: AssetCatalogMeta | null;
    editable?: boolean;
    typeLabels?: Record<string, string>;
  }>(),
  {
    assetDetail: null,
    loading: false,
    meta: null,
    editable: false,
    typeLabels: () => ({}),
  },
);

const emit = defineEmits<{
  close: [];
  'attributes-saved': [attributes: AssetCatalogAttribute];
  unmount: [location: AssetCatalogLocation];
  'select-node': [node: AssetCatalogLineageNode];
}>();

const router = useRouter();
const tagStore = useAssetTagStore();
const activeTab = ref('detail');

watch(
  () => props.assetDetail?.detail?.node?.id,
  () => {
    activeTab.value = 'detail';
  },
);

const locations = computed(() => props.assetDetail?.locations || []);

const overviewTags = computed(() =>
  (props.assetDetail?.attributes?.tagAssignments || []).map(assignment => {
    const tag = tagStore.tags.find(item => item.id === assignment.tagId);
    const value = tag?.values.find(item => item.id === assignment.tagValueId);
    return {
      key: tag?.tagName || tag?.tagKey || assignment.tagName || assignment.tagKey,
      value: value?.tagValue || assignment.tagValue,
    };
  }),
);

onMounted(() => {
  tagStore.load().catch(() => undefined);
});

const hasAttributes = computed(() => {
  const attributes = props.assetDetail?.attributes;
  if (!attributes) {
    return false;
  }
  return Boolean(
    attributes.owner ||
      attributes.steward ||
      attributes.description ||
      attributes.businessDefinition ||
      attributes.tagAssignments?.length ||
      attributes.securityLevel ||
      attributes.lifecycleStatus ||
      attributes.customAttributes,
  );
});

const typeLabel = (type?: string) => (type ? props.typeLabels?.[type] || type : '');

const onAttributesSaved = (attributes: AssetCatalogAttribute) => {
  emit('attributes-saved', attributes);
};

const onSelectRelatedNode = (node: AssetCatalogLineageNode) => {
  emit('select-node', node);
};

const openLink = () => {
  const link = props.assetDetail?.detail?.link;
  if (!link) {
    return;
  }
  if (/^https?:\/\//i.test(link)) {
    window.open(link, '_blank', 'noopener');
  } else {
    router.push(link);
  }
};
</script>

<style scoped>
.asset-catalog-detail {
  height: 100%;
  min-height: 0;
  overflow: auto;
  padding: 0 4px 12px;
}

.asset-catalog-detail-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px 6px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.asset-catalog-detail-title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.asset-catalog-detail-name {
  font-size: 15px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.asset-catalog-detail-actions {
  display: flex;
  align-items: center;
  flex-shrink: 0;
}

.asset-catalog-detail-tabs {
  padding: 0 12px;
}

.asset-catalog-attribute-dot {
  display: inline-block;
  width: 6px;
  height: 6px;
  margin-left: 4px;
  border-radius: 50%;
  background: var(--el-color-primary);
  vertical-align: middle;
}

.asset-catalog-location-readonly {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
