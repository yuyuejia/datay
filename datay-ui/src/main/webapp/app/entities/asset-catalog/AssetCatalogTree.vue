<template>
  <div class="asset-catalog-tree" v-loading="loading">
    <div class="asset-catalog-tree-search">
      <el-input v-model="keyword" size="small" placeholder="搜索当前树节点" clearable>
        <template #prefix>
          <font-awesome-icon icon="search" />
        </template>
      </el-input>
    </div>

    <div class="asset-catalog-tree-body">
      <el-tree
        ref="treeRef"
        :data="treeDataForView"
        :props="treeProps"
        node-key="key"
        :lazy="view === 'technical'"
        :load="loadTechnicalNode"
        :draggable="view === 'business' && editable"
        :allow-drop="allowDrop"
        :filter-node-method="filterNode"
        :default-expand-all="view === 'business'"
        empty-text=""
        highlight-current
        :expand-on-click-node="false"
        @node-click="handleNodeClick"
        @node-drop="handleNodeDrop"
      >
        <template #default="{ data }">
          <span class="asset-catalog-tree-node" :class="{ 'is-asset': data.nodeType === 'ASSET' }">
            <font-awesome-icon :icon="iconFor(data)" class="asset-catalog-tree-icon" />
            <span class="asset-catalog-tree-label" :title="data.label">{{ data.label }}</span>
            <span v-if="data.count > 0 && data.nodeType !== 'ASSET'" class="asset-catalog-tree-count">{{ data.count }}</span>

            <span v-if="view === 'business' && editable && data.nodeType === 'DIRECTORY'" class="asset-catalog-tree-actions" @click.stop>
              <el-button link type="primary" size="small" title="新建子目录" @click="emit('add-directory', data)">
                <font-awesome-icon icon="plus" />
              </el-button>
              <el-button link type="primary" size="small" title="挂载资产" @click="emit('mount-assets', data)">
                <font-awesome-icon icon="database" />
              </el-button>
              <el-button link type="primary" size="small" title="编辑目录" @click="emit('edit-directory', data)">
                <font-awesome-icon icon="pen" />
              </el-button>
              <span class="asset-catalog-tree-more" @click.stop>
                <el-dropdown trigger="click" @command="command => handleDirectoryCommand(command, data)">
                  <el-button link type="primary" size="small" title="更多操作">
                    <font-awesome-icon icon="ellipsis-vertical" />
                  </el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item command="move-up" :disabled="!canMoveDirectory(data, -1)">上移</el-dropdown-item>
                      <el-dropdown-item command="move-down" :disabled="!canMoveDirectory(data, 1)">下移</el-dropdown-item>
                      <el-dropdown-item command="delete" divided>删除目录</el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </span>
            </span>

            <span
              v-else-if="view === 'business' && editable && data.nodeType === 'UNCATEGORIZED'"
              class="asset-catalog-tree-actions"
              @click.stop
            >
              <el-button link type="primary" size="small" title="新建根目录" @click="emit('add-directory', data)">
                <font-awesome-icon icon="plus" />
              </el-button>
              <el-button link type="primary" size="small" title="挂载资产" @click="emit('mount-assets', data)">
                <font-awesome-icon icon="database" />
              </el-button>
            </span>

            <span v-else-if="view === 'business' && editable && data.nodeType === 'ASSET'" class="asset-catalog-tree-actions" @click.stop>
              <el-button link type="danger" size="small" title="移除挂载" @click="emit('unmount', data)">
                <font-awesome-icon icon="times" />
              </el-button>
            </span>
          </span>
        </template>
      </el-tree>

      <el-empty
        v-if="!loading && view === 'business' && treeData.length === 0"
        description="还没有业务目录，先创建一个目录"
        :image-size="64"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';

import AssetCatalogService from './asset-catalog.service';
import type { AssetCatalogTreeNode } from './asset-catalog.service';

const props = withDefaults(
  defineProps<{
    view: 'technical' | 'business';
    treeData: AssetCatalogTreeNode[];
    loading?: boolean;
    selectedKey?: string;
    editable?: boolean;
  }>(),
  {
    loading: false,
    selectedKey: '',
    editable: false,
  },
);

const emit = defineEmits<{
  select: [node: AssetCatalogTreeNode];
  'add-directory': [node: AssetCatalogTreeNode | null];
  'edit-directory': [node: AssetCatalogTreeNode];
  'delete-directory': [node: AssetCatalogTreeNode];
  'mount-assets': [node: AssetCatalogTreeNode | null];
  unmount: [node: AssetCatalogTreeNode];
  move: [payload: { dragging: AssetCatalogTreeNode; drop: AssetCatalogTreeNode; dropType: string }];
  'reorder-directory': [payload: { directories: Array<{ id: string; parentId?: string | null; sortOrder: number }> }];
}>();

const service = new AssetCatalogService();
const treeRef = ref<any>(null);
const keyword = ref('');

const treeProps = {
  label: 'label',
  children: 'children',
  isLeaf: (data: AssetCatalogTreeNode) => !data.expandable,
};

const treeDataForView = computed(() => (props.view === 'technical' ? [] : props.treeData));

const allDirectories = computed(() => {
  const result: AssetCatalogTreeNode[] = [];
  const walk = (nodes: AssetCatalogTreeNode[]) => {
    for (const node of nodes) {
      if (node.nodeType === 'DIRECTORY') {
        result.push(node);
      }
      if (node.children?.length) {
        walk(node.children);
      }
    }
  };
  walk(props.treeData || []);
  return result;
});

const compareDirectories = (a: AssetCatalogTreeNode, b: AssetCatalogTreeNode) =>
  (a.sortOrder ?? 0) - (b.sortOrder ?? 0) || String(a.label || '').localeCompare(String(b.label || ''), 'zh-Hans-CN');

