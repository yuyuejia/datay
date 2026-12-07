<template>
  <el-form name="editForm" label-position="top">
    <div>
      <!-- 引入 DataSourceSelector 组件 -->
      <el-form-item label="数据源">
        <DataSourceSelector
          type="source"
          :datasourceId="formData.sourceId"
          :schema="formData.schema"
          @selected="handleDataSourceSelected"
        />
      </el-form-item>
      <el-form-item label="表名">
        <!-- 使用 DataSourceTableSelector 组件（多选） -->
        <DataSourceTableSelector
          :key="tableSelectorKey"
          :dataSourceId="formData.sourceId"
          :schema="formData.schema"
          :selectedTable="null"
          :selectedTables="formData.tables"
          :multiple="true"
          @selected="handleTablesSelected"
        />
        <small class="form-text text-muted"> 不选择任何表时，表示同步该 schema 下的所有表 </small>
        <small class="form-text text-muted"> 自动按单列主键分区；没有主键时整表作为一个分区；并发数大于 1 时多个线程共享分区查询 </small>
      </el-form-item>
      <el-form-item label="同步模式">
        <el-select id="syncMode" name="syncMode" v-model="formData.syncMode">
          <el-option value="full" label="全量同步" />
          <el-option value="incremental" label="增量同步" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="formData.syncMode === 'incremental'" label="增量字段">
        <div v-if="formData.tables.length === 0" class="empty-tip">增量同步需至少选择一张表，并为其选择增量字段</div>
        <div v-else class="incr-column-list">
          <div v-for="item in formData.tables" :key="item.table" class="incr-column-item">
            <label class="incr-column-label">{{ item.table }}</label>
            <DataSourceTableFieldSelector
              :dataSourceId="formData.sourceId"
              :schema="formData.schema"
              :table="item.table"
              :selectedFields="[]"
              :selectedField="formData.incrColumns[item.table] || ''"
              :multiple="false"
              @selected="field => handleIncrColumnSelected(item.table, field)"
            />
          </div>
        </div>
      </el-form-item>
      <el-form-item>
        <template #label>where <DynamicParameterHelp /></template>
        <el-input
          id="where"
          name="where"
          v-model="formData.where"
          placeholder="例如 stat_date >= '${attr:start_date}'，支持 ${attr:属性名}、#{...} 动态参数"
        />
        <small class="form-text text-muted">支持 ${attr:属性名}、${属性名}、#{...} 等动态参数；字符串和日期需要自行加引号</small>
      </el-form-item>
      <el-collapse>
        <el-collapse-item title="高级配置" name="advanced">
          <el-form-item label="每批行数">
            <el-input-number
              id="batchSize"
              name="batchSize"
              :controls="false"
              v-model="formData.batchSize"
              :min="1"
              :step="1000"
              controls-position="right"
            />
            <small class="form-text text-muted"> 每个 FlowFile 承载的记录数，默认 10000；调小可降低单批内存占用并让下游更早处理 </small>
          </el-form-item>
          <el-form-item label="分区大小">
            <el-input-number
              id="splitSize"
              name="splitSize"
              :controls="false"
              v-model="formData.splitSize"
              :min="1"
              :step="10000"
              controls-position="right"
            />
            <small class="form-text text-muted"> 每个分区目标行数，默认 100000；按单列主键切分，没有主键时整表作为一个分区 </small>
          </el-form-item>
        </el-collapse-item>
      </el-collapse>
    </div>
  </el-form>
</template>

<script setup>
import { reactive, computed } from 'vue';
import { defineProps, defineEmits } from 'vue';
import { ElMessage } from 'element-plus';
import DataSourceSelector from '@/components/DataSourceSelector.vue';
import DataSourceTableSelector from '@/components/DataSourceTableSelector.vue'; // 引入组件
import DataSourceTableFieldSelector from '@/components/DataSourceTableFieldSelector.vue'; // 引入组件
import DynamicParameterHelp from '../DynamicParameterHelp.vue';

const props = defineProps({
  node: Object,
});

const emits = defineEmits(['save']);

// 解析已保存的表名（后端以逗号分隔字符串存储）
const initTables = () => {
  const tableStr = props.node?.data?.config?.table;
  if (!tableStr || typeof tableStr !== 'string') {
    return [];
  }
  return tableStr
    .split(',')
    .map(name => name.trim())
    .filter(Boolean)
    .map(name => ({ table: name }));
};

