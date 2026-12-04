<template>
  <div v-if="filters.length" class="dashboard-filters">
    <div v-for="filter in filters" :key="filter.id" class="dashboard-filter-item">
      <span class="dashboard-filter-label">{{ filter.label || filter.id }}</span>

      <div v-if="filter.type === 'dateRange'" class="dashboard-filter-date-range">
        <el-date-picker
          :type="datePickerType(filter)"
          class="dashboard-filter-date"
          :style="{ width: isDateTimeFilter(filter) ? '190px' : '150px' }"
          :model-value="dateValue(filter, 'start')"
          :format="datePickerFormat(filter)"
          :value-format="datePickerFormat(filter)"
          :placeholder="datePlaceholder(filter, 'start')"
          clearable
          @update:model-value="value => onDateChange(filter, 'start', value)"
        />
        <span class="dashboard-filter-range-sep">~</span>
        <el-date-picker
          :type="datePickerType(filter)"
          class="dashboard-filter-date"
          :style="{ width: isDateTimeFilter(filter) ? '190px' : '150px' }"
          :model-value="dateValue(filter, 'end')"
          :format="datePickerFormat(filter)"
          :value-format="datePickerFormat(filter)"
          :placeholder="datePlaceholder(filter, 'end')"
          clearable
          @update:model-value="value => onDateChange(filter, 'end', value)"
        />
      </div>

      <el-select
        v-else-if="filter.type === 'select' || filter.type === 'multiSelect'"
        :multiple="filter.type === 'multiSelect'"
        :model-value="selectValue(filter)"
        filterable
        clearable
        collapse-tags
        placeholder="全部"
        :loading="loadingOptions[filter.id]"
        @update:model-value="value => onSelectChange(filter, value)"
        @visible-change="visible => visible && loadOptions(filter)"
      >
        <el-option v-for="option in optionsMap[filter.id] || []" :key="option" :label="option" :value="option" />
      </el-select>

      <el-input
        v-else-if="filter.type === 'input'"
        :model-value="local[filter.id] ?? ''"
        clearable
        placeholder="请输入"
        @update:model-value="value => onInputChange(filter, value)"
        @keyup.enter="onEnter"
      />

      <div v-else-if="filter.type === 'numberRange'" class="dashboard-filter-range">
        <el-input-number
          :model-value="numberValue(filter, 'min')"
          :controls="false"
          placeholder="最小值"
          @update:model-value="value => onNumberChange(filter, 'min', value)"
          @keyup.enter="onEnter"
        />
        <span class="dashboard-filter-range-sep">~</span>
        <el-input-number
          :model-value="numberValue(filter, 'max')"
          :controls="false"
          placeholder="最大值"
          @update:model-value="value => onNumberChange(filter, 'max', value)"
          @keyup.enter="onEnter"
        />
      </div>
    </div>

    <div class="dashboard-filter-actions">
      <el-button v-if="manualQuery" type="primary" @click="runSearch">查询</el-button>
      <el-button text type="primary" @click="reset">重置</el-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue';

import DashboardService from './dashboard.service';
import { initFilterValues } from './filter-utils';
import type { DashboardFilter, DashboardSpec, FilterValues } from './types';

const props = withDefaults(
  defineProps<{
    filters: DashboardFilter[];
    modelValue: FilterValues;
    dashboardId?: string;
    spec?: DashboardSpec;
    manualQuery?: boolean;
  }>(),
  {
    manualQuery: false,
  },
);

const emit = defineEmits<{
  'update:modelValue': [FilterValues];
  search: [FilterValues];
}>();

const service = new DashboardService();
const local = ref<FilterValues>({ ...(props.modelValue || {}) });
const optionsMap = ref<Record<string, string[]>>({});
const loadingOptions = ref<Record<string, boolean>>({});

const defaults = (): FilterValues => initFilterValues(props.filters);

const emitChange = () => emit('update:modelValue', { ...local.value });

/**
 * 手动查询模式下，值变化只更新组件内草稿，等待用户点击“查询”。
 */
const applyChange = () => {
  if (!props.manualQuery) {
    emitChange();
  }
};

const runSearch = () => emit('search', { ...local.value });

const onEnter = () => {
  if (props.manualQuery) {
    runSearch();
  }
};

const isDateTimeFilter = (filter: DashboardFilter): boolean => filter.type === 'dateRange' && filter.dateGranularity === 'datetime';

const datePickerType = (filter: DashboardFilter): 'date' | 'datetime' => (isDateTimeFilter(filter) ? 'datetime' : 'date');

const datePickerFormat = (filter: DashboardFilter): string => (isDateTimeFilter(filter) ? 'YYYY-MM-DD HH:mm:ss' : 'YYYY-MM-DD');