const siblingDirectories = (directory: AssetCatalogTreeNode) =>
  allDirectories.value
    .filter(item => (item.parentId || '') === (directory.parentId || ''))
    .slice()
    .sort(compareDirectories);

const canMoveDirectory = (directory: AssetCatalogTreeNode, offset: number) => {
  const siblings = siblingDirectories(directory);
  const index = siblings.findIndex(item => item.key === directory.key);
  const targetIndex = index + offset;
  return index >= 0 && targetIndex >= 0 && targetIndex < siblings.length;
};

const reorderDirectory = (directory: AssetCatalogTreeNode, offset: number) => {
  const siblings = siblingDirectories(directory);
  const index = siblings.findIndex(item => item.key === directory.key);
  const targetIndex = index + offset;
  if (index < 0 || targetIndex < 0 || targetIndex >= siblings.length) {
    return;
  }
  [siblings[index], siblings[targetIndex]] = [siblings[targetIndex], siblings[index]];
  emit('reorder-directory', {
    directories: siblings.map((item, order) => ({
      id: item.id!,
      parentId: item.parentId ?? null,
      sortOrder: order,
    })),
  });
};

const handleDirectoryCommand = (command: string, directory: AssetCatalogTreeNode) => {
  if (command === 'move-up') {
    reorderDirectory(directory, -1);
    return;
  }
  if (command === 'move-down') {
    reorderDirectory(directory, 1);
    return;
  }
  if (command === 'delete') {
    emit('delete-directory', directory);
  }
};

watch(keyword, value => {
  treeRef.value?.filter(value);
});

watch(
  () => props.selectedKey,
  key => {
    if (key) {
      treeRef.value?.setCurrentKey(key);
    } else {
      treeRef.value?.setCurrentKey(null);
    }
  },
);

const filterNode = (value: string, data: AssetCatalogTreeNode) => {
  if (!value) {
    return true;
  }
  return (data.label || '').toLowerCase().includes(value.toLowerCase());
};

const handleNodeClick = (data: AssetCatalogTreeNode) => {
  emit('select', data);
};

const loadTechnicalNode = async (node: any, resolve: any) => {
  if (props.view !== 'technical') {
    resolve([]);
    return;
  }
  try {
    if (node.level === 0) {
      resolve(await service.technicalChildren('root'));
      return;
    }
    const data = node.data as AssetCatalogTreeNode;
    if (!data?.expandable) {
      resolve([]);
      return;
    }
    resolve(await service.technicalChildren(data.key));
  } catch {
    resolve([]);
  }
};

const allowDrop = (_draggingNode: any, dropNode: any, type: string) => {
  const target = dropNode?.data as AssetCatalogTreeNode | undefined;
  if (!target) {
    return false;
  }
  if (type === 'inner') {
    return target.nodeType === 'DIRECTORY' || target.nodeType === 'UNCATEGORIZED';
  }
  return target.nodeType !== 'ASSET';
};

const handleNodeDrop = (draggingNode: any, dropNode: any, dropType: string) => {
  emit('move', {
    dragging: draggingNode.data as AssetCatalogTreeNode,
    drop: dropNode.data as AssetCatalogTreeNode,
    dropType,
  });
};

const iconFor = (data?: AssetCatalogTreeNode) => {
  if (!data) {
    return 'list';
  }
  if (data.nodeType === 'DIRECTORY') {
    return 'folder';
  }
  if (data.nodeType === 'UNCATEGORIZED') {
    return 'list';
  }
  if (data.nodeType === 'MODULE') {
    return 'cubes';
  }
  if (data.nodeType === 'CATEGORY') {
    return 'list';
  }
  switch (data.assetType) {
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
      return 'chart-line';
    case 'DATA_API':
      return 'code';
    case 'DASHBOARD':
      return 'chart-line';
    case 'QUALITY_TASK':
      return 'check-circle';
    case 'ETL_TASK':
    case 'DATA_SYNC':
      return 'sync';
    default:
      return 'list';
  }
};
</script>

<style scoped>
.asset-catalog-tree {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

.asset-catalog-tree-search {
  padding: 10px 14px 4px;
  flex-shrink: 0;
}

.asset-catalog-tree-body {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 6px 8px 12px;
}

.asset-catalog-tree :deep(.el-tree-node__content) {
  height: 32px;
  border-radius: 4px;
  font-size: 13.5px;
}

.asset-catalog-tree :deep(.el-tree-node.is-current > .el-tree-node__content) {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.asset-catalog-tree :deep(.el-tree-node.is-current > .el-tree-node__content .asset-catalog-tree-icon) {
  color: var(--el-color-primary);
}

.asset-catalog-tree-node {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 100%;
  min-width: 0;
  padding-right: 4px;
}

.asset-catalog-tree-icon {
  width: 14px;
  flex-shrink: 0;
  color: var(--el-text-color-secondary);
}

.asset-catalog-tree-label {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.asset-catalog-tree-count {
  flex-shrink: 0;
  color: var(--el-text-color-secondary);
  font-size: 11px;
  line-height: 18px;
  text-align: center;
}

.asset-catalog-tree-actions {
  display: none;
  flex-shrink: 0;
  align-items: center;
  gap: 0;
}

.asset-catalog-tree-node:hover .asset-catalog-tree-actions {
  display: inline-flex;
}

.asset-catalog-tree-actions :deep(.el-button) {
  height: 20px;
  margin-left: 0;
  padding: 0 1px;
}

.asset-catalog-tree-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.asset-catalog-tree-more {
  display: inline-flex;
  align-items: center;
}
</style>
