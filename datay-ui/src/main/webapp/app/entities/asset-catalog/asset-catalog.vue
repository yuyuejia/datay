<template>
  <div class="asset-catalog-container">
    <div class="asset-catalog-page-header">
      <div class="asset-catalog-title-group">
        <h4 class="asset-catalog-title">资产目录</h4>
        <span class="asset-catalog-subtitle">技术视角盘点全域资产，业务视角组织资产归属</span>
      </div>
      <div class="asset-catalog-header-actions">
        <el-tag v-if="view === 'business' && !editable" size="small" type="info" effect="plain">只读</el-tag>
        <el-button size="small" :loading="treeLoading" @click="refresh">
          <font-awesome-icon icon="sync" />
          刷新
        </el-button>
      </div>
    </div>

    <div class="asset-catalog-layout">
      <aside class="asset-catalog-tree-panel">
        <el-tabs v-model="view" class="asset-catalog-view-tabs" stretch>
          <el-tab-pane label="技术视角" name="technical" />
          <el-tab-pane label="业务视角" name="business" />
        </el-tabs>
        <div class="asset-catalog-panel-header">
          <div class="asset-catalog-panel-heading">
            <h5 class="asset-catalog-panel-title">{{ view === 'technical' ? '技术资产' : '业务目录' }}</h5>
            <span v-if="view === 'technical'" class="asset-catalog-panel-hint">模块 / 分类 / 资产</span>
          </div>
          <div v-if="view === 'business' && editable" class="asset-catalog-panel-actions">
            <el-button type="primary" plain size="small" @click="openCreateDirectory(null)">
              <font-awesome-icon icon="plus" />
              目录
            </el-button>
            <el-button type="primary" plain size="small" @click="openMountDialog(null, '未分类')">
              <font-awesome-icon icon="database" />
              挂载
            </el-button>
          </div>
        </div>
        <!-- 技术视角和业务视角各自保留独立的树实例，切换页签时不卸载、不重新加载 -->
        <AssetCatalogTree
          v-show="view === 'technical'"
          :key="technicalTreeKey"
          view="technical"
          :tree-data="businessTree"
          :selected-key="view === 'technical' ? selectedNode?.key || '' : ''"
          :editable="editable"
          @select="onSelectNode"
          @add-directory="openCreateDirectory"
          @edit-directory="openEditDirectory"
          @delete-directory="deleteDirectory"
          @mount-assets="onMountAssets"
          @unmount="unmountFromTreeNode"
          @move="onTreeMove"
          @reorder-directory="onReorderDirectory"
        />
        <AssetCatalogTree
          v-show="view === 'business'"
          key="business-tree"
          view="business"
          :tree-data="businessTree"
          :loading="treeLoading"
          :selected-key="view === 'business' ? selectedNode?.key || '' : ''"
          :editable="editable"
          @select="onSelectNode"
          @add-directory="openCreateDirectory"
          @edit-directory="openEditDirectory"
          @delete-directory="deleteDirectory"
          @mount-assets="onMountAssets"
          @unmount="unmountFromTreeNode"
          @move="onTreeMove"
          @reorder-directory="onReorderDirectory"
        />
      </aside>

      <main class="asset-catalog-main-panel">
        <template v-if="selectedDirectory">
          <div class="asset-catalog-directory-header">
            <div class="asset-catalog-directory-title">
              <font-awesome-icon icon="folder" class="asset-catalog-directory-icon" />
              <div>
                <h5>{{ selectedDirectory.label }}</h5>
                <p>{{ selectedDirectory.description || '暂无目录描述' }}</p>
              </div>
            </div>
            <div v-if="editable" class="asset-catalog-directory-actions">
              <el-button size="small" @click="openCreateDirectory(selectedDirectory)">
                <font-awesome-icon icon="plus" />
                子目录
              </el-button>
              <el-button size="small" @click="openMountDialog(selectedDirectory.id ?? null, selectedDirectory.label)">
                <font-awesome-icon icon="database" />
                挂载资产
              </el-button>
              <el-button v-if="selectedDirectory.nodeType === 'DIRECTORY'" size="small" @click="openEditDirectory(selectedDirectory)">
                <font-awesome-icon icon="pencil-alt" />
                编辑
              </el-button>
              <el-button
                v-if="selectedDirectory.nodeType === 'DIRECTORY'"
                size="small"
                type="danger"
                plain
                @click="deleteDirectory(selectedDirectory)"
              >
                <font-awesome-icon icon="trash" />
                删除
              </el-button>
            </div>
          </div>

          <el-descriptions :column="2" size="small" border class="asset-catalog-directory-descriptions">
            <el-descriptions-item label="目录类型">
              {{ selectedDirectory.nodeType === 'UNCATEGORIZED' ? '根级未分类' : '业务目录' }}
            </el-descriptions-item>
            <el-descriptions-item label="资产数量">{{ directoryMounts.length }}</el-descriptions-item>
          </el-descriptions>

          <div class="asset-catalog-table-header">
            <span>已挂载资产 ({{ directoryMounts.length }})</span>
            <el-button
              v-if="editable"
              size="small"
              type="primary"
              plain
              @click="openMountDialog(selectedDirectory.id ?? null, selectedDirectory.label)"
            >
              <font-awesome-icon icon="plus" />
              挂载
            </el-button>
          </div>

          <el-table
            v-loading="directoryLoading"
            :data="directoryMounts"
            size="small"
            border
            class="asset-catalog-mount-table"
            @row-click="openMountAsset"
          >
            <el-table-column label="资产" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">
                <div class="asset-catalog-asset-cell">
                  <font-awesome-icon :icon="assetIcon(row.assetType)" class="asset-catalog-asset-icon" />
                  <span>{{ row.displayName || row.assetNodeId }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="130">
              <template #default="{ row }">
                <el-tag size="small" effect="plain">{{ typeLabel(row.assetType) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="挂载时间" width="170">
              <template #default="{ row }">{{ formatTime(row.updateTime || row.createTime) }}</template>
            </el-table-column>
            <el-table-column v-if="editable" label="操作" width="100" align="center">
              <template #default="{ row }">
                <el-button link type="danger" size="small" @click.stop="unmount(row)">移除</el-button>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-if="!directoryLoading && directoryMounts.length === 0" description="该目录下还没有挂载资产" :image-size="64" />
        </template>

        <AssetCatalogDetail
          v-else-if="selectedAssetDetail || detailLoading"
          :asset-detail="selectedAssetDetail"
          :loading="detailLoading"
          :meta="meta"
          :editable="editable"
          :type-labels="typeLabels"
          @close="clearSelection"
          @attributes-saved="onAttributesSaved"
          @unmount="unmount"
          @select-node="onSelectRelatedNode"
        />

        <template v-else-if="browseNode">
          <div class="asset-catalog-browse-header">
            <div>
              <h5>{{ browseNode.label }}</h5>
              <p>{{ browseNode.nodeType === 'MODULE' ? '选择一个分类继续查看' : '点击资产查看详情' }}</p>
            </div>
            <el-tag size="small" effect="plain">{{ browseChildren.length }} 项</el-tag>
          </div>
          <el-table
            v-loading="browseLoading"
            :data="browseChildren"
            size="small"
            border
            class="asset-catalog-browse-table"
            @row-click="onBrowseRowClick"
          >
            <el-table-column label="名称" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">
                <div class="asset-catalog-asset-cell">
                  <font-awesome-icon :icon="browseIcon(row)" class="asset-catalog-asset-icon" />
                  <span>{{ row.label }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="130">
              <template #default="{ row }">{{ nodeTypeLabel(row) }}</template>
            </el-table-column>
            <el-table-column prop="description" label="描述" min-width="220" show-overflow-tooltip />
            <el-table-column v-if="browseHasCount" label="数量" width="90" align="center">
              <template #default="{ row }">{{ row.count || '-' }}</template>
            </el-table-column>
          </el-table>
          <el-empty v-if="!browseLoading && browseChildren.length === 0" description="该节点下暂无资产" :image-size="64" />
        </template>

        <div v-else class="asset-catalog-empty-state">
          <el-empty description="从左侧选择资产或目录查看详情" :image-size="88" />
        </div>
      </main>
    </div>

    <el-dialog v-model="directoryDialogVisible" :title="directoryForm.id ? '编辑目录' : '新建目录'" width="480px" destroy-on-close>
      <el-form :model="directoryForm" label-position="top">
        <el-form-item label="目录名称" required>
          <el-input v-model="directoryForm.name" maxlength="80" show-word-limit placeholder="请输入目录名称" />
        </el-form-item>
        <el-form-item label="上级目录">
          <el-input :model-value="directoryParentLabel" disabled />
        </el-form-item>
        <el-form-item label="目录描述">
          <el-input v-model="directoryForm.description" type="textarea" :rows="3" placeholder="可选" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="directoryDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="directorySaving" @click="submitDirectory">保存</el-button>
      </template>
    </el-dialog>

    <AssetMountDialog
      v-model="mountDialogVisible"
      :directory-id="mountDirectoryId"
      :directory-label="mountDirectoryLabel"
      :asset-types="typeLabels"
      @mounted="onMountedAssets"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';

import { useStore } from '@/store';
import type { AssetCatalogLineageNode } from './asset-catalog.service';
import AssetCatalogDetail from './AssetCatalogDetail.vue';
import AssetCatalogTree from './AssetCatalogTree.vue';
import AssetMountDialog from './AssetMountDialog.vue';
import AssetCatalogService from './asset-catalog.service';
import type {
  AssetCatalogAssetDetail,
  AssetCatalogAttribute,
  AssetCatalogDirectory,
  AssetCatalogLocation,
  AssetCatalogMeta,
  AssetCatalogMount,
  AssetCatalogTreeNode,
} from './asset-catalog.service';

defineOptions({ name: 'AssetCatalog' });

type ViewMode = 'technical' | 'business';

const store = useStore();
const service = new AssetCatalogService();

const view = ref<ViewMode>('technical');
const meta = ref<AssetCatalogMeta | null>(null);
const typeLabels = ref<Record<string, string>>({});
const businessTree = ref<AssetCatalogTreeNode[]>([]);
const businessTreeLoaded = ref(false);
const treeLoading = ref(false);
const technicalTreeKey = ref('asset-tree-initial');
const selectedNode = ref<AssetCatalogTreeNode | null>(null);
const selectedDirectory = ref<AssetCatalogTreeNode | null>(null);
const directoryMounts = ref<AssetCatalogMount[]>([]);
const directoryLoading = ref(false);
const selectedAssetDetail = ref<AssetCatalogAssetDetail | null>(null);
const detailLoading = ref(false);
const browseNode = ref<AssetCatalogTreeNode | null>(null);
const browseChildren = ref<AssetCatalogTreeNode[]>([]);
const browseLoading = ref(false);

const directoryDialogVisible = ref(false);
const directorySaving = ref(false);
const directoryParentLabel = ref('根目录');
const directoryForm = reactive({
  id: '',
  name: '',
  parentId: null as string | null,
  description: '',
});

const mountDialogVisible = ref(false);
const mountDirectoryId = ref<string | null>(null);
const mountDirectoryLabel = ref('未分类');

const editable = computed(() => {
  const authorities: string[] = store.account?.authorities || [];
  return (
    authorities.includes('ROLE_ADMIN') || authorities.includes('ROLE_TENANT_ADMIN') || authorities.includes('ROLE_ASSET_CATALOG_EDITOR')
  );
});

const browseHasCount = computed(() => browseChildren.value.some(item => item.count > 0));

const errorMessage = (error: any, fallback: string) =>
  error?.response?.data?.detail || error?.response?.data?.message || error?.message || fallback;

const typeLabel = (type?: string) => (type ? typeLabels.value[type] || type : '');

const nodeTypeLabel = (node: AssetCatalogTreeNode) => {
  if (node.nodeType === 'ASSET') {
    return typeLabel(node.assetType);
  }
  if (node.nodeType === 'MODULE') {
    return '模块';
  }
  if (node.nodeType === 'CATEGORY') {
    return '分类';
  }
  if (node.nodeType === 'DIRECTORY') {
    return '目录';
  }
  return node.nodeType;
};

const assetIcon = (type?: string) => {
  switch (type) {
    case 'DATASOURCE':
      return 'database';
    case 'SCHEMA':
    case 'TABLE':
    case 'COLUMN':
      return 'table';
    case 'DATA_MODEL':
    case 'MODEL_FIELD':
      return 'cubes';
    case 'METRIC':
    case 'DATASET':
    case 'DASHBOARD':
      return 'chart-line';
    case 'DATA_API':
      return 'code';
    case 'QUALITY_TASK':
      return 'check-circle';
    case 'ETL_TASK':
    case 'DATA_SYNC':
      return 'sync';
    default:
      return 'list';
  }
};

const browseIcon = (node: AssetCatalogTreeNode) => {
  if (node.nodeType === 'MODULE') {
    return 'cubes';
  }
  if (node.nodeType === 'CATEGORY') {
    return 'list';
  }
  return assetIcon(node.assetType);
};

const formatTime = (value?: string) => {
  if (!value) {
    return '-';
  }
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString();
};

const loadMeta = async () => {
  try {
    meta.value = await service.meta();
    typeLabels.value = meta.value.assetTypes || {};
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '加载资产目录元数据失败'));
  }
};

const loadBusinessTree = async () => {
  treeLoading.value = true;
  try {
    businessTree.value = await service.businessTree();
    businessTreeLoaded.value = true;
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '加载业务目录失败'));
  } finally {
    treeLoading.value = false;
  }
};

