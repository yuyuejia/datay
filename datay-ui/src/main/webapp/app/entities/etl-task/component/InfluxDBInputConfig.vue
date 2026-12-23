<template>
  <el-form name="editForm" label-position="top">
    <el-form-item label="数据源">
      <DataSourceSelector
        type="source"
        :datasourceId="formData.sourceId"
        :schema="formData.schema"
        dataSourceType="INFLUXDB"
        @selected="handleDataSourceSelected"
      />
      <small class="form-text text-muted"> 选择 InfluxDB 数据源，Schema 即 Bucket（2.x）/ Database（1.x / 3.x） </small>
    </el-form-item>
    <el-form-item label="measurement（表名）">
      <DataSourceTableSelector
        :key="measurementSelectorKey"
        :dataSourceId="formData.sourceId"
        :schema="formData.schema"
        :selectedTable="formData.measurement || null"
        :selectedTables="[]"
        :multiple="false"
        @selected="handleMeasurementSelected"
      />
      <small class="form-text text-muted"> 可从 InfluxDB 表（measurement）清单选择，也可手动输入；填写自定义查询语句时可清空 </small>
    </el-form-item>
    <el-form-item label="同步字段（可选）">
      <DataSourceTableFieldSelector
        class="influx-field-selector"
        :key="fieldSelectorKey"
        :dataSourceId="formData.sourceId"
        :schema="formData.schema"
        :table="formData.measurement"
        :selectedFields="selectedFieldObjects"
        :selectedField="null"
        :multiple="true"
        @selected="handleFieldsSelected"
      />
      <small class="form-text text-muted">
        不选择时同步全部字段；time 和增量字段会自动包含在查询结果中；填写自定义查询语句时以查询结果字段为准
      </small>
    </el-form-item>
    <el-form-item label="同步模式">
      <el-radio-group id="syncMode" name="syncMode" v-model="formData.syncMode" @change="handleSyncModeChange">
        <el-radio-button value="full">全量同步</el-radio-button>
        <el-radio-button value="incremental">增量同步</el-radio-button>
      </el-radio-group>
      <small class="form-text text-muted"> 全量同步每次读取全部或指定时间范围内的数据；增量同步按增量字段从上次水位续跑 </small>
    </el-form-item>
    <el-form-item label="起始时间 (start)">
      <el-input id="start" name="start" v-model="formData.start" placeholder="可选，如 -30d 或 2024-01-01T00:00:00Z" />
      <small class="form-text text-muted"> 留空表示不限制起始时间；起始时间和结束时间均留空时同步所有数据 </small>
    </el-form-item>
    <el-form-item label="结束时间 (stop)">
      <el-input id="stop" name="stop" v-model="formData.stop" placeholder="可选，如 now() 或 2024-12-31T23:59:59Z" />
      <small class="form-text text-muted"> 留空表示不限制结束时间，读取到最新数据 </small>
    </el-form-item>
    <el-form-item v-if="formData.syncMode === 'incremental'" label="增量字段 (incrColumn)">
      <el-input id="incrColumn" name="incrColumn" v-model="formData.incrColumn" placeholder="默认 time" />
      <small class="form-text text-muted">
        默认 time；时间字段请填 time，InfluxDB 3.x / 1.x 也支持数值或字符串字段。增量同步请搭配 append 或 update 写入模式，避免 overwrite 清空历史数据
      </small>
    </el-form-item>
    <el-collapse v-model="activePanels" class="advanced-collapse">
      <el-collapse-item title="高级配置" name="advanced">
        <el-form-item label="自定义查询语句">
          <el-input
            id="query"
            name="query"
            type="textarea"
            :rows="4"
            v-model="formData.query"
            placeholder='可选。2.x 填写 Flux，例如：from(bucket:"mybucket") |> range(start:-1h)；1.x 填写 InfluxQL；3.x 填写 SQL 或 InfluxQL'
          />
          <small class="form-text text-muted"> 留空则按 Schema + measurement + 起止时间自动生成查询语句；自定义查询保持原样执行 </small>
        </el-form-item>
        <el-form-item label="批大小 (batchSize)">
          <el-input id="batchSize" name="batchSize" v-model="formData.batchSize" placeholder="默认 1000" />
          <small class="form-text text-muted"> 每个 FlowFile 承载的记录数，默认 1000 </small>
        </el-form-item>
      </el-collapse-item>
    </el-collapse>
  </el-form>
</template>

<script setup>
import { computed, reactive, ref } from 'vue';
import { defineProps, defineEmits } from 'vue';
import { ElMessage } from 'element-plus';
import DataSourceSelector from '@/components/DataSourceSelector.vue';
import DataSourceTableSelector from '@/components/DataSourceTableSelector.vue';
import DataSourceTableFieldSelector from '@/components/DataSourceTableFieldSelector.vue';

