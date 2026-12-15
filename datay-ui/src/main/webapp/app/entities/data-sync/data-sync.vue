<template>
  <div>
    <h2 id="page-heading" data-cy="DataSyncHeading" class="d-flex align-items-center justify-content-between flex-nowrap flex-wrap-nowrap">
      <span id="data-sync-heading">数据迁移</span>
      <div class="d-flex align-items-center">
        <el-button type="info" class="mr-2" @click="handleSyncList" :disabled="isFetching">
          <font-awesome-icon icon="sync" :spin="isFetching"></font-awesome-icon> <span>刷新列表</span>
        </el-button>
        <router-link :to="{ name: 'DataSyncCreate' }" custom v-slot="{ navigate }">
          <el-button
            type="primary"
            @click="navigate"
            id="jh-create-entity"
            data-cy="entityCreateButton"
            class="jh-create-entity create-data-sync"
          >
            <font-awesome-icon icon="plus"></font-awesome-icon>
            <span>创建新数据迁移</span>
          </el-button>
        </router-link>
      </div>
    </h2>
    <br />
    <div v-if="!isFetching && dataSyncs && dataSyncs.length === 0" class="d-flex align-items-center justify-content-center py-5">
      <el-empty :description="'暂无数据迁移任务'" :image-size="72" />
    </div>
    <div v-if="dataSyncs && dataSyncs.length > 0" class="list-page-scroll">
      <!-- 使用 el-table 组件，添加高度支持滚动条，绑定排序事件 -->
      <el-table :data="dataSyncs" style="width: 100%" @sort-change="handleSortChange">
        <el-table-column prop="jobName" label="任务名称" sortable="custom" width="150"></el-table-column>
        <el-table-column prop="jobDesc" label="任务描述" sortable="custom" width="150"></el-table-column>
        <el-table-column prop="type" label="类型" sortable="custom" width="140"></el-table-column>
        <el-table-column label="源库" min-width="170" show-overflow-tooltip>
          <template #default="scope">{{ dataSourceLabel(scope.row.source) }}</template>
        </el-table-column>
        <el-table-column label="目标库" min-width="170" show-overflow-tooltip>
          <template #default="scope">{{ dataSourceLabel(scope.row.target) }}</template>
        </el-table-column>
        <el-table-column label="调度" width="150">
          <template #default="scope">
            <div class="schedule-cell">
              <el-tag :type="isScheduled(scope.row) ? 'success' : 'info'" size="small" effect="plain">
                {{ isScheduled(scope.row) ? '已上线' : '未上线' }}
              </el-tag>
              <div class="schedule-cron">{{ scope.row.cron || '未设置 Cron' }}</div>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="createTime" label="创建时间" sortable="custom" width="150">
          <template #default="scope">
            {{ formatDateShort(scope.row.createTime) || '' }}
          </template>
        </el-table-column>
        <el-table-column label="" fixed="right" width="350">
          <template #default="scope">
            <div class="btn-group">
              <el-button
                v-if="isScheduled(scope.row)"
                type="warning"
                size="small"
                @click="offlineDataSync(scope.row)"
                data-cy="entityOfflineButton"
              >
                <span class="d-none d-md-inline">下线</span>
              </el-button>
              <el-button
                v-else
                type="primary"
                plain
                size="small"
                :disabled="scope.row.type === 'SCHEMA_ONLY'"
                @click="openOnlineModal(scope.row)"
                data-cy="entityOnlineButton"
              >
                <span class="d-none d-md-inline">上线</span>
              </el-button>
              <el-button type="success" size="small" @click="executeDataSync(scope.row)" data-cy="entityExecuteButton">
                <span class="d-none d-md-inline">立即执行</span>
              </el-button>
              <el-button type="info" size="small" @click="prepareViewInstances(scope.row)" data-cy="entityLogButton">
                <span class="d-none d-md-inline">日志</span>
              </el-button>
              <router-link :to="{ name: 'DataSyncEdit', params: { dataSyncId: scope.row.id } }" custom v-slot="{ navigate }">
                <el-button type="primary" size="small" @click="navigate" class="edit" data-cy="entityEditButton">
                  <span class="d-none d-md-inline">编辑</span>
                </el-button>
              </router-link>
              <el-button size="small" @click="prepareRemove(scope.row)" type="danger" data-cy="entityDeleteButton">
                <span class="d-none d-md-inline">删除</span>
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </div>
    <TaskOnlineModal
      ref="onlineModal"
      title="上线数据迁移任务"
      :task-name="onlineTask?.jobName"
      :job-id="onlineTask?.jobCode || ''"
      :cron="onlineTask?.cron || ''"
      :loading="isOnlineSubmitting"
      :show-policy="false"
      :show-dependencies="false"
      @confirm="confirmOnline"
    />
    <app-modal ref="removeEntity" id="removeEntity">
      <template #modal-title>
        <span id="datafusionApp.dataSync.delete.question" data-cy="dataSyncDeleteDialogHeading">确认删除</span>
      </template>
      <div class="modal-body">
        <p id="jhi-delete-dataSync-heading">你确定要删除数据迁移 {{ removeId }} 吗？</p>
      </div>
      <template #modal-footer>
        <div>
          <el-button @click="closeDialog()">取消</el-button>
          <el-button type="primary" id="jhi-confirm-delete-dataSync" data-cy="entityConfirmDeleteButton" @click="removeDataSync()">
            删除
          </el-button>
        </div>
      </template>
    </app-modal>
    <app-modal ref="instancesModal" id="instancesModal" size="xl" scrollable>
      <template #modal-title>
        <span>任务执行实例 - {{ currentTask?.jobName }}</span>
      </template>
      <div class="modal-body">
        <div v-if="isInstancesLoading" class="text-center">
          <font-awesome-icon icon="spinner" spin></font-awesome-icon>
          <span>正在加载实例列表...</span>
        </div>
        <div v-else-if="taskInstances.length === 0" class="text-center text-muted">暂无执行实例</div>
        <el-table v-else :data="taskInstances" style="width: 100%" size="small" max-height="400">
          <el-table-column prop="id" label="ID" width="70"></el-table-column>
          <el-table-column prop="instanceCode" label="实例编码" width="180"></el-table-column>
          <el-table-column prop="status" label="状态" width="100">
            <template #default="scope">
              <span :class="'status-badge status-' + (scope.row.status?.toLowerCase() || '')">
                {{ scope.row.status }}
              </span>
            </template>
          </el-table-column>
          <el-table-column prop="jobMessage" label="消息" show-overflow-tooltip></el-table-column>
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
        <span>任务日志 - {{ currentLogInstance?.instanceCode }}</span>
      </template>
      <div class="modal-body">
        <div v-if="isLogLoading" class="text-center">
          <font-awesome-icon icon="spinner" spin></font-awesome-icon>
          <span>正在加载日志...</span>
        </div>
        <pre
          v-else
          class="log-content"
          style="
            max-height: 400px;
            overflow-y: auto;
            background-color: var(--el-fill-color-light);
            padding: 10px;
            border-radius: 4px;
            font-size: 12px;
            white-space: pre-wrap;
            word-break: break-all;
          "
          >{{ logContent || '暂无日志内容' }}</pre
        >
      </div>
      <template #modal-footer>
        <div>
          <el-button type="primary" @click="refreshLog" :disabled="isLogLoading">刷新</el-button>
          <el-button @click="closeLogModal()">关闭</el-button>
        </div>
      </template>
    </app-modal>
    <div v-show="dataSyncs && dataSyncs.length > 0">
      <div class="list-pagination">
        <jhi-item-count :page="page" :total="queryCount" :items-per-page="itemsPerPage"></jhi-item-count>
        <el-pagination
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
</template>

<script lang="ts" src="./data-sync.component.ts"></script>

<style scoped>
.schedule-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.schedule-cron {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
</style>
