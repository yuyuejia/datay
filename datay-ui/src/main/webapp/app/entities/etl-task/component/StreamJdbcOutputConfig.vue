<template>
  <el-form name="editForm" label-position="top">
    <div>
      <!-- 数据源选择 -->
      <el-form-item label="数据源">
        <DataSourceSelector
          type="target"
          :datasourceId="formData.sourceId"
          :schema="formData.schema"
          @selected="handleDataSourceSelected"
        />
      </el-form-item>

      <!-- 表名选择 -->
      <el-form-item label="表名">
        <DataSourceTableSelector
          :dataSourceId="formData.sourceId"
          :schema="formData.schema"
          :selectedTable="formData.table"
          :multiple="false"
          @selected="handleTableSelected"
        />
        <small class="form-text text-muted">
          不设置时默认使用上游表名；设置后，上游多张表的数据都会写入该表。如果需要将多张表分别映射到不同的目标表名，请使用「高级配置」中的「目标表名映射」。
        </small>
      </el-form-item>

      <!-- 写入策略 -->
      <el-form-item label="写入策略">
        <el-select v-model="formData.model">
          <el-option v-for="item in writeModeOptions" :key="item.value" :value="item.value" :label="item.name" />
        </el-select>
      </el-form-item>

      <!-- 命名策略 -->
      <el-form-item label="命名策略">
        <el-select
          id="namingStrategy"
          name="namingStrategy"
          v-model="formData.namingStrategy"
          placeholder="选择表名与字段名命名策略"
          style="width: 100%"
        >
          <el-option v-for="item in namingStrategyOptions" :key="item.value" :value="item.value" :label="item.name" />
        </el-select>
        <small class="form-text text-muted"> 仅在自动建表时作用于表名和字段名，已有目标表不受影响。 </small>
      </el-form-item>

      <!-- 高级配置 -->
      <el-collapse>
        <el-collapse-item title="高级配置" name="advanced">
          <!-- 目标表名映射 -->
          <el-form-item label="目标表名映射">
            <div class="mapping-container">
              <div class="mapping-toolbar">
                <el-button size="small" :loading="loadingUpstream" @click="refreshUpstream(true)">获取上游表名</el-button>
                <el-button size="small" text :disabled="!formData.tableMapping.length" @click="clearTableMapping">清空</el-button>
                <span class="mapping-status">未命中映射时沿用上游表名</span>
              </div>
              <div v-if="!formData.tableMapping.length" class="mapping-empty">暂未配置表名映射，写入时沿用上游表名</div>
              <div v-for="(mapping, index) in formData.tableMapping" :key="index" class="mapping-row">
                <el-select
                  v-model="mapping.source"
                  filterable
                  allow-create
                  default-first-option
                  clearable
                  :loading="loadingUpstream"
                  placeholder="上游表名"
                >
                  <el-option v-for="table in sourceTableOptions" :key="table" :value="table" :label="table" />
                </el-select>
                <span class="mapping-arrow">→</span>
                <el-select
                  v-model="mapping.target"
                  filterable
                  allow-create
                  default-first-option
                  clearable
                  :loading="loadingTargetTables"
                  placeholder="目标表名"
                >
                  <el-option v-for="table in targetTableSelectOptions" :key="table" :value="table" :label="table" />
                </el-select>
                <el-button type="danger" link size="small" @click="removeTableMapping(index)">删除</el-button>
              </div>
              <el-button type="primary" size="small" @click="addTableMapping">添加映射</el-button>
              <small class="form-text text-muted"> 用于多表同步时重命名目标表，按上游表名匹配；未配置或未命中时沿用上游表名。 </small>
            </div>
          </el-form-item>

          <!-- 字段映射 -->
          <el-form-item label="字段映射">
            <div class="mapping-container">
              <div class="mapping-toolbar">
                <el-button size="small" :loading="loadingUpstream" @click="refreshUpstream(true)">获取上游字段</el-button>
                <el-button size="small" :disabled="!targetFields.length" @click="fillSameNameMapping">按同名字段填充</el-button>
                <el-button size="small" text :disabled="!formData.header_map.length" @click="clearMapping">清空</el-button>
                <span class="mapping-status">{{ mappingHint }}</span>
              </div>
              <div v-if="!formData.header_map.length" class="mapping-empty">暂未配置映射，留空表示按同名字段（忽略大小写）自动映射</div>
              <div v-for="(mapping, index) in formData.header_map" :key="index" class="mapping-row">
                <el-select
                  v-model="mapping.source"
                  filterable
                  allow-create
                  default-first-option
                  clearable
                  :loading="loadingUpstream"
                  placeholder="源字段（上游）"
                >
                  <el-option v-for="field in sourceFieldOptions" :key="field.name" :value="field.name" :label="fieldLabel(field)" />
                </el-select>
                <span class="mapping-arrow">→</span>
                <el-select
                  v-model="mapping.target"
                  filterable
                  allow-create
                  default-first-option
                  clearable
                  :loading="loadingTargetFields"
                  placeholder="目标字段"
                >
                  <el-option v-for="field in targetFieldOptions" :key="field.name" :value="field.name" :label="fieldLabel(field)" />
                </el-select>
                <el-button type="danger" link size="small" @click="removeMapping(index)">删除</el-button>
              </div>
              <el-button type="primary" size="small" @click="addMapping">添加映射</el-button>
              <small class="form-text text-muted">
                配置源字段到目标字段的映射关系，留空则按字段名自动映射；目标字段建议从目标表字段中选择。
              </small>
            </div>
          </el-form-item>

          <!-- 批处理数 -->
          <el-form-item label="批处理数">
            <el-input-number :controls="false" v-model="formData.maxRows" controls-position="right" />
          </el-form-item>

          <!-- 忽略执行错误 -->
          <el-form-item label="忽略执行错误">
            <el-switch id="ignoreError" name="ignoreError" v-model="formData.ignoreError" />
            <small class="form-text text-muted"> 开启后，DDL 或数据写入等操作失败时记录日志并继续运行；默认关闭，失败时任务退出 </small>
          </el-form-item>
        </el-collapse-item>
      </el-collapse>
    </div>
  </el-form>