const datePlaceholder = (filter: DashboardFilter, key: 'start' | 'end'): string => {
  if (isDateTimeFilter(filter)) {
    return key === 'start' ? '开始时间' : '结束时间';
  }
  return key === 'start' ? '开始日期' : '结束日期';
};

const dateValue = (filter: DashboardFilter, key: 'start' | 'end'): string => {
  const value = local.value[filter.id];
  if (Array.isArray(value)) {
    return (key === 'start' ? value[0] : value[1]) || '';
  }
  if (value && typeof value === 'object') {
    return value[key] || '';
  }
  return '';
};

const onDateChange = (filter: DashboardFilter, key: 'start' | 'end', value: string | null) => {
  const current = local.value[filter.id];
  const next = current && typeof current === 'object' && !Array.isArray(current) ? { ...current } : { start: '', end: '' };
  next[key] = value || '';
  local.value[filter.id] = next.start || next.end ? next : null;
  applyChange();
};

const selectValue = (filter: DashboardFilter): any => local.value[filter.id] ?? (filter.type === 'multiSelect' ? [] : undefined);
const numberValue = (filter: DashboardFilter, key: 'min' | 'max'): number | undefined => {
  const value = local.value[filter.id];
  return value && typeof value === 'object' ? value[key] : undefined;
};

const onSelectChange = (filter: DashboardFilter, value: any) => {
  local.value[filter.id] = value;
  applyChange();
};

const onInputChange = (filter: DashboardFilter, value: string) => {
  local.value[filter.id] = value;
  applyChange();
};

const onNumberChange = (filter: DashboardFilter, key: 'min' | 'max', value: number | undefined) => {
  const current = local.value[filter.id];
  const next = current && typeof current === 'object' ? { ...current } : { min: undefined, max: undefined };
  next[key] = value;
  local.value[filter.id] = next;
  applyChange();
};

const loadOptions = async (filter: DashboardFilter) => {
  if (filter.type !== 'select' && filter.type !== 'multiSelect') {
    return;
  }
  const fieldTarget = (filter.targets ?? []).find(target => target.datasetId && target.field);
  const hasServerLookup = !!fieldTarget || (filter.targets ?? []).some(target => target.pushdown?.kind === 'metricDimension');
  if (!hasServerLookup || (!props.dashboardId && !props.spec)) {
    optionsMap.value[filter.id] = filter.options?.values ?? [];
    return;
  }
  loadingOptions.value[filter.id] = true;
  try {
    const result = props.dashboardId
      ? await service.loadFilterOptions(props.dashboardId, filter.id)
      : await service.previewFilterOptions(props.spec as DashboardSpec, filter.id);
    optionsMap.value[filter.id] = result.values ?? [];
  } catch {
    optionsMap.value[filter.id] = filter.options?.values ?? [];
  } finally {
    loadingOptions.value[filter.id] = false;
  }
};

const reset = () => {
  local.value = defaults();
  if (props.manualQuery) {
    runSearch();
    return;
  }
  emitChange();
};

watch(
  () => props.modelValue,
  value => {
    local.value = { ...(value || {}) };
  },
  { deep: true },
);

// 设计器会动态增删筛选器，选项需要随定义变化重新加载。
watch(
  () =>
    props.filters.map(filter => `${filter.id}:${JSON.stringify(filter.targets ?? [])}:${JSON.stringify(filter.options ?? {})}`).join('|'),
  () => {
    for (const filter of props.filters) {
      loadOptions(filter);
    }
  },
);

onMounted(() => {
  for (const filter of props.filters) {
    loadOptions(filter);
  }
});
</script>

<style scoped>
.dashboard-filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px 20px;
  padding: 12px 16px;
  color: var(--dashboard-filter-text, var(--el-text-color-regular));
  background: var(--dashboard-filter-bg, #fff);
  border-radius: 4px;
  box-shadow: var(--dashboard-shadow, 0 1px 4px rgb(0 0 0 / 8%));
}

.dashboard-filter-item {
  display: flex;
  align-items: center;
  gap: 8px;
}

.dashboard-filter-label {
  color: var(--dashboard-filter-text, var(--el-text-color-regular));
  font-size: 13px;
  white-space: nowrap;
}

.dashboard-filter-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

.dashboard-filter-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.dashboard-filter-range {
  display: flex;
  align-items: center;
  gap: 6px;
}

.dashboard-filter-date-range {
  display: flex;
  align-items: center;
  gap: 6px;
}

.dashboard-filter-date {
  width: 150px;
}

.dashboard-filter-range-sep {
  color: var(--dashboard-filter-separator, var(--el-text-color-secondary));
}

.dashboard-filter-range :deep(.el-input-number) {
  width: 110px;
}
</style>
