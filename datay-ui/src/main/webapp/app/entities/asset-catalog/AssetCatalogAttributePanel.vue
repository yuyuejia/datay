<template>
  <div class="asset-catalog-attribute-panel">
    <el-form :model="form" label-position="top" size="small" :disabled="!editable">
      <el-row :gutter="12">
        <el-col :xs="24" :sm="12">
          <el-form-item label="负责人">
            <el-select
              v-model="form.owner"
              class="full-width"
              filterable
              clearable
              :loading="userOptionsLoading"
              placeholder="请选择负责人"
            >
              <el-option v-for="user in ownerOptions" :key="`owner-${user.login}`" :label="userOptionLabel(user)" :value="user.login" />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12">
          <el-form-item label="数据责任人">
            <el-select
              v-model="form.steward"
              class="full-width"
              filterable
              clearable
              :loading="userOptionsLoading"
              placeholder="请选择数据责任人"
            >
              <el-option v-for="user in stewardOptions" :key="`steward-${user.login}`" :label="userOptionLabel(user)" :value="user.login" />
            </el-select>
          </el-form-item>
        </el-col>
      </el-row>

      <el-row :gutter="12">
        <el-col :xs="24" :sm="12">
          <el-form-item label="密级">
            <el-select v-model="form.securityLevel" placeholder="未设置" clearable class="full-width">
              <el-option v-for="option in meta?.securityLevels || []" :key="option.value" :label="option.label" :value="option.value" />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12">
          <el-form-item label="生命周期状态">
            <el-select v-model="form.lifecycleStatus" placeholder="未设置" clearable class="full-width">
              <el-option v-for="option in meta?.lifecycleStatuses || []" :key="option.value" :label="option.label" :value="option.value" />
            </el-select>
          </el-form-item>
        </el-col>
      </el-row>

      <el-form-item v-if="showDescription" label="描述">
        <el-input v-model="form.description" type="textarea" :rows="2" placeholder="资产用途、范围等描述" />
      </el-form-item>

      <el-form-item label="业务定义">
        <el-input v-model="form.businessDefinition" type="textarea" :rows="3" placeholder="业务口径、计算逻辑、使用说明" />
      </el-form-item>

      <el-form-item label="标签">
        <div class="asset-tag-editor">
          <div v-if="form.tagAssignments.length" class="asset-tag-list">
            <el-tag
              v-for="tag in form.tagAssignments"
              :key="tag.tagValueId"
              size="small"
              effect="plain"
              :closable="editable"
              @close="removeTag(tag.tagValueId)"
            >
              {{ tagLabel(tag) }}
            </el-tag>
          </div>
          <div v-else class="asset-tag-empty">暂无标签</div>
          <div class="asset-tag-editor-actions">
            <el-button v-if="editable" link type="primary" size="small" @click="openTagDialog()">
              <font-awesome-icon icon="plus" />
              添加标签
            </el-button>
            <el-button link type="primary" size="small" @click="goToTagManagement">
              <font-awesome-icon icon="arrow-right" />
              {{ editable ? '维护标签' : '查看标签' }}
            </el-button>
          </div>
          <div v-if="editable" class="asset-tag-save-hint">标签变更后请点击下方「保存属性」生效。</div>
        </div>
      </el-form-item>

      <el-form-item label="自定义属性">
        <div class="custom-attribute-editor">
          <div v-if="form.customAttributes.length" class="custom-attribute-list">
            <div v-for="(item, index) in form.customAttributes" :key="item.id" class="custom-attribute-row">
              <el-input v-model="item.key" placeholder="属性名" clearable class="custom-attribute-key" />
              <el-input v-model="item.value" placeholder="属性值" clearable class="custom-attribute-value" />
              <el-button
                v-if="editable"
                link
                type="danger"
                size="small"
                title="删除属性"
                class="custom-attribute-remove"
                @click="removeCustomAttribute(index)"
              >
                <font-awesome-icon icon="trash" />
              </el-button>
            </div>
          </div>
          <div v-else class="custom-attribute-empty">暂无自定义属性</div>
          <el-button v-if="editable" link type="primary" size="small" class="custom-attribute-add" @click="addCustomAttribute">
            <font-awesome-icon icon="plus" />
            添加属性
          </el-button>
        </div>
      </el-form-item>

      <div class="attribute-footer">
        <el-button v-if="editable" type="primary" size="small" :loading="saving" @click="save">
          <font-awesome-icon icon="save" />
          保存属性
        </el-button>
        <span v-if="attributes?.updateBy" class="attribute-updated">
          最近更新：{{ attributes.updateBy }} {{ formatTime(attributes.updateTime) }}
        </span>
      </div>
    </el-form>

    <el-dialog v-model="tagDialogVisible" title="添加标签" width="520px" append-to-body destroy-on-close>
      <el-form label-position="top" size="small">
        <el-form-item label="标签 Key">
          <el-select
            v-model="tagDialogKey"
            filterable
            placeholder="选择标签 Key"
            class="full-width"
            :loading="tagStore.loading"
            @change="onTagKeyChange"
          >
            <el-option v-for="tag in tagStore.tags" :key="tag.id" :label="tag.tagName || tag.tagKey" :value="tag.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="标签值">
          <el-select
            v-model="tagDialogValueIds"
            multiple
            filterable
            collapse-tags
            collapse-tags-tooltip
            placeholder="选择一个或多个值"
            class="full-width"
            :disabled="!tagDialogKey"
          >
            <el-option v-for="value in tagDialogValues" :key="value.id" :label="value.tagValue" :value="value.id" />
          </el-select>
        </el-form-item>
        <div v-if="!tagStore.loading && tagStore.tags.length === 0" class="asset-tag-dialog-empty">
          暂无可用标签，请先到「资产标签」页面维护。
        </div>
      </el-form>
      <template #footer>
        <el-button @click="tagDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="applyTagDialog">确定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';