const clearSelection = () => {
  selectedNode.value = null;
  selectedDirectory.value = null;
  selectedAssetDetail.value = null;
  directoryMounts.value = [];
  browseNode.value = null;
  browseChildren.value = [];
};

const refresh = async () => {
  if (view.value === 'business') {
    await loadBusinessTree();
    if (selectedDirectory.value) {
      await loadDirectoryMounts(selectedDirectory.value.id ?? null);
    } else if (selectedNode.value?.nodeType === 'ASSET' && selectedNode.value.assetNodeId) {
      await loadAssetDetail(selectedNode.value.assetNodeId);
    }
  } else {
    clearSelection();
    technicalTreeKey.value = `asset-tree-${Date.now()}`;
  }
};

const loadAssetDetail = async (assetNodeId: string) => {
  detailLoading.value = true;
  try {
    selectedAssetDetail.value = await service.detail(assetNodeId);
  } catch (error: any) {
    selectedAssetDetail.value = null;
    ElMessage.error(errorMessage(error, '加载资产详情失败'));
  } finally {
    detailLoading.value = false;
  }
};

const loadDirectoryMounts = async (directoryId: string | null) => {
  directoryLoading.value = true;
  try {
    directoryMounts.value = await service.mounts(directoryId);
  } catch (error: any) {
    directoryMounts.value = [];
    ElMessage.error(errorMessage(error, '加载目录资产失败'));
  } finally {
    directoryLoading.value = false;
  }
};

