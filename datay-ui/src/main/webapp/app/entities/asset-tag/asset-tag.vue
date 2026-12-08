<template>
  <div class="asset-tag-container">
    <div class="asset-tag-page-header">
      <div class="asset-tag-title-group">
        <h4 class="asset-tag-title">资产标签</h4>
        <span class="asset-tag-subtitle">维护标签 Key 与可选值，并查看标签关联的资产</span>
      </div>
      <div class="asset-tag-header-actions">
        <el-tag v-if="!editable" size="small" type="info" effect="plain">只读</el-tag>
        <el-button size="small" :loading="loading" @click="reload">
          <font-awesome-icon icon="sync" />
          刷新
        </el-button>
        <el-button v-if="editable" type="primary" size="small" @click="openCreateTag">
          <font-awesome-icon icon="plus" />
          新建标签
        </el-button>
      </div>
    </div>

    <div class="asset-tag-layout">
      <aside class="asset-tag-key-panel">
        <div class="asset-tag-panel-header">
          <h5>标签 Key</h5>
          <span class="asset-tag-count">{{ tags.length }}</span>
        </div>
        <div class="asset-tag-key-list" v-loading="loading">
          <div
            v-for="tag in tags"
            :key="tag.id"
            class="asset-tag-key-item"
            :class="{ active: selectedTagId === tag.id }"
            @click="selectTag(tag.id)"
          >
            <div class="asset-tag-key-name" :title="tag.tagName || tag.tagKey">{{ tag.tagName || tag.tagKey }}</div>
            <div class="asset-tag-key-code">{{ tag.tagKey }}</div>
            <div class="asset-tag-key-meta">
              <span>{{ tag.values?.length || 0 }} 个值</span>
              <span>{{ tag.assetCount || 0 }} 个资产</span>
            </div>
            <span v-if="editable" class="asset-tag-key-actions" @click.stop>
              <el-button link type="primary" size="small" title="编辑标签" @click="openEditTag(tag)">
                <font-awesome-icon icon="pen" />
              </el-button>
              <el-button link type="danger" size="small" title="删除标签" :disabled="(tag.assetCount || 0) > 0" @click="deleteTag(tag)">
                <font-awesome-icon icon="trash" />
              </el-button>
            </span>
          </div>
          <el-empty v-if="!loading && tags.length === 0" description="暂无标签，先新建一个标签 Key" :image-size="64" />
        </div>
      </aside>

      <main class="asset-tag-value-panel">
        <template v-if="selectedTag">
          <div class="asset-tag-value-header">
            <div class="asset-tag-value-title">
              <div class="asset-tag-value-title-row">
                <h5>{{ selectedTag.tagName || selectedTag.tagKey }}</h5>
                <el-tag size="small" effect="plain">{{ selectedTag.tagKey }}</el-tag>
              </div>
              <p>{{ selectedTag.description || '暂无标签描述' }}</p>
            </div>
            <div class="asset-tag-value-actions">
              <el-button size="small" @click="openAssetsDrawer(selectedTag, null)">
                <font-awesome-icon icon="list" />
                查看全部资产
              </el-button>
              <el-button v-if="editable" type="primary" plain size="small" @click="openCreateValue">
                <font-awesome-icon icon="plus" />
                新增值
              </el-button>
              <el-button v-if="editable" size="small" @click="openEditTag(selectedTag)">
                <font-awesome-icon icon="pen" />
                编辑
              </el-button>
              <el-button
                v-if="editable"
                size="small"
                type="danger"
                plain
                :disabled="(selectedTag.assetCount || 0) > 0"
                @click="deleteTag(selectedTag)"
              >
                <font-awesome-icon icon="trash" />
                删除
              </el-button>
            </div>
          </div>

          <el-table :data="selectedTag.values || []" size="small" border empty-text="该标签还没有可选值">
            <el-table-column label="标签值" min-width="180">
              <template #default="{ row }">
                <el-tag size="small" effect="plain">{{ row.tagValue }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="description" label="描述" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">{{ row.description || '-' }}</template>
            </el-table-column>
            <el-table-column label="关联资产" width="100" align="center">
              <template #default="{ row }">{{ row.assetCount || 0 }}</template>
            </el-table-column>
            <el-table-column label="操作" width="240" align="center">
              <template #default="{ row }">
                <el-button
                  link
                  type="primary"
                  size="small"
                  :disabled="(row.assetCount || 0) === 0"
                  :title="(row.assetCount || 0) === 0 ? '该标签值暂无关联资产，可点击「查看全部资产」' : '查看该标签值关联的资产'"
                  @click="openAssetsDrawer(selectedTag, row)"
                >
                  查看资产
                </el-button>
                <template v-if="editable">
                  <el-button link type="primary" size="small" @click="openEditValue(row)">编辑</el-button>
                  <el-button link type="danger" size="small" :disabled="(row.assetCount || 0) > 0" @click="deleteValue(row)">
                    删除
                  </el-button>
                </template>
              </template>
            </el-table-column>
          </el-table>
        </template>
        <el-empty v-else description="从左侧选择标签 Key 查看和维护" :image-size="88" />
      </main>
    </div>

    <el-dialog v-model="tagDialogVisible" :title="tagForm.id ? '编辑标签' : '新建标签'" width="480px" destroy-on-close>
      <el-form :model="tagForm" label-position="top">
        <el-form-item label="标签 Key" required>
          <el-input v-model="tagForm.tagKey" maxlength="128" show-word-limit placeholder="例如 data_domain" />
        </el-form-item>
        <el-form-item label="显示名称">
          <el-input v-model="tagForm.tagName" maxlength="128" placeholder="例如 数据域，留空显示 Key" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="tagForm.description" type="textarea" :rows="3" maxlength="1000" show-word-limit placeholder="可选" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="tagDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitTag">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="valueDialogVisible" :title="valueForm.id ? '编辑标签值' : '新增标签值'" width="520px" destroy-on-close>
      <el-form :model="valueForm" label-position="top">
        <el-form-item label="标签值" required>
          <el-input v-if="valueForm.id" v-model="valueForm.tagValue" maxlength="255" show-word-limit placeholder="例如 交易" />
          <template v-else>
            <el-input v-model="valueForm.tagValuesText" type="textarea" :rows="5" placeholder="每行一个标签值，也可以使用逗号分隔" />
            <div class="asset-tag-batch-hint">支持批量输入，换行或逗号分隔；重复值会自动忽略。</div>
          </template>
        </el-form-item>
        <el-form-item label="描述">
          <el-input
            v-model="valueForm.description"
            type="textarea"
            :rows="3"
            maxlength="1000"
            show-word-limit
            :placeholder="valueForm.id ? '可选' : '可选，将应用到本次新增的所有值'"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="valueDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitValue">保存</el-button>
      </template>
    </el-dialog>

    <AssetTagAssetsDrawer v-model="assetsDrawerVisible" :tag="assetsDrawerTag" :value="assetsDrawerValue" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';

import { useStore } from '@/store';
import AssetTagAssetsDrawer from './AssetTagAssetsDrawer.vue';
import AssetTagService, { type AssetTag, type AssetTagValue } from './asset-tag.service';
import { useAssetTagStore } from './asset-tag.store';

defineOptions({ name: 'AssetTag' });

const accountStore = useStore();
const tagStore = useAssetTagStore();
const service = new AssetTagService();

const tags = computed(() => tagStore.tags);
const loading = computed(() => tagStore.loading);
const selectedTagId = ref('');
const selectedTag = computed(() => tags.value.find(tag => tag.id === selectedTagId.value) || null);
const editable = computed(() => {
  const authorities: string[] = accountStore.account?.authorities || [];
  return (
    authorities.includes('ROLE_ADMIN') || authorities.includes('ROLE_TENANT_ADMIN') || authorities.includes('ROLE_ASSET_CATALOG_EDITOR')
  );
});

const saving = ref(false);

const tagDialogVisible = ref(false);
const tagForm = reactive({
  id: '',
  tagKey: '',
  tagName: '',
  description: '',
});

const valueDialogVisible = ref(false);
const valueForm = reactive({
  id: '',
  tagValue: '',
  tagValuesText: '',
  description: '',
});

const assetsDrawerVisible = ref(false);
const assetsDrawerTag = ref<AssetTag | null>(null);
const assetsDrawerValue = ref<AssetTagValue | null>(null);

const errorMessage = (error: any, fallback: string) =>
  error?.response?.data?.detail || error?.response?.data?.message || error?.message || fallback;

const parseBatchValues = (text: string): string[] => {
  const values: string[] = [];
  const seen = new Set<string>();
  for (const item of text.split(/[\n,，;；]+/)) {
    const value = item.trim();
    if (value && !seen.has(value)) {
      seen.add(value);
      values.push(value);
    }
  }
  return values;
};

const ensureSelection = () => {
  if (!tags.value.length) {
    selectedTagId.value = '';
    return;
  }
  if (!selectedTagId.value || !tags.value.some(tag => tag.id === selectedTagId.value)) {
    selectedTagId.value = tags.value[0].id;
  }
};

const reload = async () => {
  try {
    await tagStore.reload();
    ensureSelection();
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '加载资产标签失败'));
  }
};

