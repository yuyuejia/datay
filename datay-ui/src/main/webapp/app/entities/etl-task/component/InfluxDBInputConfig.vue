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
      <el-input id="measurement" name="measurement" v-model="formData.measurement" placeholder="例如：cpu；填写自定义查询语句时可留空" />
      <small class="form-text text-muted"> 要读取的 measurement（表）名，默认按此构建查询 </small>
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
import { reactive, ref } from 'vue';
import { defineProps, defineEmits } from 'vue';
import { ElMessage } from 'element-plus';
import DataSourceSelector from '@/components/DataSourceSelector.vue';

const props = defineProps({ node: Object });
const emits = defineEmits(['save']);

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

const handleDataSourceSelected = selectedData => {
  formData.sourceId = selectedData.dataSourceId;
  formData.schema = selectedData.schema;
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
</style>
