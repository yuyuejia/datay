<template>
  <el-form name="editForm" label-position="top">
    <div>
      <!-- 数据源选择（仅限 MySQL） -->
      <el-form-item label="数据源">
        <DataSourceSelector
          data-source-type="MYSQL"
          :datasource-id="formData.sourceId"
          :schema="formData.schema"
          @selected="handleDataSourceSelected"
        />
      </el-form-item>

      <!-- 表选择（多选，不选默认全部） -->
      <el-form-item label="选择表">
        <DataSourceTableSelector
          :key="tableSelectorKey"
          :data-source-id="formData.sourceId"
          :schema="formData.schema"
          :selected-table="null"
          :selected-tables="formData.tables"
          :multiple="true"
          @selected="handleTablesSelected"
        />
        <small class="form-text text-muted"> 可选择多张表进行同步；不选择任何表时，默认同步该库下的所有表 </small>
      </el-form-item>

      <!-- 数据库过滤模式 -->
      <el-form-item label="数据库过滤模式">
        <el-input
          id="databaseNamePattern"
          name="databaseNamePattern"
          v-model="formData.databaseNamePattern"
          placeholder="例如：test_db.* 或 ^prod_.*"
        />
        <small class="form-text text-muted">
          使用正则表达式过滤数据库，为空表示采集所有数据库。例如：test_db.* 表示采集test_db开头的所有数据库
        </small>
      </el-form-item>

      <!-- 从库 server-id -->
      <el-form-item label="server-id">
        <el-input-number
          :controls="false"
          id="serverId"
          name="serverId"
          v-model="formData.serverId"
          :min="1"
          :max="4294967295"
          placeholder="默认 1000"
        />
        <small class="form-text text-muted">
          伪装成从库的唯一标识，默认 1000。多个任务连接同一 MySQL 实例时需保证 server-id 唯一，避免冲突
        </small>
      </el-form-item>

      <!-- 历史全量快照 -->
      <el-form-item label="首次读取历史全量数据">
        <el-switch id="snapshot" name="snapshot" v-model="formData.snapshot" />
        <small class="form-text text-muted">
          启用后，首次运行（无断点）会先全量读取匹配表的数据，再启动增量同步；任务重启有断点时不重复全量。快照分批大小可在「高级配置」中调整
        </small>
      </el-form-item>

      <!-- 采集 DDL -->
      <el-form-item label="采集 DDL">
        <el-switch id="collectDdl" name="collectDdl" v-model="formData.collectDdl" />
        <small class="form-text text-muted">
          开启后会把匹配范围内的 DDL（如 ALTER / CREATE / DROP TABLE）作为 QUERY 事件下发到下游；默认关闭
        </small>
      </el-form-item>

      <el-collapse>
        <el-collapse-item title="高级配置" name="advanced">
          <!-- 表名过滤正则（兼容旧配置） -->
          <el-form-item label="表名过滤正则（兼容旧配置）">
            <el-input
              id="tableNamePattern"
              name="tableNamePattern"
              v-model="formData.tableNamePattern"
              placeholder="例如：user_.* 或 ^order.*"
            />
            <small class="form-text text-muted">
              用于兼容旧配置：未选择表时按正则过滤表名，为空表示同步库下所有表；已选择表时本项不生效
            </small>
          </el-form-item>

          <!-- Binlog文件位置 -->
          <el-form-item label="Binlog文件">
            <el-input id="binlogFile" name="binlogFile" v-model="formData.binlogFile" placeholder="例如：mysql-bin.000001" />
            <small class="form-text text-muted"> 指定从哪个Binlog文件开始采集，为空表示从当前位置开始 </small>
          </el-form-item>

          <!-- Binlog位置 -->
          <el-form-item label="Binlog位置">
            <el-input-number
              :controls="false"
              id="binlogPosition"
              name="binlogPosition"
              v-model="formData.binlogPosition"
              placeholder="例如：107"
              :min="0"
            />
            <small class="form-text text-muted"> 指定从Binlog文件的哪个位置开始采集，需要与Binlog文件一起使用 </small>
          </el-form-item>

          <el-form-item v-if="formData.snapshot" label="快照分批大小">
            <el-input-number
              :controls="false"
              id="snapshotFetchSize"
              name="snapshotFetchSize"
              v-model="formData.snapshotFetchSize"
              :min="1"
            />
            <small class="form-text text-muted"> 每批下发的记录数，默认 10000 </small>
          </el-form-item>

          <!-- 输出事件元数据 -->
          <el-form-item label="输出事件元数据">
            <el-switch id="includeEventMeta" name="includeEventMeta" v-model="formData.includeEventMeta" />
            <small class="form-text text-muted">
              开启后增量数据记录额外包含 _event_type（INSERT/UPDATE/DELETE）和 _timestamp（Binlog 事件时间，毫秒）；快照数据仅包含
              _event_type；FlowFile 属性不受影响
            </small>
          </el-form-item>

          <el-form-item label="最大重连次数">
            <el-input-number
              :controls="false"
              id="reconnectMaxAttempts"
              name="reconnectMaxAttempts"
              v-model="formData.reconnectMaxAttempts"
              :min="0"
              placeholder="默认 5"
            />
            <small class="form-text text-muted"> 连接异常时自动重连的最大次数，默认 5；0 表示不重连，超过后任务失败 </small>
          </el-form-item>

          <el-form-item label="重连间隔（毫秒）">
            <el-input-number
              :controls="false"
              id="reconnectIntervalMs"
              name="reconnectIntervalMs"
              v-model="formData.reconnectIntervalMs"
              :min="0"
              :step="500"
              placeholder="默认 3000"
            />
            <small class="form-text text-muted"> 两次重连之间的等待时间，默认 3000 毫秒 </small>
          </el-form-item>
        </el-collapse-item>
      </el-collapse>
    </div>
  </el-form>
