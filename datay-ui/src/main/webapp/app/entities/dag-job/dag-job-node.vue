<script setup>
import { computed } from 'vue';
import { Handle, Position } from '@vue-flow/core';

const props = defineProps({
  id: { type: String, required: true },
  data: { type: Object, required: true },
  selected: { type: Boolean, default: false },
});

const typeClass = computed(() => String(props.data.jobType || 'JOB').toLowerCase());

const NODE_TYPE_LABELS = {
  DAG: 'DAG · 子编排',
  DATA_SYNC: '数据迁移',
  DATASET: '数据集任务',
};

const typeLabel = computed(() => {
  const jobType = String(props.data.jobType || 'JOB').toUpperCase();
  return NODE_TYPE_LABELS[jobType] ?? (props.data.jobType || 'JOB');
});

const isOnline = computed(() => String(props.data.status || '').toUpperCase() === 'ONLINE');

const removeSelf = event => {
  event.stopPropagation();
  if (typeof props.data.onDelete === 'function') {
    props.data.onDelete(props.id);
  }
};
</script>

<template>
  <div class="dag-job-node" :class="[`dag-node-type-${typeClass}`, { selected }]">
    <Handle type="target" :position="Position.Left" class="dag-handle" />
    <div class="dag-node-header">
      <span class="dag-node-type">{{ typeLabel }}</span>
      <span class="dag-node-remove" title="删除节点" @click="removeSelf">×</span>
    </div>
    <div class="dag-node-name" :title="data.label">{{ data.label }}</div>
    <div class="dag-node-meta">
      <span v-if="isOnline" class="dag-node-online" title="该任务已上线，加入编排后会与原有调度重复执行">已上线，可能重复执行</span>
    </div>
    <Handle type="source" :position="Position.Right" class="dag-handle" />
  </div>
</template>

<style scoped>
.dag-job-node {
  min-width: 180px;
  max-width: 220px;
  border-radius: 4px;
  background-color: #fff;
  border: 1px solid #c8ccd4;
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.12);
  font-size: 13px;
  color: var(--el-text-color-primary);
  overflow: hidden;
  transition:
    box-shadow 0.2s,
    border-color 0.2s;
}

.dag-job-node.selected {
  border-color: var(--el-color-primary);
  box-shadow: 0 0 0 2px rgba(64, 158, 255, 0.25);
}

.dag-node-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 6px 4px 8px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.dag-node-type {
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.5px;
  color: var(--el-color-primary);
  background-color: var(--el-color-primary-light-9);
  border-radius: 3px;
  padding: 1px 6px;
}

.dag-node-remove {
  width: 18px;
  height: 18px;
  line-height: 16px;
  text-align: center;
  border-radius: 50%;
  cursor: pointer;
  color: var(--el-text-color-secondary);
  font-size: 14px;
  visibility: hidden;
}

.dag-job-node:hover .dag-node-remove {
  visibility: visible;
}

.dag-node-remove:hover {
  color: #fff;
  background-color: var(--el-color-danger);
}

.dag-node-name {
  padding: 8px 10px 2px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.dag-node-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 10px 8px;
}

.dag-node-id {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.dag-node-status {
  font-size: 11px;
  color: var(--el-color-success);
}

.dag-node-online {
  font-size: 10px;
  line-height: 16px;
  color: var(--el-color-warning);
  background-color: var(--el-color-warning-light-9);
  border: 1px solid var(--el-color-warning-light-7);
  border-radius: 4px;
  padding: 0 6px;
  white-space: nowrap;
}

.dag-node-type-sql {
  border-top: 3px solid var(--el-color-success);
}
.dag-node-type-shell {
  border-top: 3px solid var(--el-color-warning);
}
.dag-node-type-etl {
  border-top: 3px solid var(--el-color-primary);
}
.dag-node-type-data_sync {
  border-top: 3px solid #0d9488;
}
.dag-node-type-data_sync .dag-node-type {
  color: #0f766e;
  background-color: #ccfbf1;
}
.dag-node-type-demo {
  border-top: 3px solid #b37feb;
}
.dag-node-type-dag {
  border-top: 3px solid #7c3aed;
  background: linear-gradient(180deg, #faf5ff 0%, #ffffff 45%);
}
.dag-node-type-dag .dag-node-type {
  color: #7c3aed;
  background-color: #f3e8ff;
}

.dag-handle {
  width: 8px;
  height: 8px;
  background-color: var(--el-color-primary);
  border: 1px solid #fff;
}
</style>
