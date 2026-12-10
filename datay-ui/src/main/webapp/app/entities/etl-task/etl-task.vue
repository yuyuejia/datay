<template>
  <div class="etl-task-container">
    <div class="etl-task-layout">
      <div class="tree-panel">
        <div class="tree-header">
          <h5>{{ pageTitle }}目录</h5>
          <div class="tree-actions">
            <el-button type="primary" plain size="small" @click="showAddDirectoryDialog(null)">
              <font-awesome-icon icon="plus" /> 目录
            </el-button>
          </div>
        </div>
        <div class="tree-body" v-loading="directoryLoading">
          <div class="tree-shortcut" :class="{ active: !selectedDirectoryId }" @click="selectAllTasks">
            <font-awesome-icon icon="list" class="tree-icon" />
            <span>全部任务</span>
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
                  <router-link :to="{ name: createRouteName, query: { directoryId: data.id } }" custom v-slot="{ navigate }">
                    <el-button link type="primary" size="small" title="在该目录下新建任务" @click.stop="navigate">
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
          <el-input v-model="search" class="task-search" placeholder="搜索任务名称或描述" clearable>
            <template #prefix><font-awesome-icon icon="search" /></template>
          </el-input>
          <div class="list-toolbar-actions">
            <el-button class="toolbar-button" @click="handleSyncList" :disabled="isFetching">
              <font-awesome-icon icon="sync" :spin="isFetching"></font-awesome-icon>
              <span>刷新</span>
            </el-button>
            <el-button class="toolbar-button" @click="triggerImport" data-cy="entityImportButton">
              <font-awesome-icon icon="file-import"></font-awesome-icon>
              <span>导入任务</span>
            </el-button>
            <input ref="fileInput" type="file" accept=".json,application/json" style="display: none" @change="onFileSelected" />
            <router-link :to="createRouteLocation" custom v-slot="{ navigate }">
              <el-button
                type="primary"
                @click="navigate"
                id="jh-create-entity"
                data-cy="entityCreateButton"
                class="jh-create-entity create-etl-task"
              >
                <font-awesome-icon icon="plus"></font-awesome-icon>
                <span>{{ createButtonText }}</span>
              </el-button>
            </router-link>
          </div>
        </div>
        <div class="list-body" v-loading="isFetching">
          <div v-if="!isFetching && eTLTasks && eTLTasks.length === 0" class="task-empty">
            <el-empty :description="search ? '没有找到匹配的任务' : '暂无' + pageTitle" :image-size="72" />
          </div>
          <div v-if="eTLTasks && eTLTasks.length > 0" class="list-page-scroll">
            <el-table
              :data="eTLTasks"
              style="width: 100%"
              :default-sort="{ prop: 'updateTime', order: 'descending' }"
              @sort-change="handleSortChange"
            >
              <el-table-column
                prop="taskName"
                label="任务名称"
                sortable="custom"
                width="240"
                show-overflow-tooltip
                class-name="task-name-cell"
              />
              <el-table-column
                prop="taskDesc"
                label="任务描述"
                sortable="custom"
                min-width="190"
                show-overflow-tooltip
                class-name="task-desc-cell"
              />
              <el-table-column v-if="!isRealtimeTask" prop="cron" label="Cron" sortable="custom" width="110" class-name="task-cron-cell" />
              <el-table-column prop="status" label="状态" :sortable="isRealtimeTask ? false : 'custom'" width="102">
                <template #default="scope">
                  <span :class="rowStatusClass(scope.row)">{{ rowStatus(scope.row) }}</span>
                </template>
              </el-table-column>
              <el-table-column v-if="!isRealtimeTask && showPriority" prop="priority" label="优先级" sortable="custom" width="92">
                <template #default="scope">
                  <el-tag
                    size="small"
                    effect="plain"
                    :type="scope.row.priority === 3 ? 'danger' : scope.row.priority === 1 ? 'info' : 'primary'"
                  >
                    {{ scope.row.priority === 3 ? '高' : scope.row.priority === 1 ? '低' : '中' }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column
                v-if="showUpdateTime"
                prop="updateTime"
                label="更新时间"
                sortable="custom"
                width="155"
                class-name="task-time-cell"
              >
                <template #default="scope">
                  {{ formatDateShort(scope.row.updateTime) || '' }}
                </template>
              </el-table-column>
              <el-table-column label="操作" fixed="right" width="210">
                <template #default="scope">
                  <div class="btn-group">
                    <router-link :to="{ name: editRouteName, params: { eTLTaskId: scope.row.id } }" custom v-slot="{ navigate }">
                      <el-button link type="primary" size="small" @click="navigate" class="edit" data-cy="entityEditButton">
                        编辑
                      </el-button>
                    </router-link>
                    <el-button
                      v-if="canRunTask(scope.row)"
                      link
                      type="success"
                      size="small"
                      @click="runETLTask(scope.row)"
                      class="run"
                      data-cy="entityRunButton"
                    >
                      {{ isRealtimeTask ? '启动' : '立即执行' }}
                    </el-button>
                    <el-button
                      v-if="canTerminateTask(scope.row)"
                      link
                      type="danger"
                      size="small"
                      :loading="terminatingTaskId === scope.row.id"
                      :disabled="!!terminatingTaskId && terminatingTaskId !== scope.row.id"
                      @click="terminateETLTask(scope.row)"
                      class="terminate"
                      data-cy="entityTerminateButton"
                    >
                      终止
                    </el-button>
                    <el-button
                      v-if="isRealtimeTask"
                      link
                      type="primary"
                      size="small"
                      @click="handleRowCommand('logs', scope.row)"
                      class="logs"
                      data-cy="entityLogButton"
                    >
                      日志
                    </el-button>
                    <el-button
                      type="warning"
                      link
                      size="small"
                      v-if="!isRealtimeTask && scope.row.status === 'OFFLINE'"
                      @click="onlineETLTask(scope.row)"
                      class="online"
                      data-cy="entityOnlineButton"
                    >
                      上线
                    </el-button>
                    <el-button
                      link
                      size="small"
                      v-if="scope.row.status != 'OFFLINE'"
                      @click="offlineETLTask(scope.row)"
                      class="offline"
                      data-cy="entityOfflineButton"
                    >
                      下线
                    </el-button>
                    <el-dropdown trigger="click" @command="command => handleRowCommand(command, scope.row)">
                      <el-button link size="small" class="more" data-cy="entityMoreButton">
                        更多
                        <font-awesome-icon icon="ellipsis-vertical"></font-awesome-icon>
                      </el-button>
                      <template #dropdown>
                        <el-dropdown-menu>
                          <el-dropdown-item v-if="!isRealtimeTask" command="logs" data-cy="entityLogButton">日志</el-dropdown-item>
                          <el-dropdown-item command="state" data-cy="entityStateButton">状态</el-dropdown-item>
                          <el-dropdown-item command="move" data-cy="entityMoveDirectoryButton">移动到目录</el-dropdown-item>
                          <el-dropdown-item command="export" data-cy="entityExportButton">导出</el-dropdown-item>
                          <el-dropdown-item command="delete" divided data-cy="entityDeleteButton">删除</el-dropdown-item>
                        </el-dropdown-menu>
                      </template>
                    </el-dropdown>
                  </div>
                </template>
              </el-table-column>
            </el-table>
          </div>
          <div v-show="eTLTasks && eTLTasks.length > 0">
            <div class="list-pagination">
              <jhi-item-count :page="page" :total="queryCount" :items-per-page="itemsPerPage"></jhi-item-count>
              <el-pagination
                class="task-pagination"
                background
                layout="sizes, prev, pager, next, jumper"
                :total="totalItems"
                :page-sizes="[10, 20, 50, 100]"
                :pager-count="7"
                v-model:current-page="page"
                v-model:page-size="itemsPerPage"
              />
            </div>
          </div>
        </div>
      </div>
    </div>
    <app-modal ref="removeEntity" id="removeEntity">
      <template #modal-title>
        <span data-cy="eTLTaskDeleteDialogHeading">确认删除</span>
      </template>
      <div class="modal-body">
        <p>确定要删除 ETL 任务 {{ removeId }} 吗？</p>
      </div>
      <template #modal-footer>
        <div>
          <el-button @click="closeDialog()">取消</el-button>
          <el-button type="primary" data-cy="entityConfirmDeleteButton" @click="removeETLTask()">删除</el-button>
        </div>
      </template>
    </app-modal>
    <TaskOnlineModal
      ref="onlineModal"
      title="上线任务"
      :task-name="onlineTask?.taskName"
      :job-id="onlineTask?.jobId || ''"
      :cron="onlineTask?.cron || ''"
      :retry-count="onlineTask?.retryCount ?? 0"
      :timeout-seconds="onlineTask?.timeoutSeconds ?? 0"
      :priority="onlineTask?.priority ?? 2"
      :loading="isOnlineSubmitting"
      @confirm="confirmOnline"
    />
    <app-modal ref="instancesModal" id="instancesModal" size="xl" scrollable>
      <template #modal-title>
        <span>任务执行实例 - {{ currentTask?.taskName }}</span>
      </template>
      <div class="modal-body">
        <div v-if="isInstancesLoading" class="text-center">
          <font-awesome-icon icon="spinner" spin></font-awesome-icon>
          <span>正在加载实例列表...</span>
        </div>
        <div v-else-if="taskInstances.length === 0" class="text-center text-muted">暂无执行实例</div>
        <el-table v-else :data="taskInstances" style="width: 100%" size="small" max-height="400">
          <el-table-column prop="jobName" label="实例名称" min-width="200" show-overflow-tooltip></el-table-column>
          <el-table-column prop="parentJobName" label="父任务" min-width="180" show-overflow-tooltip>
            <template #default="scope">
              {{ scope.row.parentJobName || '-' }}
            </template>
          </el-table-column>
          <el-table-column prop="status" label="状态" width="100">
            <template #default="scope">
              <span :class="'status-badge status-' + (scope.row.status?.toLowerCase() || '')">
                {{ scope.row.status }}
              </span>
            </template>
          </el-table-column>
          <el-table-column prop="startTime" label="开始时间" width="160">
            <template #default="scope">
              {{ formatDateTime(scope.row.startTime) }}
            </template>
          </el-table-column>
          <el-table-column prop="endTime" label="结束时间" width="160">
            <template #default="scope">
              {{ formatDateTime(scope.row.endTime) }}
            </template>
          </el-table-column>
          <el-table-column label="操作" width="100" fixed="right">
            <template #default="scope">
              <el-button
                type="primary"
                size="small"
                @click="prepareViewLog(scope.row)"
                :disabled="scope.row.status === 'RUNNING' || scope.row.status === 'STARTING'"
              >
                日志
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>
      <template #modal-footer>
        <div>
          <el-button @click="closeInstancesModal()">关闭</el-button>
        </div>
      </template>
    </app-modal>
    <app-modal ref="logModal" id="logModal" size="xl" scrollable>
      <template #modal-title>
        <span>{{ isRealtimeLog ? '实时任务日志' : isRunLog ? '本次执行日志' : '任务日志' }} - {{ currentLogInstance?.instanceCode }}</span>
      </template>
      <div class="modal-body">
        <SyncProgressPanel v-if="!isRealtimeLog && syncProgress?.available" :progress="syncProgress" :status="currentLogInstance?.status" />
        <div v-if="isRealtimeLog" class="log-hint">
          最近一次执行实例日志，最多显示最近 {{ logMaxLines }} 行；自动刷新间隔 3 秒，滚动到底部时跟随最新日志。
        </div>
        <div v-if="isRunLog" class="log-hint">
          正在跟踪本次执行日志，最多显示最近 {{ logMaxLines }} 行；自动刷新间隔 3 秒，任务结束后自动停止。
        </div>
        <div v-if="isLogLoading && !logContent" class="text-center">
          <font-awesome-icon icon="spinner" spin></font-awesome-icon>
          <span>正在加载日志...</span>
        </div>
        <pre
          v-show="!isLogLoading || logContent"
          ref="logContentRef"
          class="log-content"
          style="
            max-height: 400px;
            overflow-y: auto;
            background-color: #f8f9fa;
            padding: 10px;
            border-radius: 4px;
            font-size: 12px;
            white-space: pre-wrap;
            word-break: break-all;
          "
          @scroll="handleLogScroll"
          >{{ logContent || logPlaceholder }}</pre
        >
      </div>
      <template #modal-footer>
        <div class="log-footer">
          <el-switch
            v-if="isRealtimeLog || isRunLog"
            v-model="logAutoRefresh"
            active-text="自动刷新"
            @change="handleLogAutoRefreshChange"
          />
          <el-button type="primary" @click="handleLogRefresh" :disabled="isLogLoading">刷新</el-button>
          <el-button @click="closeLogModal()">关闭</el-button>
        </div>
      </template>
    </app-modal>
    <app-modal ref="stateModal" id="stateModal" size="xl" scrollable>
      <template #modal-title>
        <span>任务状态管理 - {{ currentStateTask?.taskName }}</span>
      </template>
      <div class="modal-body">
        <div v-if="isStateLoading" class="text-center py-3">
          <font-awesome-icon icon="spinner" spin></font-awesome-icon>
          <span>正在加载状态...</span>
        </div>
        <template v-else>
          <div v-if="stateGroups.length === 0" class="text-muted mb-2">当前任务暂无状态数据</div>
          <div
            v-for="group in stateGroups"
            :key="group.nodeId"
            class="mb-3"
            style="border: 1px solid #ebeef5; border-radius: 4px; overflow: hidden"
          >
            <div style="padding: 8px 12px; background-color: #f5f7fa; font-weight: 600; word-break: break-all">
              节点：{{ nodeDisplayName(group.nodeId) }}
              <span v-if="nodeDisplayName(group.nodeId) !== group.nodeId" class="text-muted" style="font-weight: normal; font-size: 12px">
                ({{ group.nodeId }})
              </span>
            </div>
            <el-table :data="group.rows" size="small" style="width: 100%">
              <el-table-column label="状态项" min-width="240">
                <template #default="scope">
                  <span style="word-break: break-all">{{ shortKey(scope.row) }}</span>
                </template>
              </el-table-column>
              <el-table-column label="值" min-width="240">
                <template #default="scope">
                  <el-input v-model="scope.row.value" size="small" placeholder="状态值"></el-input>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="90" align="center">
                <template #default="scope">
                  <el-button type="danger" size="small" plain @click="removeStateRow(scope.row)">删除</el-button>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </template>
      </div>
      <template #modal-footer>
        <div>
          <el-button type="danger" plain @click="clearState" :disabled="isStateSaving">清空状态</el-button>
          <el-button type="primary" @click="saveState" :disabled="isStateSaving">保存修改</el-button>
          <el-button @click="closeStateModal()">关闭</el-button>
        </div>
      </template>
    </app-modal>
    <app-modal v-model="importResultVisible" id="importResultModal" size="lg" scrollable>
      <template #modal-title>
        <span>ETL 任务导入结果</span>
      </template>
      <div class="modal-body" v-if="importResult">
        <p>
          任务名称：<strong>{{ importResult.taskName }}</strong>
        </p>
        <p>
          任务编码：<strong>{{ importResult.taskCode }}</strong>
          <span v-if="importResult.renamed" class="text-warning">（因冲突已自动重命名）</span>
        </p>
        <div v-if="importUnmatchedRefs(importResult).length">
          <p class="text-danger">以下引用的数据源 / 模型未在当前租户找到，已保留原值，需要手动修复：</p>
          <ul>
            <li v-for="(name, idx) in importUnmatchedRefs(importResult)" :key="idx">{{ name }}</li>
          </ul>
        </div>
        <div v-if="importResult.warnings && importResult.warnings.length">
          <p>提示：</p>
          <ul>
            <li v-for="(w, idx) in importResult.warnings" :key="idx">{{ w }}</li>
          </ul>
        </div>
        <p class="text-muted" style="margin-top: 12px">任务已离线导入，可在列表中编辑或上线。</p>
      </div>
      <template #modal-footer>
        <div>
          <el-button type="primary" @click="closeImportResult">关闭</el-button>
        </div>
      </template>
    </app-modal>
    <app-modal v-model="directoryDialogVisible" :title="directoryDialogTitle" size="md">
      <div class="modal-body">
        <el-form name="directoryForm" label-position="top" @submit.prevent="saveDirectory">
          <el-form-item label="目录名称">
            <el-input v-model="directoryForm.name" placeholder="请输入目录名称" />
          </el-form-item>
          <el-form-item label="排序">
            <el-input-number v-model="directoryForm.sortOrder" :min="0" :max="9999" :controls="false" />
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
          任务：<strong>{{ moveTask?.taskName }}</strong>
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
        <p class="text-muted mb-0">清空选择后，任务将移动到「未分类」。</p>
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

<script lang="ts" src="./etl-task.component.ts"></script>

<style scoped>
.list-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  padding-bottom: 12px;
}