const selectTag = (id: string) => {
  selectedTagId.value = id;
};

const openCreateTag = () => {
  tagForm.id = '';
  tagForm.tagKey = '';
  tagForm.tagName = '';
  tagForm.description = '';
  tagDialogVisible.value = true;
};

const openEditTag = (tag: AssetTag) => {
  tagForm.id = tag.id;
  tagForm.tagKey = tag.tagKey;
  tagForm.tagName = tag.tagName || '';
  tagForm.description = tag.description || '';
  tagDialogVisible.value = true;
};

const submitTag = async () => {
  if (!tagForm.tagKey.trim()) {
    ElMessage.warning('请输入标签 Key');
    return;
  }
  saving.value = true;
  try {
    const payload = {
      tagKey: tagForm.tagKey.trim(),
      tagName: tagForm.tagName.trim() || undefined,
      description: tagForm.description.trim() || undefined,
    };
    const saved = tagForm.id ? await service.update(tagForm.id, payload) : await service.create(payload);
    tagDialogVisible.value = false;
    await tagStore.reload();
    selectedTagId.value = saved.id;
    ensureSelection();
    ElMessage.success(tagForm.id ? '标签已更新' : '标签已创建');
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '保存标签失败'));
  } finally {
    saving.value = false;
  }
};

const deleteTag = async (tag: AssetTag) => {
  if ((tag.assetCount || 0) > 0) {
    ElMessage.warning(`该标签已关联 ${tag.assetCount} 个资产，无法删除`);
    return;
  }
  try {
    await ElMessageBox.confirm(`删除标签“${tag.tagName || tag.tagKey}”？标签值也会一并删除。`, '删除标签', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    });
  } catch {
    return;
  }
  try {
    await service.remove(tag.id);
    await tagStore.reload();
    ensureSelection();
    ElMessage.success('标签已删除');
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '删除标签失败'));
  }
};

