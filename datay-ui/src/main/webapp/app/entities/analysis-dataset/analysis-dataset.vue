<template>
  <div class="analysis-dataset-container">
    <div class="analysis-dataset-layout">
      <div class="tree-panel">
        <div class="tree-header">
          <h5>数据集目录</h5>
          <div class="tree-actions">
            <el-button type="primary" plain size="small" @click="showAddDirectoryDialog(null)">
              <font-awesome-icon icon="plus" /> 目录
            </el-button>
          </div>
        </div>
        <div class="tree-body" v-loading="directoryLoading">
          <div class="tree-shortcut" :class="{ active: !selectedDirectoryId }" @click="selectAllDatasets">
            <font-awesome-icon icon="list" class="tree-icon" />
            <span>全部数据集</span>
          </div>
          <el-tree
            ref="directoryTreeRef"
            :data="directoryTree"
            :props="treeProps"
            node-key="id"
            default-expand-all
            highlight-current
            :expand-on-click-node="true"
            @node-click="handleDirectoryClick"
          >
            <template #default="{ node, data }">
              <span class="custom-tree-node">
                <span class="node-main">
                  <font-awesome-icon icon="folder" class="tree-icon folder-icon" />
                  <span class="node-label" :title="node.label">{{ node.label }}</span>
                </span>
                <span class="tree-node-actions">
                  <el-button link type="primary" size="small" title="新增子目录" @click.stop="showAddDirectoryDialog(data.id)">
                    <font-awesome-icon icon="plus" />
                  </el-button>
                  <router-link :to="{ name: 'AnalysisDatasetEdit', query: { directoryId: data.id } }" custom v-slot="{ navigate }">
                    <el-button link type="primary" size="small" title="在该目录下新建数据集" @click.stop="navigate">
                      <font-awesome-icon icon="file-circle-plus" />
                    </el-button>
                  </router-link>
                  <el-button link type="primary" size="small" title="重命名" @click.stop="showEditDirectoryDialog(data.data)">
                    <font-awesome-icon icon="pen" />
                  </el-button>
                  <span class="tree-more-action" @click.stop>
                    <el-dropdown trigger="click" @command="command => handleDirectoryCommand(command, data.data)">
                      <el-button link type="primary" size="small" title="更多操作">
                        <font-awesome-icon icon="ellipsis-vertical" />
                      </el-button>
                      <template #dropdown>
                        <el-dropdown-menu>
                          <el-dropdown-item command="move-up" :disabled="!canMoveDirectory(data.data, -1)">上移</el-dropdown-item>
                          <el-dropdown-item command="move-down" :disabled="!canMoveDirectory(data.data, 1)">下移</el-dropdown-item>
                          <el-dropdown-item command="delete" divided>删除目录</el-dropdown-item>
                        </el-dropdown-menu>
                      </template>
                    </el-dropdown>
                  </span>
                </span>
              </span>
            </template>
          </el-tree>
        </div>
      </div>
      <div class="list-panel">
        <div class="list-toolbar">
          <el-input v-model="search" placeholder="按名称 / 编码 / 描述搜索" clearable>
            <template #prefix><font-awesome-icon icon="search" /></template>
          </el-input>
          <div class="list-toolbar-actions">
            <el-button type="primary" @click="create()">
              <font-awesome-icon icon="plus"></font-awesome-icon>
              新建数据集
            </el-button>
          </div>
        </div>
        <div v-if="!isFetching && datasets.length === 0" class="d-flex align-items-center justify-content-center py-5">
          <el-empty :description="search ? '没有找到匹配的数据集' : '暂无数据集'" :image-size="72" />
        </div>
        <div v-if="datasets.length > 0" class="list-page-scroll">
          <el-table :data="datasets" style="width: 100%" v-loading="isFetching">
            <el-table-column prop="name" label="名称" min-width="160">
              <template #default="scope">
                <div class="dataset-name-cell">
                  <span>{{ scope.row.name }}</span>
                  <el-tag v-if="scope.row.status === 'DISABLED'" type="info" size="small">停用</el-tag>
                </div>
              </template>
            </el-table-column>
            <el-table-column prop="code" label="编码" width="180">
              <template #default="scope">
                <a class="dataset-code" title="点击复制编码" @click="copyCode(scope.row)">{{ scope.row.code }}</a>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="120">
              <template #default="scope">
                <el-tag :type="scope.row.type === 'SQL' ? 'warning' : 'primary'" size="small">
                  {{ typeLabel(scope.row.type) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="description" label="描述" min-width="180" show-overflow-tooltip />
            <el-table-column label="持久化" width="150">
              <template #default="scope">
                <el-tag v-if="scope.row.persistEnabled" :type="persistStatusType(scope.row.persistStatus)" size="small">
                  {{ persistStatusLabel(scope.row.persistStatus) }}
                </el-tag>
                <span v-else class="text-muted">未启用</span>
              </template>
            </el-table-column>
            <el-table-column prop="updateTime" label="更新时间" width="170">
              <template #default="scope">{{
                formatDateShort(scope.row.updateTime) || formatDateShort(scope.row.createTime) || ''
              }}</template>
            </el-table-column>
            <el-table-column label="所属目录" min-width="180" show-overflow-tooltip>
              <template #default="scope">{{ directoryPath(scope.row) }}</template>
            </el-table-column>
            <el-table-column label="操作" fixed="right" width="300">
              <template #default="scope">
                <div class="btn-group">
                  <el-button type="primary" size="small" @click="openPreview(scope.row)">预览</el-button>
                  <el-button type="info" size="small" @click="edit(scope.row)">编辑</el-button>
                  <el-dropdown trigger="click" @command="command => handleRowCommand(command, scope.row)">
                    <el-button type="info" plain size="small">
                      <span>其他</span>
                      <font-awesome-icon icon="ellipsis-vertical"></font-awesome-icon>
                    </el-button>
                    <template #dropdown>
                      <el-dropdown-menu>
                        <el-dropdown-item command="persist">持久化</el-dropdown-item>
                        <el-dropdown-item command="move">移动到目录</el-dropdown-item>
                        <el-dropdown-item command="delete" divided>删除</el-dropdown-item>
                      </el-dropdown-menu>
                    </template>
                  </el-dropdown>
                </div>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </div>
    </div>

    <app-modal ref="removeEntity" id="removeEntity">
      <template #modal-title>
        <span>确认删除</span>
      </template>
      <div class="modal-body">
        <p>确定要删除数据集 {{ removeId }} 吗？被看板引用的数据集无法删除。</p>
      </div>
      <template #modal-footer>
        <div>
          <el-button @click="closeDialog()">取消</el-button>
          <el-button type="primary" @click="remove()">删除</el-button>
        </div>
      </template>
    </app-modal>

    <app-modal v-model="previewVisible" size="lg" :title="`数据预览 · ${previewDataset?.name || ''}`">
      <el-alert v-if="previewError" type="error" :title="previewError" :closable="false" class="mb-2" />
      <div v-loading="previewLoading" class="dataset-preview-table">
        <el-table v-if="previewColumns.length" :data="previewRows" border stripe height="420">
          <el-table-column
            v-for="column in previewColumns"
            :key="column"
            :prop="column"
            :label="previewColumnLabel(column)"
            min-width="130"
            show-overflow-tooltip
          />
        </el-table>
        <el-empty v-else-if="!previewLoading && !previewError" description="查询成功，无数据返回" />
      </div>
      <template #modal-footer>
        <el-button @click="previewVisible = false">关闭</el-button>
      </template>
    </app-modal>

    <app-modal v-model="persistVisible" size="lg" :title="`结果持久化 · ${persistDataset?.name || ''}`">
      <div v-loading="persistLoading">
        <el-form :model="persistForm" label-width="110px" label-position="right">
          <el-form-item label="启用持久化">
            <el-switch v-model="persistForm.persistEnabled" active-text="启用" inactive-text="关闭" @change="onPersistToggle" />
            <span class="dataset-persist-hint">开启后生成「数据集任务」，数据集查询优先读取持久化结果。</span>
          </el-form-item>

          <template v-if="persistForm.persistEnabled">
            <el-form-item label="目标数据源" required>
              <DataSourceSelector
                :datasource-id="persistForm.persistTargetDataSourceId"
                :schema="persistForm.persistTargetSchema"
                @selected="handlePersistDataSourceSelected"
              />
            </el-form-item>
            <el-form-item label="目标表" required>
              <el-input v-model="persistForm.persistTargetTable" placeholder="表名，如 dataset_result" />
              <div class="dataset-persist-cron-tip">写入上方选择的数据源和 Schema</div>
            </el-form-item>
            <el-form-item label="写入模式">
              <el-radio-group v-model="persistForm.persistWriteMode">
                <el-radio-button label="REPLACE">覆盖 REPLACE</el-radio-button>
                <el-radio-button label="APPEND">追加 APPEND</el-radio-button>
              </el-radio-group>
            </el-form-item>
            <el-form-item label="调度 Cron">
              <CronExpressionSelector v-model:value="persistForm.persistCron" />
              <div class="dataset-persist-cron-tip">留空表示仅手动执行，配置后按 Cron 自动刷新结果</div>
            </el-form-item>

            <el-alert
              v-if="persistDefinitionHasParams"
              type="warning"
              :closable="false"
              show-icon
              title="包含 ${param} 占位符的 SQL 数据集暂不支持持久化"
              class="mb-2"
            />
            <el-alert v-if="persistMessage" :type="persistMessageType" :title="persistMessage" :closable="false" show-icon class="mb-2" />

            <div v-if="persistDataset?.persistEnabled" class="dataset-persist-status">
              <div class="dataset-persist-status-row">
                <el-tag :type="persistStatusType(persistDataset.persistStatus)" size="small">
                  {{ persistStatusLabel(persistDataset.persistStatus) }}
                </el-tag>
                <span v-if="persistDataset.persistLastSuccessTime" class="dataset-persist-time">
                  最近成功：{{ formatDateShort(persistDataset.persistLastSuccessTime) }}
                </span>
                <span v-if="persistDataset.persistRowCount != null" class="dataset-persist-time">
                  行数：{{ persistDataset.persistRowCount }}
                </span>
              </div>
              <div class="dataset-persist-status-actions">
                <el-button size="small" :loading="persistLoading" @click="loadPersistStatus">刷新状态</el-button>
                <el-button size="small" :loading="persistLoading" @click="syncPersist">同步任务</el-button>
                <el-button type="primary" size="small" :loading="persistLoading" @click="runPersist">立即执行</el-button>
              </div>
              <el-alert
                v-if="persistDataset.persistLastError"
                type="error"
                :title="`最近失败：${persistDataset.persistLastError}`"
                :closable="false"
                class="mt-2"
              />
            </div>
          </template>
        </el-form>
      </div>
      <template #modal-footer>
        <el-button @click="persistVisible = false">取消</el-button>
        <el-button type="primary" :loading="persistSaving" @click="savePersist">保存配置</el-button>
      </template>
    </app-modal>

    <app-modal v-model="directoryDialogVisible" :title="directoryDialogTitle" size="md">
      <div class="modal-body">
        <el-form name="directoryForm" label-position="top" @submit.prevent="saveDirectory">
          <el-form-item label="目录名称">
            <el-input v-model="directoryForm.name" placeholder="请输入目录名称" />
          </el-form-item>
        </el-form>
      </div>
      <template #modal-footer>
        <div>
          <el-button @click="directoryDialogVisible = false">取消</el-button>
          <el-button type="primary" @click="saveDirectory">确定</el-button>
        </div>
      </template>
    </app-modal>

    <app-modal v-model="moveDialogVisible" title="移动到目录" size="md">
      <div class="modal-body">
        <p>
          数据集：<strong>{{ moveDataset?.name }}</strong>
        </p>
        <el-form label-position="top">
          <el-form-item label="目标目录">
            <el-tree-select
              v-model="moveTargetDirectoryId"
              :data="directoryTree"
              :props="treeProps"
              node-key="id"
              check-strictly
              clearable
              placeholder="不选择表示未分类"
              style="width: 100%"
            />
          </el-form-item>
        </el-form>
        <p class="text-muted mb-0">清空选择后，数据集将移动到「未分类」。</p>
      </div>
      <template #modal-footer>
        <div>
          <el-button @click="closeMoveDialog">取消</el-button>
          <el-button type="primary" @click="confirmMove">确定</el-button>
        </div>
      </template>
    </app-modal>
  </div>