</template>

<script setup>
import { computed, reactive } from 'vue';
import { defineProps, defineEmits } from 'vue';
import { ElMessage } from 'element-plus';
import DataSourceSelector from '@/components/DataSourceSelector.vue';
import DataSourceTableSelector from '@/components/DataSourceTableSelector.vue';

const props = defineProps({
  node: { type: Object, default: undefined },
});

const emits = defineEmits(['save']);

// 解析已保存的表选择（后端以逗号分隔字符串存储）
const initTables = () => {
  const raw = props.node?.data?.config?.tables;
  if (Array.isArray(raw)) {
    return raw.map(item => (typeof item === 'string' ? { table: item } : item)).filter(item => item?.table);
  }
  if (typeof raw === 'string' && raw.trim()) {
    return raw
      .split(',')
      .map(name => name.trim())
      .filter(Boolean)
      .map(name => ({ table: name }));
  }
  return [];
};

const formData = reactive({
  sourceId: props.node?.data?.config?.sourceId || '',
  schema: props.node?.data?.config?.schema || '',
  tables: initTables(),
  databaseNamePattern: props.node?.data?.config?.databaseNamePattern || '',
  tableNamePattern: props.node?.data?.config?.tableNamePattern || '',
  serverId: props.node?.data?.config?.serverId || 1000,
  binlogFile: props.node?.data?.config?.binlogFile || '',
  binlogPosition: props.node?.data?.config?.binlogPosition || null,
  snapshot: props.node?.data?.config?.snapshot || false,
  snapshotFetchSize: props.node?.data?.config?.snapshotFetchSize || 10000,
  collectDdl: props.node?.data?.config?.collectDdl ?? false,
  includeEventMeta: props.node?.data?.config?.includeEventMeta || false,
  reconnectMaxAttempts: props.node?.data?.config?.reconnectMaxAttempts ?? 5,
  reconnectIntervalMs: props.node?.data?.config?.reconnectIntervalMs ?? 3000,
});

// 表选择变化时重新挂载选择器，保证弹窗勾选状态与已选表一致
const tableSelectorKey = computed(() => formData.tables.map(item => item.table).join(','));

// 处理数据源选择事件
const handleDataSourceSelected = selectedData => {
  formData.sourceId = selectedData.dataSourceId;
  formData.schema = selectedData.schema;
  formData.tables = []; // 切换数据源时清空已选表
};

const handleTablesSelected = selection => {
  formData.tables = (Array.isArray(selection) ? selection : []).filter(item => item?.table);
};

const saveConfig = async () => {
  // 验证必填项
  if (!formData.sourceId) {
    ElMessage.error('请选择数据源');
    return;
  }

  // 如果指定了binlogPosition，必须同时指定binlogFile
  if (formData.binlogPosition && !formData.binlogFile) {
    ElMessage.error('指定Binlog位置时必须同时指定Binlog文件');
    return;
  }

  emits('save', {
    ...formData,
    tables: formData.tables.map(item => item.table).join(','),
  });
};

defineExpose({ saveConfig });
</script>

<style scoped>
.form-group {
  margin-bottom: 20px;
}

.form-group label {
  display: block;
  margin-bottom: 5px;
  font-weight: bold;
}

.form-control {
  width: 100%;
  padding: 8px 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  font-size: 14px;
}

.form-control:focus {
  outline: none;
  border-color: var(--el-color-primary);
}

.form-text {
  display: block;
  margin-top: 5px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.form-actions {
  margin-top: 30px;
  text-align: right;
}
</style>
