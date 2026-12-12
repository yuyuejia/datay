<template>
  <div class="quality-report-view" v-loading="isLoading">
    <div class="report-header">
      <div class="report-header-main">
        <div class="report-title-row">
          <div class="report-title-main">
            <el-button link type="primary" class="report-back-button" @click="back">
              <font-awesome-icon icon="arrow-left" />
              <span>返回列表</span>
            </el-button>
            <h3>{{ report?.reportName || '质量报告' }}</h3>
          </div>
          <el-tag v-if="activeInstance?.overallStatus" :type="overallTagType(activeInstance.overallStatus)" effect="dark">
            {{ overallText(activeInstance.overallStatus) }}
          </el-tag>
          <el-tag v-if="report && report.enabled === false" type="info" effect="plain">已停用</el-tag>
        </div>
        <p class="report-desc">{{ report?.reportDesc || '暂无描述' }}</p>
        <div v-if="activeInstance" class="report-meta">
          <span
            ><span class="meta-label">统计窗口</span>{{ formatDate(activeInstance.periodStart) }} ~
            {{ formatDate(activeInstance.periodEnd) }}</span
          >
          <span><span class="meta-label">生成时间</span>{{ formatDate(activeInstance.generatedTime) }}</span>
          <span><span class="meta-label">快照编码</span>{{ activeInstance.instanceCode || activeInstance.id }}</span>
        </div>
      </div>
      <div class="report-header-actions">
        <el-select
          v-if="instances.length"
          v-model="activeInstanceId"
          placeholder="选择历史快照"
          style="width: 240px"
          @change="onInstanceChange"
        >
          <el-option v-for="item in instances" :key="item.id" :value="item.id!" :label="instanceLabel(item)" />
        </el-select>
        <el-button type="primary" :loading="isGenerating" @click="generateReport">立即生成</el-button>
        <el-button :disabled="!activeInstance?.id" @click="exportReport">导出 CSV</el-button>
        <el-button type="info" plain @click="goEdit">编辑报告</el-button>
      </div>
    </div>

    <template v-if="activeInstance">
      <div v-if="contentConfig.showSummary" class="summary-grid">
        <div class="summary-card">
          <div class="summary-label">任务总数</div>
          <div class="summary-value">{{ summary.totalTasks ?? 0 }}</div>
        </div>
        <div class="summary-card">
          <div class="summary-label">已执行</div>
          <div class="summary-value">{{ summary.executedTasks ?? 0 }}</div>
        </div>
        <div class="summary-card summary-card-success">
          <div class="summary-label">通过</div>
          <div class="summary-value">{{ summary.passTasks ?? 0 }}</div>
        </div>
        <div class="summary-card summary-card-warning">
          <div class="summary-label">告警</div>
          <div class="summary-value">{{ summary.warnTasks ?? 0 }}</div>
        </div>
        <div class="summary-card" :class="(summary.failTasks || 0) > 0 ? 'summary-card-danger' : 'summary-card-success'">
          <div class="summary-label">失败</div>
          <div class="summary-value">{{ summary.failTasks ?? 0 }}</div>
        </div>
        <div class="summary-card">
          <div class="summary-label">未执行</div>
          <div class="summary-value">{{ summary.notRunTasks ?? 0 }}</div>
        </div>
        <div class="summary-card">
          <div class="summary-label">规则通过率</div>
          <div class="summary-value">{{ formatRatio(summary.passRate) }}</div>
        </div>
        <div class="summary-card">
          <div class="summary-label">检核行数</div>
          <div class="summary-value">{{ summary.checkedRows ?? 0 }}</div>
        </div>
        <div class="summary-card">
          <div class="summary-label">异常行数</div>
          <div class="summary-value">{{ summary.invalidRows ?? 0 }}</div>
        </div>
      </div>

      <section v-if="contentConfig.showDimensions && hasDimensionData" class="report-section">
        <div class="section-title-row">
          <h4>六维度通过率</h4>
          <span class="section-hint">按规则类型归类；无规则的维度按 0% 展示</span>
        </div>
        <div class="dimension-grid">
          <EChart :option="radarOption" class="dimension-chart" />
          <el-table :data="dimensionRows" size="small" border class="dimension-table">
            <el-table-column prop="label" label="维度" min-width="90" />
            <el-table-column label="规则数" width="80">
              <template #default="{ row }">{{ row.totalRules }}</template>
            </el-table-column>
            <el-table-column label="通过 / 告警 / 失败" width="150">
              <template #default="{ row }">{{ row.passRules }} / {{ row.warnRules }} / {{ row.failRules }}</template>
            </el-table-column>
            <el-table-column label="通过率" width="100">
              <template #default="{ row }">{{ formatRatio(row.passRate) }}</template>
            </el-table-column>
            <el-table-column label="覆盖" width="90">
              <template #default="{ row }">
                <el-tag :type="row.covered ? 'success' : 'info'" size="small" effect="plain">
                  {{ row.covered ? '已覆盖' : '无规则' }}
                </el-tag>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </section>

      <section v-if="contentConfig.showTrend && trendPoints.length" class="report-section">
        <div class="section-title-row">
          <h4>质量趋势</h4>
          <span class="section-hint">按任务最近一次执行日期聚合</span>
        </div>
        <EChart :option="trendOption" class="report-chart" />
      </section>

      <section v-if="contentConfig.showTaskDetail" class="report-section">
        <div class="section-title-row">
          <h4>任务明细</h4>
          <span class="section-hint">共 {{ taskRows.length }} 个任务</span>
        </div>
        <el-table :data="taskRows" style="width: 100%">
          <el-table-column label="任务名称" min-width="200" show-overflow-tooltip>
            <template #default="scope">
              <div class="task-name">{{ scope.row.taskName }}</div>
              <div class="task-sub">{{ tableLabel(scope.row) }}</div>
            </template>
          </el-table-column>
          <el-table-column label="最近执行" width="170">
            <template #default="scope">{{ formatDate(scope.row.startTime) || '-' }}</template>
          </el-table-column>
          <el-table-column label="结果" width="100">
            <template #default="scope">
              <el-tag :type="overallTagType(scope.row.overallStatus)" effect="plain">
                {{ overallText(scope.row.overallStatus) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="规则（通过 / 告警 / 失败）" width="190">
            <template #default="scope">
              {{ scope.row.passRules ?? 0 }} / {{ scope.row.warnRules ?? 0 }} / {{ scope.row.failRules ?? 0 }}
            </template>
          </el-table-column>
          <el-table-column label="检核行数" width="110">
            <template #default="scope">{{ scope.row.checkedRows ?? 0 }}</template>
          </el-table-column>
          <el-table-column label="异常行数" width="110">
            <template #default="scope">{{ scope.row.invalidRows ?? 0 }}</template>
          </el-table-column>
          <el-table-column label="执行次数" width="90">
            <template #default="scope">{{ scope.row.runCount ?? 0 }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110" fixed="right">
            <template #default="scope">
              <el-button link type="primary" :disabled="!scope.row.taskId" @click="openTask(scope.row)">查看任务</el-button>
            </template>
          </el-table-column>
        </el-table>
      </section>

      <section v-if="contentConfig.showFailedRules" class="report-section">
        <div class="section-title-row">
          <h4>失败 / 告警规则</h4>
          <span class="section-hint">按失败优先、异常行数倒序排列，最多展示 {{ contentConfig.failedRuleTopN }} 条</span>
        </div>
        <el-table :data="failedRules" style="width: 100%">
          <el-table-column label="任务 / 表" min-width="190" show-overflow-tooltip>
            <template #default="scope">
              <div class="task-name">{{ scope.row.taskName }}</div>
              <div class="task-sub">{{ tableLabel(scope.row) }}</div>
            </template>
          </el-table-column>
          <el-table-column prop="ruleName" label="规则" min-width="160" show-overflow-tooltip />
          <el-table-column prop="columnName" label="字段" width="120" show-overflow-tooltip />
          <el-table-column prop="ruleType" label="类型" width="120" show-overflow-tooltip />
          <el-table-column prop="severity" label="级别" width="80" />
          <el-table-column label="异常行数" width="110">
            <template #default="scope">{{ scope.row.invalidRows ?? 0 }}</template>
          </el-table-column>
          <el-table-column label="异常率" width="110">
            <template #default="scope">{{ formatRatio(scope.row.invalidRatio) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="scope">
              <el-tag :type="overallTagType(scope.row.status)" effect="plain">{{ overallText(scope.row.status) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="message" label="说明" min-width="200" show-overflow-tooltip />
        </el-table>
        <el-empty v-if="!failedRules.length" description="没有失败或告警规则" :image-size="48" />
      </section>
    </template>

    <el-empty v-else description="还没有生成过质量报告">
      <el-button type="primary" :loading="isGenerating" @click="generateReport">立即生成</el-button>
    </el-empty>
  </div>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import EChart from '@/shared/dashboard/EChart.vue';
import DataQualityReportService, {
  type IDataQualityReport,
  type IDataQualityReportInstance,
  type IDataQualityReportRuleRow,
  type IDataQualityReportTaskRow,
} from './data-quality-report.service';

defineOptions({ name: 'DataQualityReportView' });

const route = useRoute();
const router = useRouter();
const service = new DataQualityReportService();

const report = ref<IDataQualityReport | null>(null);
const instances = ref<IDataQualityReportInstance[]>([]);
const activeInstanceId = ref<string | undefined>(undefined);
const activeInstance = ref<IDataQualityReportInstance | null>(null);
const isLoading = ref(false);
const isGenerating = ref(false);

const summary = computed(() => activeInstance.value?.summary || {});
const taskRows = computed<IDataQualityReportTaskRow[]>(() => activeInstance.value?.tasks || []);
const trendPoints = computed(() => activeInstance.value?.trend || []);

const contentConfig = computed(() => ({
  showSummary: report.value?.contentConfig?.showSummary !== false,
  showTrend: report.value?.contentConfig?.showTrend !== false,
  showDimensions: report.value?.contentConfig?.showDimensions !== false,
  showTaskDetail: report.value?.contentConfig?.showTaskDetail !== false,
  showFailedRules: report.value?.contentConfig?.showFailedRules !== false,
  failedRuleTopN: report.value?.contentConfig?.failedRuleTopN || 20,
}));

const DIMENSION_DEFS = [
  { code: 'COMPLETENESS', label: '完整性' },
  { code: 'ACCURACY', label: '准确性' },
  { code: 'CONSISTENCY', label: '一致性' },
  { code: 'TIMELINESS', label: '时效性' },
  { code: 'UNIQUENESS', label: '唯一性' },
  { code: 'VALIDITY', label: '有效性' },
];

const dimensionRows = computed(() => {
  const map = new Map((summary.value.dimensions || []).map(item => [item.dimension, item]));
  return DIMENSION_DEFS.map(def => {
    const item = map.get(def.code);
    return {
      dimension: def.code,
      label: item?.label || def.label,
      totalRules: item?.totalRules ?? 0,
      passRules: item?.passRules ?? 0,
      warnRules: item?.warnRules ?? 0,
      failRules: item?.failRules ?? 0,
      passRate: item?.passRate ?? null,
      covered: item?.covered === true,
    };
  });
});

const hasDimensionData = computed(() => dimensionRows.value.some(item => item.totalRules > 0));

const radarOption = computed(() => {
  const rows = dimensionRows.value;
  return {
    tooltip: { trigger: 'item' },
    radar: {
      indicator: rows.map(row => ({ name: row.label, max: 100 })),
      radius: '62%',
      splitNumber: 4,
      axisName: { color: '#606266', fontSize: 12 },
      splitArea: { areaStyle: { color: ['rgba(64,158,255,0.04)', 'rgba(64,158,255,0.08)'] } },
      splitLine: { lineStyle: { color: 'rgba(64,158,255,0.2)' } },
      axisLine: { lineStyle: { color: 'rgba(64,158,255,0.2)' } },
    },
    series: [
      {
        type: 'radar',
        name: '维度通过率',
        symbolSize: 6,
        data: [
          {
            value: rows.map(row => (row.passRate == null ? 0 : Math.round(row.passRate * 10000) / 100)),
            name: '维度通过率',
            areaStyle: { opacity: 0.25 },
            lineStyle: { width: 2 },
          },
        ],
      },
    ],
  };
});

const failedRules = computed<IDataQualityReportRuleRow[]>(() =>
  (activeInstance.value?.failedRules || []).slice(0, contentConfig.value.failedRuleTopN),
);

const trendOption = computed(() => {
  const points = trendPoints.value;
  return {
    tooltip: { trigger: 'axis' },
    legend: { data: ['任务通过率', '失败规则数'] },
    grid: { left: 52, right: 52, top: 44, bottom: 32 },
    xAxis: { type: 'category', data: points.map(point => point.date) },
    yAxis: [
      {
        type: 'value',
        name: '通过率',
        max: 1,
        axisLabel: { formatter: (value: number) => `${Math.round(value * 100)}%` },
      },
      { type: 'value', name: '失败规则', minInterval: 1 },
    ],
    series: [
      { name: '任务通过率', type: 'line', smooth: true, data: points.map(point => point.passRate || 0) },
      { name: '失败规则数', type: 'bar', yAxisIndex: 1, barMaxWidth: 24, data: points.map(point => point.failedRules || 0) },
    ],
  };
});

const overallText = (status?: string | null) =>
  status === 'PASS'
    ? '通过'
    : status === 'WARN'
      ? '告警'
      : status === 'FAIL'
        ? '不通过'
        : status === 'NOT_RUN'
          ? '未执行'
          : status === 'RUNNING'
            ? '运行中'
            : status === 'UNKNOWN'
              ? '未知'
              : status || '-';

const overallTagType = (status?: string | null) =>
  status === 'PASS' ? 'success' : status === 'WARN' ? 'warning' : status === 'FAIL' ? 'danger' : status === 'NOT_RUN' ? 'info' : 'info';

const formatDate = (value?: string | null): string => {
  if (!value) return '';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '';
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(
    date.getSeconds(),
  )}`;
};

const formatRatio = (value?: number | null) => (value == null ? '-' : `${(value * 100).toFixed(2)}%`);

const tableLabel = (row: { schemaName?: string; tableName?: string }) =>
  `${row.schemaName ? row.schemaName + '.' : ''}${row.tableName || '-'}`;

const instanceLabel = (instance: IDataQualityReportInstance) =>
  `${instance.title || instance.instanceCode || instance.id}${instance.generatedTime ? ' · ' + formatDate(instance.generatedTime) : ''}`;

const loadInstance = async (instanceId: string) => {
  activeInstanceId.value = instanceId;
  activeInstance.value = await service.getInstance(instanceId);
};

const load = async () => {
  const reportId = route.params.id as string;
  isLoading.value = true;
  try {
    const [reportData, instancePage] = await Promise.all([service.find(reportId), service.getInstances(reportId, 0, 50)]);
    report.value = reportData;
    instances.value = instancePage.data || [];
    const queryInstanceId = route.query.instanceId as string | undefined;
    const chosen = (queryInstanceId && instances.value.find(item => item.id === queryInstanceId)?.id) || instances.value[0]?.id;
    if (chosen) {
      await loadInstance(chosen);
    } else {
      activeInstance.value = null;
    }
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.detail || e?.message || '加载质量报告失败');
  } finally {
    isLoading.value = false;
  }
};

const onInstanceChange = async (instanceId: string) => {
  try {
    await loadInstance(instanceId);
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.detail || e?.message || '加载报告快照失败');
  }
};

const generateReport = async () => {
  if (!report.value?.id) return;
  isGenerating.value = true;
  try {
    const instance = await service.generate(report.value.id);
    ElMessage.success('质量报告已生成');
    const page = await service.getInstances(report.value.id, 0, 50);
    instances.value = page.data || [];
    if (instance?.id) {
      await loadInstance(instance.id);
    }
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.detail || e?.message || '生成失败');
  } finally {
    isGenerating.value = false;
  }
};

const exportReport = async () => {
  if (!activeInstance.value?.id) return;
  try {
    await service.downloadInstance(
      activeInstance.value.id,
      `${report.value?.reportName || '质量报告'}-${activeInstance.value.instanceCode || ''}.csv`,
    );
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.detail || e?.message || '导出失败');
  }
};

const openTask = (row: IDataQualityReportTaskRow) => {
  if (row.taskId) {
    router.push({ name: 'DataQualityTaskEdit', params: { id: row.taskId } });
  }
};

const goEdit = () => {
  if (report.value?.id) {
    router.push({ name: 'DataQualityReportEdit', params: { id: report.value.id } });
  }
};

const back = () => {
  router.push({ name: 'DataQualityReport' });
};

let skipFirstActivation = true;

onMounted(load);

/**
 * 详情页会被标签页 keep-alive 缓存；编辑报告后再次进入同一报告路由时，
 * 必须重新拉取报告与快照，避免展示保存前的旧数据。
 */
onActivated(() => {
  if (skipFirstActivation) {
    skipFirstActivation = false;
    return;
  }
  load();
});
</script>

<style scoped>
.quality-report-view {
  padding: 0 4px 24px;
  min-height: 200px;
}

.report-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 18px;
}

.report-header-main {
  min-width: 0;
}

.report-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 0;
}

.report-title-main {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex: 0 1 auto;
}

.report-back-button {
  flex: none;
  white-space: nowrap;
}

.report-title-main h3 {
  margin: 0;
  min-width: 0;
  overflow: hidden;
  font-size: 20px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.report-desc {
  margin: 6px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.report-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 18px;
  margin-top: 10px;
  color: var(--el-text-color-regular);
  font-size: 13px;
}

.meta-label {
  color: var(--el-text-color-secondary);
  margin-right: 6px;
}

.report-header-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
  flex-shrink: 0;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(130px, 1fr));
  gap: 12px;
  margin-bottom: 18px;
}

.summary-card {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  padding: 14px;
  background: var(--el-bg-color);
}

.summary-card-success {
  background: var(--el-color-success-light-9);
}

.summary-card-warning {
  background: var(--el-color-warning-light-9);
}

.summary-card-danger {
  background: var(--el-color-danger-light-9);
}

.summary-label {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  margin-bottom: 8px;
}

.summary-value {
  font-size: 22px;
  font-weight: 600;
}

.report-section {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  padding: 16px;
  margin-bottom: 16px;
  background: var(--el-bg-color);
}

.section-title-row {
  display: flex;
  align-items: baseline;
  gap: 12px;
  margin-bottom: 12px;
}

.section-title-row h4 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
}

.section-hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.report-chart {
  width: 100%;
  height: 300px;
}

.dimension-grid {
  display: grid;
  grid-template-columns: minmax(320px, 1fr) minmax(420px, 1.2fr);
  gap: 16px;
  align-items: center;
}

.dimension-chart {
  width: 100%;
  height: 340px;
}

@media (max-width: 900px) {
  .dimension-grid {
    grid-template-columns: 1fr;
  }
}

.task-name {
  font-weight: 500;
}

.task-sub {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