.list-toolbar-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: wrap;
}

.list-body {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-height: 0;
}

.task-search {
  width: 260px;
}

.list-toolbar :deep(.el-input__wrapper),
.list-toolbar :deep(.el-button) {
  height: 36px;
  border-radius: 4px;
}

.list-toolbar :deep(.el-input__wrapper) {
  padding: 0 12px;
}

.list-toolbar :deep(.el-input__prefix) {
  color: var(--el-text-color-placeholder);
}

.list-toolbar :deep(.el-button) {
  padding: 0 12px;
}

.etl-task-container {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  min-height: 0;
}

.etl-task-layout {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
}

.tree-panel {
  width: 260px;
  min-width: 230px;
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
  gap: 7px;
  height: 32px;
  padding: 0 10px;
  margin-bottom: 2px;
  border-radius: 4px;
  font-size: 13.5px;
  color: var(--el-text-color-regular);
  cursor: pointer;
  transition:
    background 0.18s ease,
    color 0.18s ease;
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
  font-size: 13.5px;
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

:deep(.el-tree-node.is-current > .el-tree-node__content) {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

:deep(.el-tree-node.is-current > .el-tree-node__content .folder-icon) {
  color: var(--el-color-primary);
}

:deep(.el-tree-node__content) {
  height: 32px;
  border-radius: 4px;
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
  padding-left: 16px;
  background: var(--el-bg-color);
}

.task-empty {
  display: flex;
  flex: 1;
  align-items: center;
  justify-content: center;
  min-height: 280px;
}

.list-panel :deep(.el-table) {
  --el-table-header-bg-color: var(--el-fill-color-light);
  --el-table-row-hover-bg-color: var(--el-fill-color-lighter);
  font-size: 13px;
}

.list-panel :deep(.el-table th.el-table__cell) {
  height: 40px;
  padding: 0;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-secondary);
  font-size: 12.5px;
  font-weight: 600;
}

.list-panel :deep(.el-table th .cell) {
  white-space: nowrap;
}

.list-panel :deep(.el-table td.el-table__cell) {
  padding: 8px 0;
  border-bottom-color: var(--el-border-color-lighter);
}

.list-panel :deep(.task-name-cell) {
  color: var(--el-text-color-primary);
  font-weight: 500;
}

.list-panel :deep(.task-desc-cell),
.list-panel :deep(.task-time-cell) {
  color: var(--el-text-color-secondary);
  font-size: 12.5px;
}

.list-panel :deep(.task-cron-cell) {
  color: var(--el-text-color-secondary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
}

.list-panel :deep(.task-cron-cell .cell) {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.list-panel :deep(.el-table__fixed-right) {
  box-shadow: -8px 0 16px rgba(15, 23, 42, 0.06);
}

.status-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 1px 7px;
  border-radius: 2px;
  font-size: 11.5px;
  font-weight: 500;
  line-height: 18px;
  white-space: nowrap;
  background: var(--el-fill-color);
  color: var(--el-text-color-regular);
}

.status-badge::before {
  content: '';
  display: inline-block;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.status-online,
.status-successful {
  background: var(--el-color-success-light-9);
  color: var(--el-color-success);
}

.status-running,
.status-appending,
.status-starting {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.status-waiting,
.status-interrupted {
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning);
}

.status-failed,
.status-timeout {
  background: var(--el-color-danger-light-9);
  color: var(--el-color-danger);
}

.status-offline {
  background: var(--el-fill-color);
  color: var(--el-text-color-secondary);
}

.btn-group {
  display: flex;
  align-items: center;
  gap: 5px;
  white-space: nowrap;
}

.btn-group :deep(.el-button) {
  margin-left: 0;
}

.btn-group :deep(.el-button.is-link) {
  height: 26px;
  padding: 0 2px;
  font-size: 13px;
}

.btn-group :deep(.edit) {
  font-weight: 600;
}

.btn-group :deep(.more) {
  color: var(--el-text-color-secondary);
}

.list-pagination {
  margin-top: 0;
  padding: 12px 0 2px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.online-modal-body p {
  margin-bottom: 12px;
}

.online-current-cron code {
  padding: 2px 6px;
  border-radius: 4px;
  background: var(--el-fill-color-light);
  color: var(--el-color-primary);
}

.online-cron-field {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 12px;
}

.online-cron-label {
  font-size: 13px;
  color: var(--el-text-color-regular);
}

.online-policy-row {
  display: flex;
  flex-wrap: wrap;
  gap: 24px;
  margin-top: 16px;
}

.online-policy-field {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 200px;
}

.online-policy-tip {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.online-cron-tip {
  margin-top: 12px;
  margin-bottom: 0;
}

.log-hint {
  margin-bottom: 8px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.log-footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
}

@media (max-width: 1200px) {
  .task-search {
    width: 220px;
  }
}

@media (max-width: 900px) {
  .etl-task-layout {
    flex-direction: column;
  }

  .tree-panel {
    width: 100%;
    min-width: 0;
    max-height: 220px;
    border-right: 0;
    border-bottom: 1px solid var(--el-border-color-lighter);
  }

  .list-panel {
    padding-top: 12px;
    padding-left: 0;
  }

  .list-toolbar {
    align-items: flex-start;
  }

  .list-toolbar-actions {
    width: 100%;
    justify-content: flex-start;
  }

  .task-search {
    flex: 1 1 220px;
    width: auto;
  }
}

@media (max-width: 600px) {
  .list-pagination {
    justify-content: space-between;
    gap: 8px;
  }

  .list-pagination :deep(.el-pagination__sizes),
  .list-pagination :deep(.el-pagination__jump) {
    display: none;
  }
}

@media (max-width: 480px) {
  .list-pagination :deep(.jhi-item-count) {
    display: none;
  }

  .list-pagination {
    justify-content: flex-end;
  }
}
</style>
