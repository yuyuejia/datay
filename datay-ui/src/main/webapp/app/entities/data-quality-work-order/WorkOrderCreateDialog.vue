<template>
  <el-dialog
    :model-value="modelValue"
    title="发起数据质量问题工单"
    width="760px"
    destroy-on-close
    append-to-body
    @update:model-value="visible = $event"
    @open="onOpen"
  >
    <el-form label-width="112px" class="work-order-form">
      <el-form-item label="关联资产" required>
        <el-select
          v-if="!assetLocked"
          v-model="form.assetNodeId"
          class="full-width"
          filterable
          remote
          clearable
          reserve-keyword
          :remote-method="searchAssets"
          :loading="assetLoading"
          placeholder="搜索资产目录中的表、字段、模型或 API"
          @change="onAssetSelect"
        >
          <el-option v-for="option in assetOptions" :key="option.value" :label="option.label" :value="option.value">
            <div class="asset-option">
              <span class="asset-option-name">{{ option.node.name }}</span>
              <span class="asset-option-type">{{ assetTypeLabel(option.node.type) }}</span>
              <span class="asset-option-path">{{ buildAssetPath(option.node) }}</span>
            </div>
          </el-option>
        </el-select>
        <div v-else class="asset-locked">
          <font-awesome-icon icon="lock" />
          <span>{{ assetInfo?.assetName || assetInfo?.assetNodeId }}</span>
        </div>
      </el-form-item>

      <template v-if="assetInfo">
        <el-descriptions :column="2" size="small" border class="asset-descriptions">
          <el-descriptions-item label="资产路径" :span="2">{{ assetInfo.assetPath || '-' }}</el-descriptions-item>
          <el-descriptions-item label="数据负责人">
            <span :class="{ 'ownership-missing': !assetInfo.dataOwner }">{{ assetInfo.dataOwner || '未维护' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="数据责任人">
            <span :class="{ 'ownership-missing': !assetInfo.dataSteward }">{{ assetInfo.dataSteward || '未维护' }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <el-alert
          v-if="missingOwnership"
          type="warning"
          :closable="false"
          show-icon
          class="ownership-alert"
          title="该资产尚未维护数据权责"
          description="请先在「资产目录 → 管理属性」中补充负责人 / 数据责任人。现在仍可发起工单，但需要手工指定处理人。"
        />
      </template>

      <el-form-item label="工单标题" required>
        <el-input v-model="form.title" maxlength="255" show-word-limit placeholder="例如：订单表主键重复导致口径异常" />
      </el-form-item>

      <el-form-item label="问题描述" required>
        <el-input
          v-model="form.description"
          type="textarea"
          :rows="4"
          maxlength="4000"
          show-word-limit
          placeholder="描述发现的数据质量问题、影响范围和复现方式"
        />
      </el-form-item>

      <el-row :gutter="16">
        <el-col :span="12">
          <el-form-item label="严重级别">
            <el-select v-model="form.severity" class="full-width">
              <el-option v-for="item in WORK_ORDER_SEVERITY_OPTIONS" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
          </el-form-item>
        </el-col>
      </el-row>

      <el-row :gutter="16">
        <el-col :span="12">
          <el-form-item label="处理人">
            <el-select
              v-model="form.assignee"
              class="full-width"
              filterable
              allow-create
              clearable
              default-first-option
              placeholder="默认取数据责任人"
            >
              <el-option v-for="user in candidates" :key="user.login" :label="userLabel(user)" :value="user.login" />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="复核人">
            <el-select
              v-model="form.verifier"
              class="full-width"
              filterable
              allow-create
              clearable
              default-first-option
              placeholder="默认取数据负责人"
            >
              <el-option v-for="user in candidates" :key="user.login" :label="userLabel(user)" :value="user.login" />
            </el-select>
          </el-form-item>
        </el-col>
      </el-row>

      <el-form-item label="期望完成时间">
        <el-date-picker
          v-model="form.dueTime"
          type="datetime"
          class="full-width"
          value-format="YYYY-MM-DDTHH:mm:ss"
          placeholder="留空时按严重级别自动计算"
        />
      </el-form-item>
    </el-form>

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="submit">提交工单</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';

import AssetCatalogService from '@/entities/asset-catalog/asset-catalog.service';
import DataMapService, { type DataMapNode } from '@/entities/data-map/data-map.service';
import DataQualityWorkOrderService, {
  type IDataQualityWorkOrder,
  type IDataQualityWorkOrderUserOption,
} from './data-quality-work-order.service';
import { WORK_ORDER_SEVERITY_OPTIONS, extractErrorMessage, type WorkOrderAssetRef } from './work-order.constants';

const props = withDefaults(
  defineProps<{
    modelValue: boolean;
    asset?: WorkOrderAssetRef | null;
    source?: string;
    sourceRefId?: string;
    sourceRefName?: string;
  }>(),
  {
    asset: null,
    source: 'ASSET_CATALOG',
    sourceRefId: undefined,
    sourceRefName: undefined,
  },
);

const emit = defineEmits<{
  'update:modelValue': [value: boolean];
  created: [workOrder: IDataQualityWorkOrder];
}>();

const service = new DataQualityWorkOrderService();
const assetService = new AssetCatalogService();
const dataMapService = new DataMapService();

const visible = computed({
  get: () => props.modelValue,
  set: value => emit('update:modelValue', value),
});

const assetLocked = computed(() => Boolean(props.asset?.assetNodeId));

const form = reactive({
  assetNodeId: '',
  title: '',
  description: '',
  severity: 'MEDIUM',
  assignee: '',
  verifier: '',
  dueTime: '',
});

const assetInfo = ref<WorkOrderAssetRef | null>(null);
const assetOptions = ref<Array<{ value: string; label: string; node: DataMapNode }>>([]);
const assetLoading = ref(false);
const assetTypeLabels = ref<Record<string, string>>({});
const candidates = ref<IDataQualityWorkOrderUserOption[]>([]);
const submitting = ref(false);
let candidatesLoaded = false;
let metaLoaded = false;

const missingOwnership = computed(() => Boolean(assetInfo.value && !assetInfo.value.dataOwner && !assetInfo.value.dataSteward));

const assetTypeLabel = (type?: string) => (type ? assetTypeLabels.value[type] || type : '-');

const userLabel = (user: IDataQualityWorkOrderUserOption) => {
  if (user.displayName && user.displayName !== user.login) {
    return `${user.displayName}（${user.login}）`;
  }
  return user.login;
};

const buildAssetPath = (node: DataMapNode): string => {
  const parts = [node.dataSourceName, node.schema, node.table].filter(Boolean) as string[];
  if (node.type === 'COLUMN' && node.name) {
    parts.push(node.name);
  }
  return parts.length ? parts.join(' / ') : node.qualifiedName || node.name;
};

const resetForm = () => {
  form.assetNodeId = '';
  form.title = '';
  form.description = '';
  form.severity = 'MEDIUM';
  form.assignee = '';
  form.verifier = '';
  form.dueTime = '';
  assetInfo.value = null;
  assetOptions.value = [];
};

const applyOwnershipDefaults = () => {
  if (!assetInfo.value) {
    return;
  }
  if (!form.title) {
    form.title = `数据质量问题：${assetInfo.value.assetName || assetInfo.value.assetNodeId}`;
  }
  if (!form.assignee) {
    form.assignee = assetInfo.value.dataSteward || assetInfo.value.dataOwner || '';
  }
  if (!form.verifier) {
    form.verifier = assetInfo.value.dataOwner && assetInfo.value.dataOwner !== form.assignee ? assetInfo.value.dataOwner : '';
  }
};

const loadOwnership = async (nodeId: string) => {
  try {
    const attributes = await assetService.attributes(nodeId);
    if (!assetInfo.value || assetInfo.value.assetNodeId !== nodeId) {
      return;
    }
    assetInfo.value.dataOwner = attributes.owner;
    assetInfo.value.dataSteward = attributes.steward;
    applyOwnershipDefaults();
  } catch {
    // 管理属性不存在时仍允许发起，工单会进入待派单。
  }
};

const searchAssets = async (keyword: string) => {
  if (!keyword || keyword.trim().length === 0) {
    assetOptions.value = [];
    return;
  }
  assetLoading.value = true;
  try {
    const result = await dataMapService.search({
      q: keyword.trim(),
      types: 'DATASOURCE,SCHEMA,TABLE,COLUMN,DATA_MODEL,MODEL_FIELD,DATASET,DATA_API',
      limit: 30,
    });
    assetOptions.value = (result.items || []).map(item => ({
      value: item.node.id,
      label: `${item.node.name}（${assetTypeLabel(item.node.type)}）`,
      node: item.node,
    }));
  } catch (error: any) {
    ElMessage.error(extractErrorMessage(error, '搜索资产失败'));
  } finally {
    assetLoading.value = false;
  }
};

const onAssetSelect = async (nodeId: string) => {
  const option = assetOptions.value.find(item => item.value === nodeId);
  if (!option) {
    return;
  }
  assetInfo.value = {
    assetNodeId: option.node.id,
    assetName: option.node.name,
    assetPath: buildAssetPath(option.node),
    assetType: option.node.type,
  };
  form.assignee = '';
  form.verifier = '';
  await loadOwnership(option.node.id);
};

const loadCandidates = async () => {
  if (candidatesLoaded) {
    return;
  }
  try {
    candidates.value = await service.candidates();
    candidatesLoaded = true;
  } catch {
    // 候选用户加载失败不阻断手填处理人。
  }
};

const loadMeta = async () => {
  if (metaLoaded) {
    return;
  }
  try {
    const meta = await assetService.meta();
    assetTypeLabels.value = meta.assetTypes || {};
    metaLoaded = true;
  } catch {
    // 类型标签加载失败时回退显示原始类型。
  }
};

const onOpen = async () => {
  resetForm();
  await Promise.all([loadCandidates(), loadMeta()]);
  if (props.asset?.assetNodeId) {
    assetInfo.value = { ...props.asset };
    form.assetNodeId = props.asset.assetNodeId;
    form.title = `数据质量问题：${props.asset.assetName || props.asset.assetNodeId}`;
    form.assignee = props.asset.dataSteward || props.asset.dataOwner || '';
    form.verifier = props.asset.dataOwner && props.asset.dataOwner !== form.assignee ? props.asset.dataOwner : '';
    await loadOwnership(props.asset.assetNodeId);
  }
};

const submit = async () => {
  if (!form.assetNodeId) {
    ElMessage.warning('请选择关联资产');
    return;
  }
  if (!form.title.trim()) {
    ElMessage.warning('请填写工单标题');
    return;
  }
  if (!form.description.trim()) {
    ElMessage.warning('请填写问题描述');
    return;
  }
  submitting.value = true;
  try {
    const created = await service.create({
      assetNodeId: form.assetNodeId,
      title: form.title.trim(),
      description: form.description.trim(),
      severity: form.severity,
      assignee: form.assignee || undefined,
      verifier: form.verifier || undefined,
      dueTime: form.dueTime ? new Date(form.dueTime).toISOString() : undefined,
      source: props.source,
      sourceRefId: props.sourceRefId,
      sourceRefName: props.sourceRefName,
    });
    ElMessage.success(`质量工单 ${created.orderNo} 已创建`);
    emit('created', created);
    visible.value = false;
  } catch (error: any) {
    ElMessage.error(extractErrorMessage(error, '创建质量工单失败'));
  } finally {
    submitting.value = false;
  }
};
</script>

<style scoped>
.work-order-form :deep(.el-form-item) {
  margin-bottom: 16px;
}

.full-width {
  width: 100%;
}

.asset-locked {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 8px 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  background: var(--el-fill-color-lighter);
  color: var(--el-text-color-regular);
}

.asset-descriptions {
  margin: 0 0 12px 112px;
  width: calc(100% - 112px);
}

.ownership-alert {
  margin: 0 0 16px 112px;
  width: calc(100% - 112px);
}

.ownership-missing {
  color: var(--el-color-warning);
}

.asset-option {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.asset-option-name {
  font-weight: 500;
}

.asset-option-type {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  flex-shrink: 0;
}

.asset-option-path {
  color: var(--el-text-color-placeholder);
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

@media (max-width: 760px) {
  .asset-descriptions,
  .ownership-alert {
    margin-left: 0;
    width: 100%;
  }
}
</style>
