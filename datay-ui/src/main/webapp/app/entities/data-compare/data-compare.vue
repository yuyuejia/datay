<template>
  <div>
    <h2 id="page-heading" class="d-flex align-items-center justify-content-between flex-nowrap flex-wrap-nowrap">
      <span id="data-compare-heading">数据比对</span>
      <div class="d-flex align-items-center">
        <el-input
          v-model="search"
          class="mr-2"
          style="width: 240px"
          placeholder="按任务名称 / 描述搜索"
          clearable
          @keyup.enter="retrieveTasks"
          @clear="retrieveTasks"
        />
        <el-input v-model="instanceQueryId" class="mr-2" style="width: 260px" placeholder="按执行实例 ID 查询结果" clearable />
        <el-button class="mr-2" @click="queryByInstanceId" :disabled="!instanceQueryId.trim()">查询实例</el-button>
        <el-button type="info" class="mr-2" @click="retrieveTasks" :disabled="isFetching">
          <font-awesome-icon icon="sync" :spin="isFetching"></font-awesome-icon>
          <span>刷新</span>
        </el-button>
        <router-link :to="{ name: 'DataCompareCreate' }" custom v-slot="{ navigate }">
          <el-button type="primary" @click="navigate" id="jh-create-entity" data-cy="entityCreateButton">
            <font-awesome-icon icon="plus"></font-awesome-icon>
            <span>创建比对任务</span>
          </el-button>
        </router-link>
      </div>
    </h2>

    <div v-if="!isFetching && tasks.length === 0" class="d-flex align-items-center justify-content-center py-5">
      <el-empty :description="search ? '没有找到匹配的数据比对任务' : '暂无数据比对任务'" :image-size="72" />
    </div>

    <div v-if="tasks.length > 0" class="list-page-scroll">
      <el-table :data="tasks" style="width: 100%">
        <el-table-column prop="taskName" label="任务名称" min-width="200"></el-table-column>
        <el-table-column label="比对配置" min-width="320">
          <template #default="scope">
            <div class="compare-config">
              <div v-for="(table, index) in (scope.row.tables || []).slice(0, 2)" :key="index">
                <span class="config-label">表{{ index + 1 }}</span>
                {{ table.leftTable }} → {{ table.rightTable }}
              </div>
              <div v-if="(scope.row.tables || []).length > 2" class="config-keys">另有 {{ scope.row.tables.length - 2 }} 张表</div>
              <div v-if="!(scope.row.tables || []).length" class="config-keys">未配置比对表</div>
              <div class="config-keys">
                数据源：{{ dataSourceLabel(scope.row.leftDataSourceId) }} → {{ dataSourceLabel(scope.row.rightDataSourceId) }}
                <el-tag v-if="scope.row.compareDetail === false" size="small" type="info" effect="plain">仅记录数</el-tag>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="最近状态" width="120">
          <template #default="scope">
            <span :class="'status-badge status-' + ((scope.row.lastStatus || scope.row.status || '').toLowerCase() || '')">
              {{ statusText(scope.row.lastStatus || scope.row.status) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="差异行数" width="120">
          <template #default="scope">
            <el-tag v-if="scope.row.lastResult?.diffRowCount != null" :type="scope.row.lastResult.diffRowCount > 0 ? 'danger' : 'success'">
              {{ scope.row.lastResult.diffRowCount }}
            </el-tag>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="最近执行" width="170">
          <template #default="scope">{{ formatDate(scope.row.lastRunTime || scope.row.lastResult?.createTime) || '-' }}</template>
        </el-table-column>
        <el-table-column label="调度" width="140">
          <template #default="scope">
            <div class="schedule-cell">
              <el-tag :type="isScheduled(scope.row) ? 'success' : 'info'" size="small" effect="plain">
                {{ isScheduled(scope.row) ? '已上线' : '未上线' }}
              </el-tag>
              <div class="schedule-cron">{{ scope.row.cron || '未设置 Cron' }}</div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" fixed="right" width="360">
          <template #default="scope">
            <el-button type="primary" size="small" @click="goEdit(scope.row)">编辑</el-button>
            <el-button
              type="success"
              size="small"
              :loading="executingId === scope.row.id"
              :disabled="isTaskRunning(scope.row)"
              @click="executeTask(scope.row)"
            >
              立即执行
            </el-button>
            <el-button
              v-if="isScheduled(scope.row)"
              type="warning"
              size="small"
              :loading="schedulingId === scope.row.id"
              @click="offlineTask(scope.row)"
            >
              下线
            </el-button>
            <el-button v-else type="primary" plain size="small" @click="openSchedule(scope.row)">上线</el-button>
            <el-button type="info" plain size="small" @click="openResults(scope.row)">结果</el-button>
            <el-button type="danger" plain size="small" @click="deleteTask(scope.row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <div v-if="total > size" class="d-flex justify-content-end mt-3">
      <el-pagination
        background
        layout="total, sizes, prev, pager, next"
        :total="total"
        :page-size="size"
        :current-page="page"
        :page-sizes="[10, 20, 50, 100]"
        @current-change="handlePageChange"
        @size-change="handleSizeChange"
      />
    </div>

    <TaskOnlineModal
      ref="scheduleModal"
      title="上线比对任务"
      :task-name="scheduleTask?.taskName"
      :job-id="scheduleTask?.jobId || ''"
      :cron="scheduleTask?.cron || ''"
      :loading="isScheduleSubmitting"
      :show-policy="false"
      :show-dependencies="false"
      @confirm="confirmOnline"
    />
  </div>
</template>

<script lang="ts" src="./data-compare.component.ts"></script>

<style scoped>
.compare-config {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 13px;
}
.config-label {
  display: inline-block;
  width: 20px;
  color: var(--el-text-color-secondary);
}
.config-keys {
  color: var(--el-text-color-secondary);
}
.schedule-cell {
  line-height: 1.5;
}
.schedule-cron {
  margin-top: 4px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  word-break: break-all;
}
</style>
