<template>
  <div v-if="progress?.available" class="sync-progress-panel">
    <div class="sync-progress-header">
      <span class="sync-progress-title">同步进度</span>
      <span v-if="progress.currentTable" class="sync-progress-current">当前表：{{ progress.currentTable }}</span>
    </div>

    <el-progress v-if="hasPercent" :percentage="displayPercent" :status="barStatus" :stroke-width="10" :format="formatPercent" />
    <el-progress v-else-if="!isTerminal" :percentage="0" :indeterminate="true" :duration="2" :show-text="false" :stroke-width="8" />

    <div class="sync-progress-summary">
      <span class="sync-progress-read">已同步 {{ formatNumber(progress.readRows) }} 条</span>
    </div>
    <div v-if="progress.knownTotalRows !== null" class="sync-progress-detail">
      进度 {{ displayPercent }}% · {{ formatNumber(progress.knownReadRows) }} / {{ formatNumber(progress.knownTotalRows) }} 条
      <span v-if="progress.isPartialTotal" class="sync-progress-partial">（按有总数统计的表）</span>
    </div>
    <div v-else class="sync-progress-detail">
      {{ isTerminalSuccess ? '同步完成，日志中未包含总条数' : '暂未获取到总条数，仅展示已同步条数' }}
    </div>

    <div v-if="progress.totalTables !== null" class="sync-progress-meta">共 {{ progress.totalTables }} 个表</div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import type { SyncProgressState } from '@/shared/job/sync-progress';

const props = defineProps<{
  progress: SyncProgressState | null;
  status?: string;
}>();

const NUMBER_FORMATTER = new Intl.NumberFormat('zh-CN');
const TERMINAL_FAILURE_STATUSES = ['FAILED', 'TIMEOUT', 'INTERRUPTED'];

const normalizedStatus = computed(() => (props.status || '').toUpperCase());
const isTerminalSuccess = computed(() => normalizedStatus.value === 'SUCCESSFUL');
const isTerminal = computed(() => isTerminalSuccess.value || TERMINAL_FAILURE_STATUSES.includes(normalizedStatus.value));
const hasPercent = computed(() => isTerminalSuccess.value || (props.progress?.percent !== null && props.progress?.percent !== undefined));
const displayPercent = computed(() => {
  if (isTerminalSuccess.value) {
    return 100;
  }
  const percent = props.progress?.percent;
  if (percent === null || percent === undefined) {
    return 0;
  }
  const rounded = Math.min(100, Math.max(0, Math.round(percent)));
  return isTerminal.value ? rounded : Math.min(99, rounded);
});
const barStatus = computed(() => {
  if (isTerminalSuccess.value) {
    return 'success';
  }
  if (TERMINAL_FAILURE_STATUSES.includes(normalizedStatus.value)) {
    return 'exception';
  }
  return undefined;
});

const formatNumber = (value: number): string => NUMBER_FORMATTER.format(Math.max(0, Math.round(value)));
const formatPercent = (percentage: number): string => `${Math.round(percentage)}%`;
</script>

<style scoped>
.sync-progress-panel {
  margin-bottom: 12px;
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-lighter);
}

.sync-progress-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
}

.sync-progress-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.sync-progress-current {
  max-width: 60%;
  overflow: hidden;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sync-progress-summary {
  margin-top: 6px;
  font-size: 12px;
  color: var(--el-text-color-regular);
}

.sync-progress-read {
  font-weight: 600;
}

.sync-progress-detail {
  margin-top: 2px;
  font-size: 12px;
  color: var(--el-text-color-regular);
}

.sync-progress-partial {
  color: var(--el-text-color-secondary);
}

.sync-progress-meta {
  margin-top: 2px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
