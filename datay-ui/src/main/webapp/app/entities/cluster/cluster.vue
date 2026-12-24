<template>
  <div class="cluster-page">
    <div class="page-heading">
      <div>
        <h2 id="cluster-heading">集群管理</h2>
        <p class="page-subtitle">查看 Master 与 Worker 节点状态，节点通过心跳自动注册与刷新。</p>
      </div>
      <div class="heading-actions">
        <span class="auto-refresh-label">自动刷新</span>
        <el-switch v-model="autoRefresh" />
        <el-button :loading="loading" @click="loadOverview(true)">
          <font-awesome-icon icon="sync" />
          <span>刷新</span>
        </el-button>
      </div>
    </div>

    <el-alert v-if="errorMessage" :title="errorMessage" type="warning" show-icon :closable="false" class="cluster-alert" />

    <div class="summary-grid">
      <el-card shadow="never" class="summary-card">
        <div class="summary-label">Master 在线 / 总数</div>
        <div class="summary-value">{{ overview.onlineMasterCount ?? 0 }} / {{ overview.masterCount ?? 0 }}</div>
        <div class="summary-hint">当前 Leader：{{ overview.leaderNodeId || '暂无' }}</div>
      </el-card>
      <el-card shadow="never" class="summary-card">
        <div class="summary-label">Worker 在线 / 总数</div>
        <div class="summary-value">{{ overview.onlineWorkerCount ?? 0 }} / {{ overview.workerCount ?? 0 }}</div>
        <div class="summary-hint">执行节点通过心跳上报负载</div>
      </el-card>
      <el-card shadow="never" class="summary-card">
        <div class="summary-label">部署模式</div>
        <div class="summary-value summary-value--text">{{ deploymentModeLabel }}</div>
        <div class="summary-hint">当前节点：{{ overview.currentNodeId || '-' }}</div>
      </el-card>
      <el-card shadow="never" class="summary-card">
        <div class="summary-label">最后刷新</div>
        <div class="summary-value summary-value--text">{{ lastUpdated ? formatDate(lastUpdated) : '-' }}</div>
        <div class="summary-hint">每 5 秒自动刷新</div>
      </el-card>
    </div>

    <template v-if="hasClusterNodes">
      <el-card shadow="never" class="node-section">
        <template #header>
          <div class="section-header">
            <span>Master 节点</span>
            <el-tag type="info" size="small">{{ masterNodes.length }} 个</el-tag>
          </div>
        </template>
        <el-table
          v-loading="loading"
          :data="masterNodes"
          row-key="nodeId"
          empty-text="暂无 Master 节点"
          max-height="480"
          style="width: 100%"
        >
          <el-table-column label="节点地址" min-width="200">
            <template #default="scope">
              <span class="node-address">{{ scope.row.address || scope.row.nodeId }}</span>
              <el-tag v-if="isCurrentNode(scope.row)" type="primary" size="small" class="ml-2">当前节点</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="90" align="center">
            <template #default="scope">
              <el-tag :type="nodeStatusTagType(scope.row)" size="small">{{ nodeStatusLabel(scope.row) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="主备" width="120" align="center">
            <template #default="scope">
              <el-tag :type="scope.row.leader ? 'success' : 'info'" size="small">
                {{ scope.row.leader ? '主 Master' : '备用 Master' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="运行任务" width="110" align="center">
            <template #default="scope">{{ scope.row.runningTasks }} / {{ scope.row.threadCount }}</template>
          </el-table-column>
          <el-table-column label="启动时间" width="160">
            <template #default="scope">{{ formatDate(scope.row.startedAt) }}</template>
          </el-table-column>
          <el-table-column label="运行时长" width="130">
            <template #default="scope">{{ formatDuration(scope.row.startedAt) }}</template>
          </el-table-column>
          <el-table-column label="最后心跳" width="110">
            <template #default="scope">{{ formatLastHeartbeat(scope.row.lastHeartbeat) }}</template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card shadow="never" class="node-section">
        <template #header>
          <div class="section-header">
            <span>Worker 节点</span>
            <el-tag type="info" size="small">{{ workerNodes.length }} 个</el-tag>
          </div>
        </template>
        <el-table
          v-loading="loading"
          :data="workerNodes"
          row-key="nodeId"
          empty-text="暂无 Worker 节点"
          max-height="480"
          style="width: 100%"
        >
          <el-table-column label="节点地址" min-width="200">
            <template #default="scope">
              <span class="node-address">{{ scope.row.address || scope.row.nodeId }}</span>
              <el-tag v-if="isCurrentNode(scope.row)" type="primary" size="small" class="ml-2">当前节点</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="90" align="center">
            <template #default="scope">
              <el-tag :type="nodeStatusTagType(scope.row)" size="small">{{ nodeStatusLabel(scope.row) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="运行任务" width="110" align="center">
            <template #default="scope">{{ scope.row.runningTasks }} / {{ scope.row.threadCount }}</template>
          </el-table-column>
          <el-table-column label="活跃线程" width="90" align="center">
            <template #default="scope">{{ scope.row.activeThreads }}</template>
          </el-table-column>
          <el-table-column label="队列" width="100" align="center">
            <template #default="scope">{{ scope.row.queueSize }} / {{ scope.row.queueCapacity }}</template>
          </el-table-column>
          <el-table-column label="JVM 内存" width="180">
            <template #default="scope">
              <span>{{ formatMemory(scope.row) }}</span>
              <span class="sub-text">（{{ memoryUsagePercent(scope.row) }}%）</span>
            </template>
          </el-table-column>
          <el-table-column label="系统负载" width="90" align="center">
            <template #default="scope">{{ formatLoad(scope.row.systemLoad) }}</template>
          </el-table-column>
          <el-table-column label="启动时间" width="160">
            <template #default="scope">{{ formatDate(scope.row.startedAt) }}</template>
          </el-table-column>
          <el-table-column label="运行时长" width="130">
            <template #default="scope">{{ formatDuration(scope.row.startedAt) }}</template>
          </el-table-column>
          <el-table-column label="最后心跳" width="110">
            <template #default="scope">{{ formatLastHeartbeat(scope.row.lastHeartbeat) }}</template>
          </el-table-column>
        </el-table>
      </el-card>
    </template>

    <el-card v-if="standaloneNodes.length > 0" shadow="never" class="node-section">
      <template #header>
        <div class="section-header">
          <span>单机节点</span>
          <el-tag type="info" size="small">{{ standaloneNodes.length }} 个</el-tag>
        </div>
      </template>
      <el-table v-loading="loading" :data="standaloneNodes" row-key="nodeId" max-height="480" style="width: 100%">
        <el-table-column label="节点地址" min-width="200">
          <template #default="scope">
            <span class="node-address">{{ scope.row.address || scope.row.nodeId }}</span>
            <el-tag v-if="isCurrentNode(scope.row)" type="primary" size="small" class="ml-2">当前节点</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90" align="center">
          <template #default="scope">
            <el-tag :type="nodeStatusTagType(scope.row)" size="small">{{ nodeStatusLabel(scope.row) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="角色" width="190">
          <template #default="scope">
            <el-tag :type="scope.row.leader ? 'success' : 'info'" size="small">{{ masterRoleLabel(scope.row) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="运行任务" width="110" align="center">
          <template #default="scope">{{ scope.row.runningTasks }} / {{ scope.row.threadCount }}</template>
        </el-table-column>
        <el-table-column label="队列" width="100" align="center">
          <template #default="scope">{{ scope.row.queueSize }} / {{ scope.row.queueCapacity }}</template>
        </el-table-column>
        <el-table-column label="JVM 内存" width="180">
          <template #default="scope">
            <span>{{ formatMemory(scope.row) }}</span>
            <span class="sub-text">（{{ memoryUsagePercent(scope.row) }}%）</span>
          </template>
        </el-table-column>
        <el-table-column label="启动时间" width="160">
          <template #default="scope">{{ formatDate(scope.row.startedAt) }}</template>
        </el-table-column>
        <el-table-column label="运行时长" width="130">
          <template #default="scope">{{ formatDuration(scope.row.startedAt) }}</template>
        </el-table-column>
        <el-table-column label="最后心跳" width="110">
          <template #default="scope">{{ formatLastHeartbeat(scope.row.lastHeartbeat) }}</template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script lang="ts" src="./cluster.component.ts"></script>

<style scoped>
.cluster-page {
  flex: 1 1 auto;
  min-height: 0;
  padding: 16px 20px 24px;
  overflow-y: auto;
}

/* 列表页容器为固定高度，禁止内容被 flex 压缩，超出时由页面滚动 */
.cluster-page > * {
  flex: none;
}

.page-heading {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
}

.page-heading h2 {
  margin: 0 0 6px;
  font-size: 20px;
  font-weight: 600;
}

.page-subtitle {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.heading-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.auto-refresh-label {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.cluster-alert {
  margin-bottom: 16px;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin-bottom: 16px;
}

.summary-card {
  border-radius: 8px;
}

.summary-card :deep(.el-card__body) {
  padding: 16px;
}

.summary-label {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.summary-value {
  margin-top: 8px;
  color: var(--el-text-color-primary);
  font-size: 24px;
  font-weight: 600;
  line-height: 1.3;
}

.summary-value--text {
  font-size: 18px;
}

.summary-hint {
  margin-top: 6px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.node-section {
  margin-bottom: 16px;
  border-radius: 8px;
}

.section-header {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
}

.node-address {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 13px;
}

.sub-text {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.ml-2 {
  margin-left: 6px;
}

@media (max-width: 1200px) {
  .summary-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 768px) {
  .page-heading {
    flex-direction: column;
  }

  .summary-grid {
    grid-template-columns: 1fr;
  }
}
</style>