const loadBrowseChildren = async (node: AssetCatalogTreeNode) => {
  browseLoading.value = true;
  try {
    browseChildren.value = await service.technicalChildren(node.key);
  } catch (error: any) {
    browseChildren.value = [];
    ElMessage.error(errorMessage(error, '加载资产列表失败'));
  } finally {
    browseLoading.value = false;
  }
};

const onSelectNode = async (node: AssetCatalogTreeNode) => {
  selectedNode.value = node;
  selectedDirectory.value = null;
  selectedAssetDetail.value = null;
  directoryMounts.value = [];
  browseNode.value = null;
  browseChildren.value = [];

  if (node.nodeType === 'ASSET' && node.assetNodeId) {
    await loadAssetDetail(node.assetNodeId);
  } else if (node.nodeType === 'DIRECTORY' || node.nodeType === 'UNCATEGORIZED') {
    selectedDirectory.value = node;
    await loadDirectoryMounts(node.id ?? null);
  } else if (node.nodeType === 'MODULE' || node.nodeType === 'CATEGORY') {
    browseNode.value = node;
    await loadBrowseChildren(node);
  }
};

const onBrowseRowClick = async (row: AssetCatalogTreeNode) => {
  await onSelectNode(row);
};

const openMountAsset = async (mount: AssetCatalogMount) => {
  selectedDirectory.value = null;
  browseNode.value = null;
  browseChildren.value = [];
  selectedNode.value = {
    key: `mount:${mount.id}`,
    nodeType: 'ASSET',
    label: mount.displayName || mount.assetNodeId,
    assetType: mount.assetType,
    assetNodeId: mount.assetNodeId,
    id: mount.id,
    count: 1,
    sortOrder: 0,
    expandable: false,
  };
  await loadAssetDetail(mount.assetNodeId);
};