const openCreateValue = () => {
  valueForm.id = '';
  valueForm.tagValue = '';
  valueForm.tagValuesText = '';
  valueForm.description = '';
  valueDialogVisible.value = true;
};

const openEditValue = (value: AssetTagValue) => {
  valueForm.id = value.id;
  valueForm.tagValue = value.tagValue;
  valueForm.tagValuesText = '';
  valueForm.description = value.description || '';
  valueDialogVisible.value = true;
};

const submitValue = async () => {
  const tag = selectedTag.value;
  if (!tag) {
    return;
  }
  if (!valueForm.id) {
    const values = parseBatchValues(valueForm.tagValuesText);
    if (!values.length) {
      ElMessage.warning('请输入标签值');
      return;
    }
    saving.value = true;
    try {
      const created = await service.createValues(tag.id, {
        values,
        description: valueForm.description.trim() || undefined,
      });
      valueDialogVisible.value = false;
      await tagStore.reload();
      selectedTagId.value = tag.id;
      ensureSelection();
      ElMessage.success(`已新增 ${created.length} 个标签值`);
    } catch (error: any) {
      ElMessage.error(errorMessage(error, '批量新增标签值失败'));
    } finally {
      saving.value = false;
    }
    return;
  }

  if (!valueForm.tagValue.trim()) {
    ElMessage.warning('请输入标签值');
    return;
  }
  saving.value = true;
  try {
    await service.updateValue(tag.id, valueForm.id, {
      tagValue: valueForm.tagValue.trim(),
      description: valueForm.description.trim() || undefined,
    });
    valueDialogVisible.value = false;
    await tagStore.reload();
    selectedTagId.value = tag.id;
    ensureSelection();
    ElMessage.success('标签值已更新');
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '保存标签值失败'));
  } finally {
    saving.value = false;
  }
};