</template>

<script lang="ts" src="./analysis-dataset.component.ts"></script>

<style scoped>
.dataset-name-cell {
  display: flex;
  align-items: center;
  gap: 8px;
}

.dataset-code {
  color: var(--el-color-primary);
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 12px;
  cursor: pointer;
}

.dataset-preview-table {
  min-height: 180px;
}

.dataset-persist-hint {
  margin-left: 8px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.dataset-persist-cron-tip {
  margin-top: 4px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.dataset-persist-status {
  padding: 12px;
  background: var(--el-fill-color-light);
  border-radius: 4px;
}

.dataset-persist-status-row,
.dataset-persist-status-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.dataset-persist-status-actions {
  margin-top: 10px;
}

.dataset-persist-time {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.analysis-dataset-container {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-height: 0;
}

.analysis-dataset-layout {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
}

.tree-panel {
  position: relative;
  width: 280px;
  min-width: 260px;
  border-right: 1px solid var(--el-border-color-lighter);
  display: flex;
  flex-direction: column;
  background: var(--el-fill-color-lighter);
}

.tree-header {
  padding: 12px 14px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.tree-header h5 {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 14px;
  font-weight: 600;
  white-space: nowrap;
}

.tree-actions {
  display: flex;
  gap: 8px;
}

.tree-body {
  flex: 1;
  overflow-y: auto;
  padding: 8px;
}

.tree-shortcut {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  margin-bottom: 4px;
  border-radius: 4px;
  font-size: 14px;
  color: var(--el-text-color-primary);
  cursor: pointer;
}

.tree-shortcut:hover {
  background: var(--el-fill-color-light);
}

.tree-shortcut.active {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.custom-tree-node {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  font-size: 14px;
  padding-right: 8px;
  min-width: 0;
}

.node-main {
  display: flex;
  align-items: center;
  flex: 1;
  min-width: 0;
  overflow: hidden;
}

.node-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tree-icon {
  flex-shrink: 0;
  margin-right: 6px;
}

.folder-icon {
  color: var(--el-text-color-secondary);
}

.tree-node-actions {
  display: none;
  gap: 0;
  align-items: center;
  flex-shrink: 0;
}

.tree-node-actions :deep(.el-button) {
  height: 20px;
  margin-left: 0;
  padding: 0 1px;
}

.tree-node-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.tree-node-actions :deep(a) {
  display: inline-flex;
  margin: 0;
}

.tree-more-action {
  display: inline-flex;
  align-items: center;
  margin: 0;
}

.custom-tree-node:hover .tree-node-actions {
  display: inline-flex;
}

.list-panel {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  min-height: 0;
  padding-left: 12px;
}
</style>