const onSelectRelatedNode = async (node: AssetCatalogLineageNode) => {
  selectedDirectory.value = null;
  browseNode.value = null;
  browseChildren.value = [];
  selectedNode.value = {
    key: `asset:${node.id}`,
    nodeType: 'ASSET',
    label: node.name,
    assetType: node.type,
    assetNodeId: node.id,
    count: 1,
    sortOrder: 0,
    expandable: false,
  };
  await loadAssetDetail(node.id);
};

const findDirectoryLabel = (id: string | null | undefined): string => {
  if (!id) {
    return '根目录';
  }
  const walk = (nodes: AssetCatalogTreeNode[]): AssetCatalogTreeNode | null => {
    for (const node of nodes) {
      if (node.id === id) {
        return node;
      }
      const found = walk(node.children || []);
      if (found) {
        return found;
      }
    }
    return null;
  };
  return walk(businessTree.value)?.label || '根目录';
};

const openCreateDirectory = (node: AssetCatalogTreeNode | null) => {
  const parentId = node?.nodeType === 'DIRECTORY' ? node.id || null : null;
  directoryForm.id = '';
  directoryForm.name = '';
  directoryForm.parentId = parentId;
  directoryForm.description = '';
  directoryParentLabel.value = parentId ? node?.label || '上级目录' : '根目录';
  directoryDialogVisible.value = true;
};

