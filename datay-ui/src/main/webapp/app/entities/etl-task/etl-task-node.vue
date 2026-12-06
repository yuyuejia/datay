<script setup>
import { computed } from 'vue';
import { Handle, Position } from '@vue-flow/core';

const props = defineProps({
  id: { type: String, required: true },
  data: { type: Object, required: true },
  selected: { type: Boolean, default: false },
});

const categoryMap = {
  数据输入: 'input',
  实时输入: 'input',
  数据输出: 'output',
  数据处理: 'process',
  调试组件: 'debug',
  其他: 'process',
};

const category = computed(() => categoryMap[props.data.group] || 'process');

const configured = computed(() => {
  const config = props.data.config;
  return config != null && Object.keys(config).length > 0;
});

const removeSelf = event => {
  event.stopPropagation();
  if (typeof props.data.onDelete === 'function') {
    props.data.onDelete(props.id);
  }
};
</script>

<template>
  <div class="etl-task-node" :class="[`etl-node-category-${category}`, { selected }]" :title="`${data.label} · ${data.type}`">
    <Handle type="target" :position="Position.Left" class="etl-handle" />
    <div class="etl-node-header">
      <span class="etl-node-chip">{{ data.group || '其他' }}</span>
      <span class="etl-node-type" :title="data.type">{{ data.type }}</span>
      <span class="etl-node-remove" title="删除节点" @click="removeSelf">×</span>
    </div>
    <div class="etl-node-name">
      <span class="etl-node-name-text">{{ data.label }}</span>
      <span class="etl-node-dot" :class="{ configured }" :title="configured ? '已配置' : '未配置'"></span>
    </div>
    <Handle type="source" :position="Position.Right" class="etl-handle" />
  </div>
</template>

<style scoped>
.etl-task-node {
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

.etl-task-node.selected {
  border-color: var(--el-color-primary);
  box-shadow: 0 0 0 2px rgba(64, 158, 255, 0.25);
}

.etl-node-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 2px 6px 2px 8px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.etl-node-chip {
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.5px;
  color: var(--el-color-primary);
  background-color: var(--el-color-primary-light-9);
  border-radius: 3px;
  padding: 0 5px;
  line-height: 16px;
}

.etl-node-type {
  flex: 1;
  min-width: 0;
  font-size: 10px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  padding: 0 6px;
}

.etl-node-remove {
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

.etl-task-node:hover .etl-node-remove {
  visibility: visible;
}

.etl-node-remove:hover {
  color: #fff;
  background-color: var(--el-color-danger);
}

.etl-node-name {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 4px 8px;
  font-weight: 600;
}

.etl-node-name-text {
  flex: 1;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.etl-node-dot {
  flex-shrink: 0;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background-color: var(--el-border-color);
}

.etl-node-dot.configured {
  background-color: var(--el-color-success);
}

.etl-node-category-input {
  border-top: 3px solid var(--el-color-primary);
}

.etl-node-category-output {
  border-top: 3px solid var(--el-color-success);
}

.etl-node-category-process {
  border-top: 3px solid var(--el-color-warning);
}

.etl-node-category-debug {
  border-top: 3px solid #b37feb;
}

.etl-handle {
  width: 8px;
  height: 8px;
  background-color: var(--el-color-primary);
  border: 1px solid #fff;
}
</style>