import AssetCatalogService from './asset-catalog.service';
import type { AssetCatalogAttribute, AssetCatalogMeta, AssetCatalogUserOption } from './asset-catalog.service';
import type { AssetTagAssignment } from '@/entities/asset-tag/asset-tag.service';
import { useAssetTagStore } from '@/entities/asset-tag/asset-tag.store';

const props = withDefaults(
  defineProps<{
    assetNodeId: string;
    assetType?: string;
    attributes?: AssetCatalogAttribute | null;
    meta?: AssetCatalogMeta | null;
    editable?: boolean;
    showDescription?: boolean;
  }>(),
  {
    assetType: '',
    attributes: null,
    meta: null,
    editable: false,
    showDescription: true,
  },
);

const emit = defineEmits<{
  saved: [attributes: AssetCatalogAttribute];
}>();

interface CustomAttributeRow {
  id: number;
  key: string;
  value: string;
}

const router = useRouter();
const tagStore = useAssetTagStore();
const service = new AssetCatalogService();
const saving = ref(false);
const userOptions = ref<AssetCatalogUserOption[]>([]);
const userOptionsLoading = ref(false);

const tagDialogVisible = ref(false);
const tagDialogKey = ref('');
const tagDialogValueIds = ref<string[]>([]);
const tagDialogValues = computed(() => tagStore.tags.find(tag => tag.id === tagDialogKey.value)?.values || []);

let customAttributeRowId = 0;
const createCustomAttributeRow = (key = '', value = ''): CustomAttributeRow => ({
  id: ++customAttributeRowId,
  key,
  value,
});

const form = reactive({
  owner: '',
  steward: '',
  description: '',
  businessDefinition: '',
  tagAssignments: [] as AssetTagAssignment[],
  securityLevel: '',
  lifecycleStatus: '',
  customAttributes: [] as CustomAttributeRow[],
});

const userOptionLabel = (user: AssetCatalogUserOption) =>
  user.displayName && user.displayName !== user.login ? `${user.displayName}（${user.login}）` : user.login;

const withLegacyValue = (value: string): AssetCatalogUserOption[] => {
  const options = [...userOptions.value];
  const current = (value || '').trim();
  if (current && !options.some(user => user.login === current)) {
    options.unshift({ login: current, displayName: current });
  }
  return options;
};

const ownerOptions = computed(() => withLegacyValue(form.owner));
const stewardOptions = computed(() => withLegacyValue(form.steward));

const loadUserOptions = async () => {
  userOptionsLoading.value = true;
  try {
    userOptions.value = await service.userOptions();
  } catch (error: any) {
    ElMessage.error(error?.response?.data?.detail || error?.message || '加载用户列表失败');
  } finally {
    userOptionsLoading.value = false;
  }
};

const tagLabel = (assignment: AssetTagAssignment) => {
  const tag = tagStore.tags.find(item => item.id === assignment.tagId);
  const value = tag?.values.find(item => item.id === assignment.tagValueId);
  return `${tag?.tagName || tag?.tagKey || assignment.tagName || assignment.tagKey}: ${value?.tagValue || assignment.tagValue}`;
};

const removeTag = (tagValueId: string) => {
  form.tagAssignments = form.tagAssignments.filter(tag => tag.tagValueId !== tagValueId);
};

const openTagDialog = async (tagId?: string) => {
  try {
    await tagStore.load(true);
  } catch (error: any) {
    ElMessage.error(error?.response?.data?.detail || error?.message || '加载资产标签失败');
    return;
  }
  tagDialogKey.value = tagId || '';
  tagDialogValueIds.value = tagId ? form.tagAssignments.filter(tag => tag.tagId === tagId).map(tag => tag.tagValueId) : [];
  tagDialogVisible.value = true;
};

const onTagKeyChange = () => {
  tagDialogValueIds.value = form.tagAssignments.filter(tag => tag.tagId === tagDialogKey.value).map(tag => tag.tagValueId);
};