</template>

<script setup>
import { ref, reactive, computed, watch, inject } from 'vue';
import { defineProps, defineEmits } from 'vue';
import { ElMessage } from 'element-plus';
import DataSourceSelector from '@/components/DataSourceSelector.vue';
import DataSourceTableSelector from '@/components/DataSourceTableSelector.vue';
import DataSourceService from '@/entities/data-source/data-source.service';

const props = defineProps({
  node: Object,
});

const emits = defineEmits(['save']);

const dataSourceService = new DataSourceService();
const designContext = inject('etlTaskDesignContext', null);

// 写入策略选项
const writeModeOptions = [
  {
    name: '覆盖写入（OVERWRITE）',
    value: 'overwrite',
    description: '清空目标表后写入新数据',
  },
  {
    name: '追加写入（INSERT）',
    value: 'append',
    description: '将数据追加到目标表中',
  },

  {
    name: '更新写入（UPSERT）',
    value: 'update',
    description: '根据主键更新目标表中的数据',
  },
  {
    name: '自动推断（根据属性推断，适合 CDC）',
    value: 'auto',
    description: '根据数据流事件类型推断写入策略',
  },
];

// 自动建表命名策略选项
const namingStrategyOptions = [
  { name: '保持源表一致（默认）', value: 'SOURCE' },
  { name: '全部大写', value: 'UPPER' },
  { name: '全部小写', value: 'LOWER' },
];

const normalizeHeaderMap = raw => {
  if (typeof raw === 'string') {
    if (!raw.trim()) {
      return [];
    }
    try {
      return normalizeHeaderMap(JSON.parse(raw));
    } catch {
      return [];
    }
  }
  if (!Array.isArray(raw)) {
    return [];
  }
  return raw
    .filter(item => item && typeof item === 'object')
    .map(item => ({
      source: String(item.source ?? item.inColumns ?? ''),
      target: String(item.target ?? item.outColumns ?? ''),
    }));
};

const normalizeTableMapping = raw => {
  if (typeof raw === 'string') {
    if (!raw.trim()) {
      return [];
    }
    try {
      return normalizeTableMapping(JSON.parse(raw));
    } catch {
      return [];
    }
  }
  if (Array.isArray(raw)) {
    return raw
      .filter(item => item && typeof item === 'object')
      .map(item => ({
        source: String(item.source ?? item.key ?? item.from ?? ''),
        target: String(item.target ?? item.value ?? item.to ?? ''),
      }));
  }
  if (raw && typeof raw === 'object') {
    return Object.entries(raw).map(([source, target]) => ({
      source: String(source ?? ''),
      target: String(target ?? ''),
    }));
  }
  return [];
};

