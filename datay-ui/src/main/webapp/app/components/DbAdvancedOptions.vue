<template>
  <div class="db-advanced-options">
    <div v-if="!props.options.length" class="db-advanced-empty">当前数据库暂无特定建表配置。</div>
    <div v-for="group in groups" :key="group.name" class="db-option-group">
      <div class="db-option-group-title">{{ group.name }}</div>
      <el-row :gutter="16">
        <el-col v-for="option in group.options" v-show="isVisible(option)" :key="option.key" :span="option.type === 'textarea' ? 24 : 12">
          <el-form-item :label="option.label" label-width="130px" class="db-option-item">
            <el-select
              v-if="option.type === 'select'"
              :model-value="values[option.key]"
              style="width: 100%"
              @update:model-value="value => updateValue(option, value)"
            >
              <el-option v-for="choice in option.choices || []" :key="choice.value" :label="choice.label" :value="choice.value" />
            </el-select>
            <el-select
              v-else-if="option.type === 'fields'"
              :model-value="getFieldValue(option)"
              multiple
              filterable
              allow-create
              default-first-option
              placeholder="默认"
              style="width: 100%"
              @update:model-value="value => setFieldValue(option, value)"
            >
              <el-option v-for="name in fieldNames" :key="name" :label="name" :value="name" />
            </el-select>
            <el-input
              v-else-if="option.type === 'textarea'"
              :model-value="values[option.key]"
              type="textarea"
              :rows="3"
              :placeholder="option.placeholder"
              @update:model-value="value => updateValue(option, value)"
            />
            <el-input
              v-else-if="option.type === 'number'"
              :model-value="values[option.key]"
              type="number"
              :min="option.min"
              :max="option.max"
              :placeholder="option.placeholder"
              style="width: 160px"
              @update:model-value="value => updateValue(option, value)"
            />
            <el-input
              v-else
              :model-value="values[option.key]"
              :placeholder="option.placeholder"
              @update:model-value="value => updateValue(option, value)"
            />
            <div v-if="option.description" class="db-option-desc">{{ option.description }}</div>
          </el-form-item>
        </el-col>
      </el-row>
    </div>
  </div>
</template>

<script lang="ts" setup>
import { computed } from 'vue';

const props = defineProps<{
  options: any[];
  modelValue: Record<string, string>;
  fields?: any[];
}>();

const emit = defineEmits(['update:modelValue']);

const values = computed<Record<string, string>>(() => props.modelValue || {});

/** 按 group 汇总配置项，保持后端返回顺序。 */
const groups = computed(() => {
  const result: { name: string; options: any[] }[] = [];
  for (const option of props.options) {
    const name = option.group || '高级配置';
    let group = result.find(item => item.name === name);
    if (!group) {
      group = { name, options: [] };
      result.push(group);
    }
    group.options.push(option);
  }
  return result;
});

const fieldNames = computed(() =>
  (props.fields || [])
    .map(field => (typeof field === 'string' ? field : (field?.name ?? field?.fieldName)))
    .filter((name): name is string => Boolean(name)),
);

const isVisible = (option: any): boolean => {
  if (!option.visibleWhenKey) {
    return true;
  }
  const current = values.value[option.visibleWhenKey] ?? '';
  return (option.visibleWhenValues || []).includes(current);
};

const updateValue = (option: any, value: string) => {
  emit('update:modelValue', { ...values.value, [option.key]: value ?? '' });
};

const getFieldValue = (option: any): string[] =>
  (values.value[option.key] || '')
    .split(',')
    .map(item => item.trim())
    .filter(item => item !== '');

const setFieldValue = (option: any, value: string[]) => {
  updateValue(option, (value || []).join(','));
};
</script>

<style scoped>
.db-advanced-options {
  width: 100%;
}

.db-advanced-empty {
  padding: 12px 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.db-option-group + .db-option-group {
  margin-top: 8px;
}

.db-option-group-title {
  margin-bottom: 8px;
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-regular);
}

.db-option-item {
  margin-bottom: 8px;
}

.db-option-desc {
  margin-top: 2px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.4;
}
</style>