const openEditDirectory = (node: AssetCatalogTreeNode) => {
  directoryForm.id = node.id || '';
  directoryForm.name = node.label;
  directoryForm.parentId = node.parentId || null;
  directoryForm.description = node.description || '';
  directoryParentLabel.value = findDirectoryLabel(node.parentId);
  directoryDialogVisible.value = true;
};

const submitDirectory = async () => {
  if (!directoryForm.name.trim()) {
    ElMessage.warning('请输入目录名称');
    return;
  }
  directorySaving.value = true;
  try {
    const payload: Partial<AssetCatalogDirectory> = {
      name: directoryForm.name.trim(),
      parentId: directoryForm.parentId,
      description: directoryForm.description || undefined,
    };
    const saved = directoryForm.id ? await service.updateDirectory(directoryForm.id, payload) : await service.createDirectory(payload);
    ElMessage.success(directoryForm.id ? '目录已更新' : '目录已创建');
    directoryDialogVisible.value = false;
    await loadBusinessTree();
    if (selectedDirectory.value?.id === saved.id) {
      const updatedNode = selectedDirectory.value;
      updatedNode.label = saved.name;
      updatedNode.description = saved.description;
      await loadDirectoryMounts(saved.id);
    }
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '保存目录失败'));
  } finally {
    directorySaving.value = false;
  }
};