const props = defineProps({ node: Object });
const emits = defineEmits(['save']);

const parseFieldNames = value => {
  let items = value;
  if (typeof items === 'string') {
    const text = items.trim();
    if (!text) {
      return [];
    }
    if (text.startsWith('[')) {
      try {
        items = JSON.parse(text);
      } catch {
        items = text.split(',');
      }
    } else {
      items = text.split(',');
    }
  }
  if (!Array.isArray(items)) {
    return [];
  }
  return items
    .map(item => (typeof item === 'string' ? item : item?.name || item?.field || item?.fieldName || item?.columnName || ''))
    .map(name => String(name || '').trim())
    .filter(Boolean);
};

const config = props.node?.data?.config || {};
const legacyAllTime = config.allTime === true || config.allTime === 'true';
const savedIncrColumn = String(config.incrColumn ?? '').trim();
const initialSyncMode =
  config.syncMode === 'full' || config.syncMode === 'incremental'
    ? config.syncMode
    : savedIncrColumn
      ? 'incremental'
      : 'full';

const formData = reactive({
  sourceId: config.sourceId,
  schema: config.schema || '',
  measurement: config.measurement || '',
  fields: parseFieldNames(config.fields),
  syncMode: initialSyncMode,
  // 兼容旧配置：allTime=true 等价于不设置起止时间，读取全部数据
  start: legacyAllTime ? '' : String(config.start || ''),
  stop: legacyAllTime ? '' : String(config.stop || ''),
  incrColumn: savedIncrColumn || 'time',
  query: config.query || '',
  batchSize: config.batchSize ? String(config.batchSize) : '1000',
});

// 已保存高级配置时默认展开，避免自定义查询、批大小等配置被折叠后不易发现
const hasAdvancedConfig = () => {
  const batchSize = String(formData.batchSize ?? '1000').trim();
  return Boolean(String(formData.query ?? '').trim()) || (batchSize !== '' && batchSize !== '1000');
};
const activePanels = ref(hasAdvancedConfig() ? ['advanced'] : []);

const measurementSelectorKey = computed(() => `${formData.sourceId || ''}::${formData.schema || ''}`);
const fieldSelectorKey = computed(
  () => `${formData.sourceId || ''}::${formData.schema || ''}::${formData.measurement || ''}`,
);
const selectedFieldObjects = computed(() => formData.fields.map(name => ({ name })));

const handleDataSourceSelected = selectedData => {
  const changed = formData.sourceId !== selectedData.dataSourceId || formData.schema !== selectedData.schema;
  formData.sourceId = selectedData.dataSourceId;
  formData.schema = selectedData.schema;
  if (changed) {
    // 表清单随数据源/Schema 变化，旧的 measurement 与字段不再有效
    formData.measurement = '';
    formData.fields = [];
  }
};

const handleMeasurementSelected = selection => {
  const next = selection?.table || '';
  if (next !== formData.measurement) {
    // 切换表后旧字段选择不再有效
    formData.fields = [];
  }
  formData.measurement = next;
};

const handleFieldsSelected = selection => {
  const list = Array.isArray(selection) ? selection : [];
  formData.fields = list
    .map(item => (typeof item === 'string' ? item : item?.name || item?.field || item?.fieldName || item?.columnName || ''))
    .map(name => String(name || '').trim())
    .filter(Boolean);
};

const handleSyncModeChange = () => {
  if (formData.syncMode === 'incremental' && !String(formData.incrColumn ?? '').trim()) {
    formData.incrColumn = 'time';
  }
};

const saveConfig = async () => {
  if (!formData.sourceId) {
    ElMessage.error('请选择数据源');
    return;
  }
  if (!formData.query && !formData.measurement) {
    ElMessage.error('请填写 measurement 或自定义查询语句');
    return;
  }
  const start = String(formData.start ?? '').trim();
  const stop = String(formData.stop ?? '').trim();
  const incrColumn =
    formData.syncMode === 'incremental' ? String(formData.incrColumn ?? '').trim() || 'time' : '';
  if (formData.syncMode === 'incremental') {
    formData.incrColumn = incrColumn;
  }
  emits('save', {
    sourceId: formData.sourceId,
    schema: formData.schema,
    measurement: formData.measurement,
    fields: [...formData.fields],
    syncMode: formData.syncMode,
    query: formData.query,
    start,
    stop,
    allTime: !start && !stop,
    incrColumn,
    batchSize: formData.batchSize,
  });
};

defineExpose({ saveConfig });
</script>

<style scoped>
.form-text {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  margin-top: 4px;
}

.advanced-collapse {
  margin-top: 8px;
}

.influx-field-selector {
  width: 100%;
}

.influx-field-selector :deep(.field-multi-input) {
  width: 100%;
  box-sizing: border-box;
}
</style>
