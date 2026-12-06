<template>
  <el-form name="editForm" label-position="top">
    <el-form-item label="数据源">
      <DataSourceSelector type="source" :datasource-id="formData.sourceId" :schema="formData.schema" @selected="handleDataSourceSelected" />
    </el-form-item>
    <el-form-item label="SQL语句">
      <SqlEditor v-model="formData.sql" dialect="sql" :rows="8" :maxlength="5000" placeholder="请输入要执行的SQL语句" />
      <small class="form-text text-muted"> 支持DDL、DML等各种SQL操作，如CREATE TABLE, INSERT, UPDATE等 </small>
    </el-form-item>
  </el-form>
</template>

<script setup>
import { reactive } from 'vue';
import { defineProps, defineEmits } from 'vue';
import { ElMessage } from 'element-plus';
import DataSourceSelector from '@/components/DataSourceSelector.vue';
import SqlEditor from '@/components/SqlEditor.vue';

const props = defineProps({
  node: Object,
});

const emits = defineEmits(['save']);

const formData = reactive({
  sourceId: props.node?.data?.config?.sourceId,
  schema: props.node?.data?.config?.schema,
  sql: props.node?.data?.config?.sql || '',
});

const handleDataSourceSelected = selectedData => {
  formData.sourceId = selectedData.dataSourceId;
  formData.schema = selectedData.schema;
};

const saveConfig = async () => {
  if (!formData.sourceId) {
    ElMessage.error('请选择数据源');
    return;
  }
  if (!formData.sql.trim()) {
    ElMessage.error('请输入SQL语句');
    return;
  }
  emits('save', formData);
};

defineExpose({ saveConfig });
</script>

<style scoped>
.form-group {
  margin-bottom: 20px;
}
.form-control {
  width: 100%;
  padding: 8px 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  font-size: 14px;
}
.form-control:focus {
  border-color: var(--el-color-primary);
  outline: none;
  box-shadow: 0 0 0 2px rgba(64, 158, 255, 0.2);
}
.form-text {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  margin-top: 4px;
}
.form-actions {
  margin-top: 30px;
  text-align: right;
}
textarea {
  resize: vertical;
  min-height: 120px;
  font-family: monospace;
}
</style>