const formData = reactive({
  sourceId: props.node?.data?.config?.sourceId,
  schema: props.node?.data?.config?.schema,
  table: props.node?.data?.config?.table,
  columnsMap: props.node?.data?.config?.columnsMap,
  model: props.node?.data?.config?.model || 'overwrite',
  namingStrategy: props.node?.data?.config?.namingStrategy || 'SOURCE',
  updateColumn: props.node?.data?.config?.updateColumn,
  maxRows: props.node?.data?.config?.maxRows || 20000,
  ignoreError: props.node?.data?.config?.ignoreError ?? false,
  header_map: normalizeHeaderMap(props.node?.data?.config?.header_map),
  tableMapping: normalizeTableMapping(props.node?.data?.config?.tableMapping),
});

// 目标表清单：用于目标表名映射下拉选择
const targetTableOptions = ref([]);
const loadingTargetTables = ref(false);

const loadTargetTables = async () => {
  targetTableOptions.value = [];
  if (!formData.sourceId || !formData.schema) {
    return;
  }
  loadingTargetTables.value = true;
  try {
    const res = await dataSourceService.getTables(formData.sourceId, formData.schema);
    const tables = Array.isArray(res?.data) ? res.data : [];
    targetTableOptions.value = tables
      .map(item => (typeof item === 'string' ? item : item?.table))
      .map(name => String(name || '').trim())
      .filter(Boolean);
  } catch (error) {
    console.error('获取目标表清单失败', error);
  } finally {
    loadingTargetTables.value = false;
  }
};

watch([() => formData.sourceId, () => formData.schema], loadTargetTables, { immediate: true });

const targetTableSelectOptions = computed(() => {
  const tables = new Set(targetTableOptions.value);
  formData.tableMapping.forEach(mapping => {
    const name = (mapping.target || '').trim();
    if (name) {
      tables.add(name);
    }
  });
  return Array.from(tables).sort((a, b) => a.localeCompare(b));
});

// 目标表字段：用于目标字段下拉选择
const targetFields = ref([]);
const loadingTargetFields = ref(false);

const loadTargetFields = async () => {
  targetFields.value = [];
  if (!formData.sourceId || !formData.schema || !formData.table) {
    return;
  }
  loadingTargetFields.value = true;
  try {
    const res = await dataSourceService.getFields(formData.sourceId, formData.schema, formData.table);
    targetFields.value = Array.isArray(res?.data) ? res.data : [];
  } catch (error) {
    console.error('获取目标表字段失败', error);
  } finally {
    loadingTargetFields.value = false;
  }
};

watch([() => formData.sourceId, () => formData.schema, () => formData.table], loadTargetFields, { immediate: true });

// 上游字段：通过设计器提供的调试能力获取
const upstreamTables = ref([]);
const loadingUpstream = ref(false);
const upstreamError = ref('');

const refreshUpstream = async (force = false) => {
  if (!designContext || typeof designContext.debugUpstreamTables !== 'function') {
    upstreamError.value = '当前环境无法获取上游字段，请手工输入';
    return;
  }
  loadingUpstream.value = true;
  upstreamError.value = '';
  try {
    const res = await designContext.debugUpstreamTables(props.node?.id, force);
    upstreamTables.value = res?.tables || [];
    upstreamError.value = res?.error || '';
  } catch (error) {
    upstreamError.value = error?.message || '获取上游字段失败';
  } finally {
    loadingUpstream.value = false;
  }
};

const sourceTableOptions = computed(() => {
  const tables = new Set();
  upstreamTables.value.forEach(table => {
    const name = (table?.name || table?.tableName || '').trim();
    if (name) {
      tables.add(name);
    }
  });
  formData.tableMapping.forEach(mapping => {
    const name = (mapping.source || '').trim();
    if (name) {
      tables.add(name);
    }
  });
  return Array.from(tables).sort((a, b) => a.localeCompare(b));
});

const sourceFieldOptions = computed(() => {
  const fields = [];
  const seen = new Set();
  upstreamTables.value.forEach(table => {
    const columnTypes = table.columnTypes || {};
    (table.columns || []).forEach(name => {
      if (!name || seen.has(name)) {
        return;
      }
      seen.add(name);
      fields.push({ name, type: columnTypes[name] || '' });
    });
  });
  formData.header_map.forEach(mapping => {
    const name = (mapping.source || '').trim();
    if (name && !seen.has(name)) {
      seen.add(name);
      fields.push({ name, type: '' });
    }
  });
  return fields;
});

const targetFieldOptions = computed(() => {
  const fields = [];
  const seen = new Set();
  targetFields.value.forEach(field => {
    if (!field?.name || seen.has(field.name)) {
      return;
    }
    seen.add(field.name);
    fields.push({ name: field.name, type: field.type || '' });
  });
  formData.header_map.forEach(mapping => {
    const name = (mapping.target || '').trim();
    if (name && !seen.has(name)) {
      seen.add(name);
      fields.push({ name, type: '' });
    }
  });
  return fields;
});