const deleteDirectory = async (node: AssetCatalogTreeNode) => {
  if (!node.id) {
    return;
  }
  try {
    await ElMessageBox.confirm(`删除目录“${node.label}”？子目录与已挂载资产将移动到上级目录，资产本身不会被删除。`, '删除目录', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    });
  } catch {
    return;
  }
  try {
    await service.deleteDirectory(node.id);
    ElMessage.success('目录已删除');
    if (selectedDirectory.value?.id === node.id) {
      clearSelection();
    }
    await loadBusinessTree();
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '删除目录失败'));
  }
};

const onMountAssets = (node: AssetCatalogTreeNode | null) => {
  const directoryId = node?.nodeType === 'DIRECTORY' ? node.id || null : null;
  const label = node?.nodeType === 'UNCATEGORIZED' ? '未分类' : node?.label || '未分类';
  openMountDialog(directoryId, label);
};

const openMountDialog = (directoryId: string | null, directoryLabel?: string) => {
  mountDirectoryId.value = directoryId;
  mountDirectoryLabel.value = directoryLabel || '未分类';
  mountDialogVisible.value = true;
};

const onMountedAssets = async () => {
  await loadBusinessTree();
  if (selectedDirectory.value && (selectedDirectory.value.id ?? null) === mountDirectoryId.value) {
    await loadDirectoryMounts(mountDirectoryId.value);
  }
};

const unmount = async (mount: AssetCatalogMount | AssetCatalogLocation) => {
  const mountId = 'mountId' in mount ? mount.mountId : mount.id;
  try {
    await ElMessageBox.confirm('移除该挂载？资产本身不会被删除。', '移除挂载', {
      confirmButtonText: '移除',
      cancelButtonText: '取消',
      type: 'warning',
    });
  } catch {
    return;
  }
  try {
    await service.unmount(mountId);
    ElMessage.success('已移除挂载');
    await loadBusinessTree();
    if (selectedDirectory.value) {
      await loadDirectoryMounts(selectedDirectory.value.id ?? null);
    }
    if (selectedAssetDetail.value) {
      await loadAssetDetail(selectedAssetDetail.value.detail.node.id);
    }
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '移除挂载失败'));
  }
};

const unmountFromTreeNode = async (node: AssetCatalogTreeNode) => {
  if (!node.id) {
    return;
  }
  await unmount({
    mountId: node.id,
    directoryId: node.parentId ?? null,
    directoryName: '',
  });
};

const onTreeMove = async (payload: { dragging: AssetCatalogTreeNode; drop: AssetCatalogTreeNode; dropType: string }) => {
  if (!editable.value) {
    return;
  }
  const { dragging, drop, dropType } = payload;
  const targetDirectoryId = dropType === 'inner' ? (drop.nodeType === 'UNCATEGORIZED' ? null : drop.id || null) : drop.parentId || null;

  try {
    if (dragging.nodeType === 'DIRECTORY' && dragging.id) {
      if (dragging.id === targetDirectoryId) {
        return;
      }
      await service.moveDirectory(dragging.id, targetDirectoryId);
    } else if (dragging.nodeType === 'ASSET' && dragging.id) {
      await service.moveMount(dragging.id, targetDirectoryId);
    } else {
      return;
    }
    ElMessage.success('移动成功');
    await loadBusinessTree();
    if (selectedDirectory.value) {
      await loadDirectoryMounts(selectedDirectory.value.id ?? null);
    }
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '移动失败'));
    await loadBusinessTree();
  }
};