// 解析已保存的增量字段（新格式为 JSON，兼容旧的纯字段名格式）
const initIncrColumns = tables => {
  const raw = props.node?.data?.config?.incrColumn;
  if (!raw || typeof raw !== 'string' || !raw.trim()) {
    return {};
  }
  try {
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === 'object') {
      return parsed;
    }
  } catch {
    // 非 JSON，按单表纯字段名处理
    if (tables.length === 1) {
      return { [tables[0].table]: raw.trim() };
    }
  }
  return {};
};

const tables = initTables();
const incrColumns = initIncrColumns(tables);

const initBatchSize = () => {
  const raw = props.node?.data?.config?.batchSize ?? props.node?.data?.config?.maxRowsPerPartition;
  const value = Number(raw);
  return Number.isFinite(value) && value > 0 ? value : 10000;
};

const initSplitSize = () => {
  const value = Number(props.node?.data?.config?.splitSize);
  return Number.isFinite(value) && value > 0 ? value : 100000;
};

const formData = reactive({
  sourceId: props.node?.data?.config?.sourceId,
  schema: props.node?.data?.config?.schema,
  tables,
  incrColumns,
  syncMode: Object.keys(incrColumns).length > 0 ? 'incremental' : 'full',
  where: props.node?.data?.config?.where,
  batchSize: initBatchSize(),
  splitSize: initSplitSize(),
});

// 表选择变化时重新挂载选择器，保证弹窗中的勾选状态与已选表一致
const tableSelectorKey = computed(() => formData.tables.map(item => item.table).join(','));

// 处理数据源选择事件
const handleDataSourceSelected = selectedData => {
  formData.sourceId = selectedData.dataSourceId;
  formData.schema = selectedData.schema;
  formData.tables = []; // 切换数据源时清空表名
  formData.incrColumns = {};
};

// 处理表选择事件（多选）
const handleTablesSelected = selection => {
  const selected = Array.isArray(selection) ? selection : [];
  formData.tables = selected;
  const names = new Set(selected.map(item => item.table));
  Object.keys(formData.incrColumns).forEach(name => {
    if (!names.has(name)) {
      delete formData.incrColumns[name];
    }
  });
};

// 处理增量字段选择事件
const handleIncrColumnSelected = (tableName, selectedField) => {
  formData.incrColumns[tableName] = selectedField?.name || '';
};

const saveConfig = async () => {
  if (!formData.sourceId) {
    ElMessage.error('请选择数据源');
    return;
  }
  if (!formData.batchSize || formData.batchSize < 1) {
    ElMessage.error('每批行数必须大于 0');
    return;
  }
  if (!formData.splitSize || formData.splitSize < 1) {
    ElMessage.error('分区大小必须大于 0');
    return;
  }

  const tableStr = formData.tables.map(item => item.table).join(',');

  let incrColumn = '';
  if (formData.syncMode === 'incremental') {
    if (formData.tables.length === 0) {
      ElMessage.error('增量同步需至少选择一张表');
      return;
    }
    const missing = formData.tables.filter(item => !formData.incrColumns[item.table]);
    if (missing.length > 0) {
      ElMessage.error(`请为表 ${missing.map(item => item.table).join('、')} 选择增量字段`);
      return;
    }
    const incrMap = {};
    formData.tables.forEach(item => {
      incrMap[item.table] = formData.incrColumns[item.table];
    });
    incrColumn = JSON.stringify(incrMap);
  }

  emits('save', {
    sourceId: formData.sourceId,
    schema: formData.schema,
    table: tableStr,
    where: formData.where,
    incrColumn,
    batchSize: formData.batchSize,
    splitSize: formData.splitSize,
  });
};

defineExpose({ saveConfig });
</script>

<style scoped>
.form-actions {
  margin-top: 30px;
  text-align: right;
}

.form-group {
  margin-bottom: 20px;
}

.empty-tip {
  color: var(--el-color-warning);
  font-size: 13px;
}

.incr-column-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.incr-column-item {
  display: flex;
  align-items: center;
  gap: 12px;
}

.incr-column-label {
  min-width: 120px;
  font-weight: normal;
  color: var(--el-text-color-regular);
  margin-bottom: 0;
}
</style>