const mappingHint = computed(() => {
  if (loadingUpstream.value) {
    return '正在获取上游字段...';
  }
  if (upstreamError.value) {
    return upstreamError.value;
  }
  if (upstreamTables.value.length) {
    return `已获取 ${sourceFieldOptions.value.length} 个上游字段`;
  }
  return '可点击「获取上游字段」加载上游字段，也可直接手工输入';
});

const fieldLabel = field => (field.type ? `${field.name} (${field.type})` : field.name);

const addMapping = () => {
  formData.header_map.push({ source: '', target: '' });
};

const removeMapping = index => {
  formData.header_map.splice(index, 1);
};

const clearMapping = () => {
  formData.header_map.splice(0, formData.header_map.length);
};

const addTableMapping = () => {
  formData.tableMapping.push({ source: '', target: '' });
};

const removeTableMapping = index => {
  formData.tableMapping.splice(index, 1);
};

const clearTableMapping = () => {
  formData.tableMapping.splice(0, formData.tableMapping.length);
};

const fillSameNameMapping = () => {
  const existingTargets = new Set(formData.header_map.map(mapping => (mapping.target || '').trim()).filter(Boolean));
  const sourceNames = new Set(sourceFieldOptions.value.map(field => field.name));
  let added = 0;
  targetFields.value.forEach(field => {
    if (!field?.name || existingTargets.has(field.name)) {
      return;
    }
    if (sourceNames.size > 0 && !sourceNames.has(field.name)) {
      return;
    }
    formData.header_map.push({ source: field.name, target: field.name });
    existingTargets.add(field.name);
    added += 1;
  });
  if (added === 0) {
    ElMessage.info('没有可自动填充的同名字段');
  } else {
    ElMessage.success(`已填充 ${added} 个同名字段映射`);
  }
};

// 处理数据源选择事件
const handleDataSourceSelected = selectedData => {
  formData.sourceId = selectedData.dataSourceId;
  formData.schema = selectedData.schema;
  formData.table = ''; // 切换数据源时清空表名
  formData.columnsMap = ''; // 清空字段选择
};

// 处理表选择事件
const handleTableSelected = selectedTable => {
  formData.table = selectedTable?.table || '';
  formData.columnsMap = ''; // 切换表时清空字段选择
};

const saveConfig = async () => {
  const headerMap = [];
  const targets = new Set();
  for (const mapping of formData.header_map) {
    const source = (mapping.source || '').trim();
    const target = (mapping.target || '').trim();
    if (!source && !target) {
      continue;
    }
    if (!source || !target) {
      ElMessage.error('字段映射需同时填写源字段和目标字段');
      return;
    }
    if (targets.has(target)) {
      ElMessage.error(`目标字段「${target}」存在重复映射`);
      return;
    }
    targets.add(target);
    headerMap.push({ source, target });
  }

  const tableMapping = {};
  for (const mapping of formData.tableMapping) {
    const source = (mapping.source || '').trim();
    const target = (mapping.target || '').trim();
    if (!source && !target) {
      continue;
    }
    if (!source || !target) {
      ElMessage.error('目标表名映射需同时填写上游表名和目标表名');
      return;
    }
    if (tableMapping[source] !== undefined) {
      ElMessage.error(`上游表名「${source}」存在重复映射`);
      return;
    }
    tableMapping[source] = target;
  }

  const config = { ...formData, header_map: headerMap };
  if (Object.keys(tableMapping).length) {
    config.tableMapping = tableMapping;
  } else {
    delete config.tableMapping;
  }
  emits('save', config);
};

defineExpose({ saveConfig });
</script>

<style scoped>
.form-group {
  margin-bottom: 15px;
}

label {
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

textarea.form-control {
  resize: vertical;
  min-height: 60px;
}

.mapping-container {
  width: 100%;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  padding: 12px;
  background-color: var(--el-fill-color-extra-light);
}

.mapping-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.mapping-status {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  margin-left: auto;
}

.mapping-empty {
  color: var(--el-text-color-secondary);
  font-size: 13px;
  padding: 4px 0 12px;
}

.mapping-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.mapping-row > :deep(.el-select),
.mapping-row > :deep(.el-input) {
  flex: 1 1 0;
  width: auto;
  min-width: 0;
}

.el-collapse {
  margin-top: 8px;
}

.mapping-arrow {
  color: var(--el-text-color-secondary);
  font-weight: bold;
}

.form-actions {
  margin-top: 30px;
  text-align: right;
}
</style>