const applyTagDialog = () => {
  const tag = tagStore.tags.find(item => item.id === tagDialogKey.value);
  if (!tag) {
    ElMessage.warning('请选择标签 Key');
    return;
  }
  const selectedValueIds = new Set(tagDialogValueIds.value);
  const otherAssignments = form.tagAssignments.filter(item => item.tagId !== tag.id);
  const selectedAssignments = (tag.values || [])
    .filter(value => selectedValueIds.has(value.id))
    .map(value => ({
      tagId: tag.id,
      tagKey: tag.tagKey,
      tagName: tag.tagName,
      tagValueId: value.id,
      tagValue: value.tagValue,
    }));
  form.tagAssignments = [...otherAssignments, ...selectedAssignments];
  tagDialogVisible.value = false;
};

const goToTagManagement = () => {
  router.push({ name: 'AssetTag' });
};

const formatCustomAttributeValue = (value: unknown): string => {
  if (value == null) {
    return '';
  }
  if (typeof value === 'string') {
    return value;
  }
  if (typeof value === 'object') {
    return JSON.stringify(value);
  }
  return String(value);
};

const parseCustomAttributeRows = (raw?: string): CustomAttributeRow[] => {
  if (!raw) {
    return [];
  }
  try {
    const parsed = JSON.parse(raw);
    if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') {
      return [];
    }
    return Object.entries(parsed).map(([key, value]) => createCustomAttributeRow(key, formatCustomAttributeValue(value)));
  } catch {
    return [];
  }
};

const addCustomAttribute = () => {
  form.customAttributes.push(createCustomAttributeRow());
};

const removeCustomAttribute = (index: number) => {
  form.customAttributes.splice(index, 1);
};

const syncForm = () => {
  const attributes = props.attributes;
  form.owner = attributes?.owner || '';
  form.steward = attributes?.steward || '';
  form.description = attributes?.description || '';
  form.businessDefinition = attributes?.businessDefinition || '';
  form.tagAssignments = (attributes?.tagAssignments || []).map(tag => ({ ...tag }));
  form.securityLevel = attributes?.securityLevel || '';
  form.lifecycleStatus = attributes?.lifecycleStatus || '';
  form.customAttributes = parseCustomAttributeRows(attributes?.customAttributes);
};

watch(() => props.attributes, syncForm, { immediate: true, deep: true });

onMounted(() => {
  tagStore.load().catch(() => undefined);
  loadUserOptions();
});

const formatTime = (value?: string) => {
  if (!value) {
    return '';
  }
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString();
};

const buildCustomAttributes = (): { value?: string; error?: string } => {
  const entries = new Map<string, string>();
  for (const row of form.customAttributes) {
    const key = row.key.trim();
    if (!key) {
      if (row.value.trim()) {
        return { error: '自定义属性名不能为空' };
      }
      continue;
    }
    if (entries.has(key)) {
      return { error: `自定义属性名重复：${key}` };
    }
    entries.set(key, row.value);
  }
  return {
    value: entries.size ? JSON.stringify(Object.fromEntries(entries)) : undefined,
  };
};

const save = async () => {
  const customAttributesResult = buildCustomAttributes();
  if (customAttributesResult.error) {
    ElMessage.error(customAttributesResult.error);
    return;
  }
  const customAttributes = customAttributesResult.value;

  saving.value = true;
  try {
    const saved = await service.saveAttributes(props.assetNodeId, {
      ...(props.attributes || {}),
      assetNodeId: props.assetNodeId,
      assetType: props.assetType || props.attributes?.assetType,
      owner: form.owner || undefined,
      steward: form.steward || undefined,
      description: form.description || undefined,
      businessDefinition: form.businessDefinition || undefined,
      tagValueIds: form.tagAssignments.map(tag => tag.tagValueId),
      securityLevel: form.securityLevel || undefined,
      lifecycleStatus: form.lifecycleStatus || undefined,
      customAttributes,
    });
    emit('saved', saved);
    ElMessage.success(form.tagAssignments.length ? '资产属性及标签已保存' : '资产属性已保存');
  } catch (error: any) {
    ElMessage.error(error?.response?.data?.detail || error?.response?.data?.message || error?.message || '保存资产属性失败');
  } finally {
    saving.value = false;
  }
};
</script>

<style scoped>
.asset-catalog-attribute-panel {
  padding: 4px 2px 12px;
}

.full-width {
  width: 100%;
}

.asset-tag-editor {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.asset-tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.asset-tag-empty {
  padding: 8px 10px;
  border: 1px dashed var(--el-border-color-lighter);
  border-radius: 4px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 20px;
}

.asset-tag-editor-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

.asset-tag-editor-actions :deep(.el-button) {
  margin-left: 0;
}

.asset-tag-dialog-empty {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 20px;
}

.asset-tag-save-hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 18px;
}

.custom-attribute-editor {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.custom-attribute-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.custom-attribute-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.6fr) 28px;
  align-items: center;
  gap: 8px;
}

.custom-attribute-remove {
  justify-self: start;
}

.custom-attribute-empty {
  padding: 8px 10px;
  border: 1px dashed var(--el-border-color-lighter);
  border-radius: 4px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 20px;
}

.custom-attribute-add {
  align-self: flex-start;
}

.attribute-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-top: 4px;
}

.attribute-updated {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
