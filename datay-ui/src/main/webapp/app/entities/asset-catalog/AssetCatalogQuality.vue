<template>
  <div class="asset-catalog-quality" v-loading="loading">
    <template v-if="!loading">
      <template v-if="tasks.length">
        <div class="asset-catalog-quality-summary">
          <span
            >共 <strong>{{ tasks.length }}</strong> 个关联质量检核任务</span
          >
          <span class="asset-catalog-quality-hint">质量任务按数据源、Schema 和表关联到当前资产</span>
        </div>

        <el-collapse v-model="activeNames" class="asset-catalog-quality-collapse">
          <el-collapse-item v-for="(task, index) in tasks" :key="task.id || index" :name="task.id || `task-${index}`">
            <template #title>
              <div class="asset-catalog-quality-title">
                <span class="asset-catalog-quality-name">{{ task.taskName || '未命名质量任务' }}</span>
                <el-tag size="small" :type="task.status === 'ONLINE' ? 'success' : 'info'" effect="plain">
                  {{ statusText(task.status) }}
                </el-tag>
                <el-tag
                  v-if="task.lastResult?.overallStatus"
                  size="small"
                  :type="overallTagType(task.lastResult.overallStatus)"
                  effect="plain"
                >
                  {{ overallText(task.lastResult.overallStatus) }}
                </el-tag>
                <span class="asset-catalog-quality-time">
                  最近执行：{{ formatDate(task.lastRunTime || task.lastResult?.createTime) || '-' }}
                </span>
              </div>
            </template>

            <el-descriptions :column="2" size="small" border class="asset-catalog-quality-descriptions">
              <el-descriptions-item label="检核对象">
                {{ task.schemaName ? `${task.schemaName}.` : '' }}{{ task.tableName || '-' }}
              </el-descriptions-item>
              <el-descriptions-item label="规则数">{{ task.rules?.length || 0 }}</el-descriptions-item>
              <el-descriptions-item label="调度">{{ task.cron || '未设置' }}</el-descriptions-item>
              <el-descriptions-item label="最近状态">{{ statusText(task.lastStatus) }}</el-descriptions-item>
              <el-descriptions-item label="任务描述" :span="2">{{ task.taskDesc || '-' }}</el-descriptions-item>
            </el-descriptions>

            <div v-if="task.lastResult" class="asset-catalog-quality-stats">
              <div class="asset-catalog-quality-stat">
                <span>规则总数</span>
                <strong>{{ task.lastResult.totalRules ?? '-' }}</strong>
              </div>
              <div class="asset-catalog-quality-stat asset-catalog-quality-stat-pass">
                <span>通过</span>
                <strong>{{ task.lastResult.passRules ?? '-' }}</strong>
              </div>
              <div class="asset-catalog-quality-stat asset-catalog-quality-stat-warn">
                <span>告警</span>
                <strong>{{ task.lastResult.warnRules ?? '-' }}</strong>
              </div>
              <div class="asset-catalog-quality-stat asset-catalog-quality-stat-fail">
                <span>不通过</span>
                <strong>{{ task.lastResult.failRules ?? '-' }}</strong>
              </div>
              <div class="asset-catalog-quality-stat">
                <span>检查行数</span>
                <strong>{{ task.lastResult.checkedRows ?? '-' }}</strong>
              </div>
            </div>

            <el-table
              v-if="task.lastResult?.rules?.length"
              :data="task.lastResult.rules"
              size="small"
              border
              class="asset-catalog-quality-table"
            >
              <el-table-column prop="ruleName" label="规则" min-width="150" show-overflow-tooltip />
              <el-table-column label="字段" width="120" show-overflow-tooltip>
                <template #default="{ row }">{{ row.columnName || '-' }}</template>
              </el-table-column>
              <el-table-column prop="ruleType" label="类型" width="120" show-overflow-tooltip />
              <el-table-column label="状态" width="90" align="center">
                <template #default="{ row }">
                  <el-tag size="small" :type="ruleTagType(row.status)" effect="plain">{{ ruleStatusText(row.status) }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="检查行数" width="100" align="right">
                <template #default="{ row }">{{ row.checkedRows ?? '-' }}</template>
              </el-table-column>
              <el-table-column label="异常行数" width="100" align="right">
                <template #default="{ row }">{{ row.invalidRows ?? '-' }}</template>
              </el-table-column>
              <el-table-column label="异常率" width="100" align="right">
                <template #default="{ row }">{{ formatRatio(row.invalidRatio) }}</template>
              </el-table-column>
              <el-table-column prop="message" label="说明" min-width="160" show-overflow-tooltip />
            </el-table>

            <el-table v-else-if="task.rules?.length" :data="task.rules" size="small" border class="asset-catalog-quality-table">
              <el-table-column prop="ruleName" label="规则" min-width="150" show-overflow-tooltip />
              <el-table-column label="字段" width="120" show-overflow-tooltip>
                <template #default="{ row }">{{ columnText(row) }}</template>
              </el-table-column>
              <el-table-column prop="ruleType" label="类型" width="140" show-overflow-tooltip />
              <el-table-column label="级别" width="90" align="center">
                <template #default="{ row }">{{ row.ruleLevel || '-' }}</template>
              </el-table-column>
              <el-table-column label="严重级别" width="100" align="center">
                <template #default="{ row }">{{ row.severity || '-' }}</template>
              </el-table-column>
              <el-table-column label="阈值" min-width="150" show-overflow-tooltip>
                <template #default="{ row }">{{ thresholdText(row) }}</template>
              </el-table-column>
            </el-table>

            <el-empty v-else description="该质量任务暂无规则" :image-size="48" />

            <div class="asset-catalog-quality-actions">
              <el-button size="small" @click="openTask(task)">
                <font-awesome-icon icon="arrow-right" />
                查看质量任务
              </el-button>
            </div>
          </el-collapse-item>
        </el-collapse>
      </template>

      <el-empty v-else description="暂无关联的数据质量任务" :image-size="64" />
    </template>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';

import type { IDataQualityRuleBinding, IDataQualityTask } from '@/entities/data-quality-task/data-quality-task.service';
import AssetCatalogService from './asset-catalog.service';

const props = defineProps<{
  assetNodeId: string;
}>();

const router = useRouter();
const service = new AssetCatalogService();
const tasks = ref<IDataQualityTask[]>([]);
const loading = ref(false);
const activeNames = ref<string[]>([]);

const STATUS_LABELS: Record<string, string> = {
  ONLINE: '已上线',
  OFFLINE: '未上线',
  APPENDING: '排队中',
  RUNNING: '运行中',
  SUCCESSFUL: '成功',
  FAILED: '失败',
  INTERRUPTED: '已停止',
  TIMEOUT: '超时',
};

const statusText = (status?: string | null) => (status ? (STATUS_LABELS[status] ?? status) : '-');
const overallText = (status?: string | null) =>
  status === 'PASS' ? '通过' : status === 'WARN' ? '告警' : status === 'FAIL' ? '不通过' : '-';
const overallTagType = (status?: string | null) =>
  status === 'PASS' ? 'success' : status === 'WARN' ? 'warning' : status === 'FAIL' ? 'danger' : 'info';
const ruleStatusText = (status?: string | null) =>
  status === 'PASS' ? '通过' : status === 'WARN' ? '告警' : status === 'FAIL' ? '失败' : '-';
const ruleTagType = (status?: string | null) =>
  status === 'PASS' ? 'success' : status === 'WARN' ? 'warning' : status === 'FAIL' ? 'danger' : 'info';

const formatDate = (value?: string | number | null): string => {
  if (!value) {
    return '';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return '';
  }
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(
    date.getSeconds(),
  )}`;
};

const formatRatio = (value?: number | null) => (value == null ? '-' : `${(value * 100).toFixed(2)}%`);

const columnText = (rule: IDataQualityRuleBinding) => rule.column || (rule.columns?.length ? rule.columns.join(', ') : '-');

const thresholdText = (rule: IDataQualityRuleBinding) => {
  const parts: string[] = [];
  if (rule.maxInvalidRows != null) {
    parts.push(`异常行数 ≤ ${rule.maxInvalidRows}`);
  }
  if (rule.maxInvalidRatio != null) {
    parts.push(`异常率 ≤ ${formatRatio(rule.maxInvalidRatio)}`);
  }
  return parts.length ? parts.join('，') : '-';
};

const load = async () => {
  if (!props.assetNodeId) {
    tasks.value = [];
    return;
  }
  loading.value = true;
  try {
    tasks.value = await service.quality(props.assetNodeId);
    activeNames.value = tasks.value.slice(0, 1).map((task, index) => task.id || `task-${index}`);
  } catch (error: any) {
    tasks.value = [];
    ElMessage.error(error?.response?.data?.detail || error?.message || '加载数据质量信息失败');
  } finally {
    loading.value = false;
  }
};

const openTask = (task: IDataQualityTask) => {
  if (task.id) {
    router.push({ name: 'DataQualityTaskEdit', params: { id: task.id } });
  }
};

watch(() => props.assetNodeId, load);
onMounted(load);
</script>

<style scoped>
.asset-catalog-quality {
  min-height: 120px;
}

.asset-catalog-quality-summary {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 10px;
  margin-bottom: 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-lighter);
  font-size: 13px;
}

.asset-catalog-quality-summary strong {
  color: var(--el-color-primary);
}

.asset-catalog-quality-hint {
  margin-left: auto;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.asset-catalog-quality-collapse {
  border-top: none;
}

.asset-catalog-quality-title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex-wrap: wrap;
}

.asset-catalog-quality-name {
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.asset-catalog-quality-time {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  margin-left: auto;
}

.asset-catalog-quality-descriptions {
  margin-top: 8px;
}

.asset-catalog-quality-stats {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 8px;
  margin: 10px 0;
}

.asset-catalog-quality-stat {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-bg-color);
}

.asset-catalog-quality-stat span {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.asset-catalog-quality-stat strong {
  font-size: 18px;
  font-weight: 600;
}

.asset-catalog-quality-stat-pass strong {
  color: var(--el-color-success);
}

.asset-catalog-quality-stat-warn strong {
  color: var(--el-color-warning);
}

.asset-catalog-quality-stat-fail strong {
  color: var(--el-color-danger);
}

.asset-catalog-quality-table {
  margin-top: 6px;
}

.asset-catalog-quality-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 10px;
}

@media (max-width: 900px) {
  .asset-catalog-quality-stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
