<template>
  <div class="global-variable-field">
    <div v-if="rows.length === 0" class="gv-empty">尚未配置变量，点击下方按钮添加</div>
    <div v-for="(row, index) in rows" :key="index" class="gv-row">
      <el-input v-model="row.name" class="gv-name" placeholder="变量名，如 token" clearable @update:model-value="emitChange" />
      <el-input v-model="row.value" class="gv-value" placeholder="变量值，如 ${access_token}" clearable @update:model-value="emitChange" />
      <el-button class="gv-remove" link type="danger" @click="removeRow(index)">删除</el-button>
    </div>
    <el-button size="small" @click="addRow">添加变量</el-button>
    <div class="gv-tip">
      设置后下游组件可用 <code>${变量名}</code> 引用；值支持 <code>${字段名}</code>、<code>${attr:属性名}</code>、
      <code>#{...}</code> 动态参数。
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';

interface VariableRow {
  name: string;
  value: string;
}

const props = defineProps<{
  modelValue?: any;
  field?: any;
  formValues?: Record<string, any>;
  component?: any;
}>();

const emit = defineEmits(['change']);

const rows = ref<VariableRow[]>([]);

const normalize = (raw: any): VariableRow[] => {
  if (Array.isArray(raw)) {
    return raw
      .map(item => {
        if (item && typeof item === 'object') {
          const name = item.name ?? item.key ?? item.variable ?? '';
          return { name: name === null || name === undefined ? '' : String(name), value: item.value == null ? '' : String(item.value) };
        }
        return null;
      })
      .filter((item): item is VariableRow => item !== null);
  }
  if (typeof raw === 'string' && raw.trim()) {
    try {
      return normalize(JSON.parse(raw));
    } catch {
      return [];
    }
  }
  if (raw && typeof raw === 'object') {
    return Object.entries(raw).map(([name, value]) => ({
      name,
      value: value === null || value === undefined ? '' : String(value),
    }));
  }
  return [];
};

const sameRows = (left: VariableRow[], right: VariableRow[]): boolean =>
  left.length === right.length && left.every((item, index) => item.name === right[index].name && item.value === right[index].value);

watch(
  () => props.modelValue,
  value => {
    const next = normalize(value);
    if (!sameRows(next, rows.value)) {
      rows.value = next;
    }
  },
  { immediate: true, deep: true },
);

const emitChange = () => {
  emit('change', {
    value: rows.value.map(row => ({ name: row.name, value: row.value })),
  });
};

const addRow = () => {
  rows.value.push({ name: '', value: '' });
  emitChange();
};

const removeRow = (index: number) => {
  rows.value.splice(index, 1);
  emitChange();
};

defineExpose({ addRow, removeRow });
</script>

<style scoped>
.global-variable-field {
  width: 100%;
}

.gv-row {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-bottom: 8px;
}

.gv-name {
  flex: 0 0 30%;
}

.gv-value {
  flex: 1;
}

.gv-remove {
  flex: 0 0 auto;
}

.gv-empty {
  margin-bottom: 8px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.gv-tip {
  margin-top: 8px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
}

.gv-tip code {
  padding: 1px 4px;
  border-radius: 3px;
  background-color: var(--el-fill-color-light);
  color: var(--el-color-primary);
  font-family: Menlo, Monaco, Consolas, monospace;
}
</style>