const onReorderDirectory = async (payload: { directories: Array<{ id: string; parentId?: string | null; sortOrder: number }> }) => {
  if (!editable.value) {
    return;
  }
  try {
    await Promise.all(
      payload.directories.filter(item => item.id).map(item => service.moveDirectory(item.id, item.parentId ?? null, item.sortOrder)),
    );
    await loadBusinessTree();
    ElMessage.success('目录顺序已更新');
  } catch (error: any) {
    ElMessage.error(errorMessage(error, '调整目录顺序失败'));
    await loadBusinessTree();
  }
};

const onAttributesSaved = (attributes: AssetCatalogAttribute) => {
  if (selectedAssetDetail.value) {
    selectedAssetDetail.value = {
      ...selectedAssetDetail.value,
      attributes,
    };
  }
};

watch(view, async (value, previous) => {
  if (value === previous) {
    return;
  }
  clearSelection();
  if (value === 'business' && !businessTreeLoaded.value && !treeLoading.value) {
    await loadBusinessTree();
  }
});

onMounted(async () => {
  await loadMeta();
});
</script>

<style scoped>
.asset-catalog-container {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  box-sizing: border-box;
}

.asset-catalog-page-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.asset-catalog-title-group {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.asset-catalog-title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
}

.asset-catalog-subtitle {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.asset-catalog-header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.asset-catalog-layout {
  display: flex;
  flex: 1;
  min-height: 0;
  border: 1px solid var(--el-border-color-light);
  border-radius: 10px;
  overflow: hidden;
  background: var(--el-bg-color);
}

.asset-catalog-tree-panel {
  width: 280px;
  min-width: 260px;
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
  border-right: 1px solid var(--el-border-color-lighter);
  background: var(--el-fill-color-lighter);
}

.asset-catalog-main-panel {
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow: auto;
  padding: 14px 16px 18px;
  background: var(--el-bg-color);
}

.asset-catalog-view-tabs {
  padding: 2px 12px 0;
}

.asset-catalog-view-tabs :deep(.el-tabs__header) {
  margin: 0;
}

.asset-catalog-view-tabs :deep(.el-tabs__content) {
  display: none;
}

.asset-catalog-panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 12px 14px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.asset-catalog-panel-heading {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
}

.asset-catalog-panel-title {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 14px;
  font-weight: 600;
  white-space: nowrap;
}

.asset-catalog-panel-hint {
  color: var(--el-text-color-secondary);
  font-size: 11px;
  white-space: nowrap;
}

.asset-catalog-panel-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.asset-catalog-panel-actions :deep(.el-button) {
  margin-left: 0;
}

.asset-catalog-directory-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.asset-catalog-directory-title {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;
}

.asset-catalog-directory-icon {
  margin-top: 3px;
  color: var(--el-color-warning);
  font-size: 20px;
}

.asset-catalog-directory-title h5 {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.asset-catalog-directory-title p {
  margin: 3px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.asset-catalog-directory-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.asset-catalog-directory-descriptions {
  margin: 12px 0;
}

.asset-catalog-table-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 6px 0 10px;
  font-size: 13px;
  font-weight: 600;
}

.asset-catalog-asset-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.asset-catalog-asset-icon {
  color: var(--el-color-success);
  flex-shrink: 0;
}

.asset-catalog-mount-table,
.asset-catalog-browse-table {
  cursor: pointer;
}

.asset-catalog-browse-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  margin-bottom: 12px;
}

.asset-catalog-browse-header h5 {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.asset-catalog-browse-header p {
  margin: 3px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.asset-catalog-empty-state {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 360px;
}

@media (max-width: 960px) {
  .asset-catalog-layout {
    flex-direction: column;
  }

  .asset-catalog-tree-panel {
    width: 100%;
    min-width: 0;
    height: 320px;
    border-right: none;
    border-bottom: 1px solid var(--el-border-color-lighter);
  }
}
</style>