const deleteValue = async (value: AssetTagValue) => {
  const tag = selectedTag.value;
  if (!tag) {
    return;
  }
  if ((value.assetCount || 0) > 0) {
    ElMessage.warning(`该标签值已关联 ${value.assetCount} 个资产，无法删除`);
    return;
  }
  try {
    await ElMessageBox.confirm(`删除标签值“${value.tagValue}”？`, '删除标签值', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    });
  } catch {
    return;
  }
  try {
    await service.removeValue(tag.id, value.id);
    await tagStore.reload();
    selectedTagId.value = tag.id;
    ensureSelection();
    ElMessage.success('标签值已删除');
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '删除标签值失败'));
  }
};

const openAssetsDrawer = (tag: AssetTag, value: AssetTagValue | null) => {
  assetsDrawerTag.value = tag;
  assetsDrawerValue.value = value;
  assetsDrawerVisible.value = true;
};

onMounted(reload);
</script>

<style scoped>
.asset-tag-container {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  box-sizing: border-box;
}

.asset-tag-page-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.asset-tag-title-group {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.asset-tag-title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
}

.asset-tag-subtitle {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.asset-tag-header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.asset-tag-layout {
  display: flex;
  flex: 1;
  min-height: 0;
  border: 1px solid var(--el-border-color-light);
  border-radius: 10px;
  overflow: hidden;
  background: var(--el-bg-color);
}

.asset-tag-key-panel {
  width: 300px;
  min-width: 260px;
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
  border-right: 1px solid var(--el-border-color-lighter);
  background: var(--el-fill-color-lighter);
}

.asset-tag-panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 12px 14px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.asset-tag-panel-header h5 {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 14px;
  font-weight: 600;
}

.asset-tag-count {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.asset-tag-key-list {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 8px;
}

.asset-tag-key-item {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 9px 10px;
  border-radius: 4px;
  cursor: pointer;
  transition:
    background 0.18s ease,
    color 0.18s ease;
}

.asset-tag-key-item + .asset-tag-key-item {
  margin-top: 2px;
}

.asset-tag-key-item:hover {
  background: var(--el-fill-color-light);
}

.asset-tag-key-item.active {
  background: var(--el-color-primary-light-9);
}

.asset-tag-key-item.active .asset-tag-key-name {
  color: var(--el-color-primary);
}

.asset-tag-key-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--el-text-color-primary);
  font-size: 13.5px;
  font-weight: 600;
}

.asset-tag-key-code {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--el-text-color-secondary);
  font-size: 11px;
}

.asset-tag-key-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  color: var(--el-text-color-secondary);
  font-size: 11px;
}

.asset-tag-key-actions {
  display: none;
  position: absolute;
  top: 8px;
  right: 8px;
  align-items: center;
  gap: 2px;
}

.asset-tag-key-item:hover .asset-tag-key-actions {
  display: inline-flex;
}

.asset-tag-key-actions :deep(.el-button) {
  height: 20px;
  margin-left: 0;
  padding: 0 2px;
}

.asset-tag-value-panel {
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow: auto;
  padding: 14px 16px 18px;
  background: var(--el-bg-color);
}

.asset-tag-value-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  margin-bottom: 12px;
}

.asset-tag-value-title {
  min-width: 0;
}

.asset-tag-value-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.asset-tag-value-title h5 {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.asset-tag-value-title p {
  margin: 4px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.asset-tag-value-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.asset-tag-batch-hint {
  margin-top: 6px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 18px;
}

@media (max-width: 960px) {
  .asset-tag-layout {
    flex-direction: column;
  }

  .asset-tag-key-panel {
    width: 100%;
    min-width: 0;
    height: 280px;
    border-right: none;
    border-bottom: 1px solid var(--el-border-color-lighter);
  }
}
</style>
