<template>
  <div class="jh-global-search">
    <el-autocomplete
      v-model="keyword"
      popper-class="jh-global-search-popper"
      :fetch-suggestions="fetchSuggestions"
      :trigger-on-focus="false"
      :debounce="300"
      highlight-first-item
      value-key="label"
      clearable
      placeholder="搜索数据源、表、字段、ETL、模型、指标、数据集、看板…"
      @select="handleSelect"
    >
      <template #prefix>
        <font-awesome-icon icon="search" />
      </template>
      <template #default="{ item }">
        <div class="jh-global-search__item">
          <el-tag size="small" effect="dark" :color="typeColor(item.node.type)" class="jh-global-search__tag">
            {{ typeLabel(item.node.type) }}
          </el-tag>
          <div class="jh-global-search__body">
            <div class="jh-global-search__name" :title="item.node.name">{{ item.node.name }}</div>
            <div v-if="item.node.qualifiedName" class="jh-global-search__qualified">
              {{ item.node.qualifiedName }}
            </div>
          </div>
          <font-awesome-icon icon="arrow-right" class="jh-global-search__jump" />
        </div>
      </template>
    </el-autocomplete>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { useRouter } from 'vue-router';

import DataMapService, { type DataMapNode, type DataMapSearchItem } from '@/entities/data-map/data-map.service';
import { DATA_MAP_TYPE_COLORS, DATA_MAP_TYPE_LABELS } from '@/entities/data-map/data-map-graph-option';

defineOptions({ name: 'GlobalSearch' });

type GlobalSearchItem = DataMapSearchItem & { label: string };
// eslint-disable-next-line no-unused-vars
type SuggestionsCallback = (suggestions: GlobalSearchItem[]) => void;

const router = useRouter();
const service = new DataMapService();
const keyword = ref('');

let requestSeq = 0;

const typeLabel = (type: string) => DATA_MAP_TYPE_LABELS[type] || type;
const typeColor = (type: string) => DATA_MAP_TYPE_COLORS[type] || '#64748b';

const fetchSuggestions = async (query: string, cb: SuggestionsCallback) => {
  const q = query.trim();
  if (!q) {
    cb([]);
    return;
  }
  const seq = ++requestSeq;
  try {
    // 复用数据地图的全局检索接口。
    const result = await service.search({ q, limit: 8 });
    if (seq !== requestSeq) {
      return;
    }
    cb((result.items || []).map(item => ({ ...item, label: item.node.name })));
  } catch {
    if (seq === requestSeq) {
      cb([]);
    }
  }
};

const handleSelect = async (item: GlobalSearchItem) => {
  keyword.value = '';
  const node: DataMapNode = item.node;
  try {
    // 数据地图详情会返回该资产的业务页面地址，优先直接跳转过去。
    const detail = await service.detail(node.id);
    if (detail?.link) {
      router.push(detail.link);
      return;
    }
  } catch {
    // 获取直达地址失败时回退到数据地图详情。
  }
  router.push({ path: '/data-map', query: { node: node.id } });
};
</script>

<style scoped>
.jh-global-search {
  width: 100%;
}

.jh-global-search :deep(.el-autocomplete),
.jh-global-search :deep(.el-input) {
  width: 100%;
}

.jh-global-search :deep(.el-input__wrapper) {
  height: 34px;
  padding: 0 12px;
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.08);
  box-shadow: inset 0 0 0 1px rgba(126, 166, 255, 0.18);
  transition:
    background 0.18s ease,
    box-shadow 0.18s ease;
}

.jh-global-search :deep(.el-input__wrapper:hover) {
  background: rgba(255, 255, 255, 0.12);
}

.jh-global-search :deep(.el-input__wrapper.is-focus) {
  background: rgba(255, 255, 255, 0.14);
  box-shadow: inset 0 0 0 1px rgba(126, 166, 255, 0.55);
}

.jh-global-search :deep(.el-input__inner) {
  color: #fff;
  font-size: 13px;
}

.jh-global-search :deep(.el-input__inner::placeholder) {
  color: rgba(210, 226, 255, 0.45);
}

.jh-global-search :deep(.el-input__prefix),
.jh-global-search :deep(.el-input__clear) {
  color: rgba(210, 226, 255, 0.6);
}

.jh-global-search__item {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  padding: 3px 8px;
  line-height: 1.25;
}

.jh-global-search__tag {
  flex: none;
  height: 18px;
  padding: 0 6px;
  font-size: 11px;
}

.jh-global-search__body {
  flex: 1;
  min-width: 0;
}

.jh-global-search__name {
  overflow: hidden;
  color: var(--el-text-color-primary);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.25;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.jh-global-search__qualified {
  overflow: hidden;
  color: var(--el-text-color-secondary);
  font-size: 11px;
  line-height: 1.2;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.jh-global-search__jump {
  flex: none;
  color: var(--el-text-color-placeholder);
  font-size: 11px;
}

:global(.jh-global-search-popper) {
  border-radius: 10px;
  box-shadow: 0 16px 36px rgba(15, 23, 42, 0.16);
}

:global(.jh-global-search-popper .el-autocomplete-suggestion__wrap) {
  max-height: 320px;
  padding: 3px;
}

:global(.jh-global-search-popper .el-autocomplete-suggestion__list li) {
  padding: 0;
  border-radius: 6px;
}

:global(.jh-global-search-popper .el-autocomplete-suggestion__list li.highlighted) {
  background: #eef4ff;
}
</style>
