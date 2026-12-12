<template>
  <div class="quality-report-update-container">
    <div class="page-header">
      <div class="page-title">
        <h3>{{ isEdit ? '编辑质量报告' : '新建质量报告' }}</h3>
        <p class="page-subtitle">选择质量任务并配置统计窗口，生成可回看的质量报告快照</p>
      </div>
      <div class="page-actions">
        <el-button @click="cancel">取消</el-button>
        <el-button type="primary" :loading="isSaving" :disabled="!formReady || isSaving" @click="save">保存</el-button>
      </div>
    </div>

    <el-form v-if="formReady" :model="form" label-width="110px" class="quality-report-form" @submit.prevent>
      <section class="form-section">
        <div class="section-header">
          <h4 class="section-title">基本信息</h4>
          <p class="section-hint">报告名称和描述用于标识这份质量报告</p>
        </div>
        <el-row :gutter="20">
          <el-col :xs="24" :md="12">
            <el-form-item label="报告名称" required>
              <el-input v-model="form.reportName" maxlength="255" placeholder="请输入报告名称" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="12">
            <el-form-item label="是否启用">
              <el-switch v-model="form.enabled" />
              <span class="form-tip">停用后仅保留历史快照，仍可查看</span>
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="报告描述">
          <el-input v-model="form.reportDesc" type="textarea" :rows="2" maxlength="2000" placeholder="请输入报告描述" />
        </el-form-item>
      </section>

      <section class="form-section">
        <div class="section-header">
          <h4 class="section-title">报告范围</h4>
          <p class="section-hint">
            选择一个或多个质量检核任务，单个报告最多 200 个
            <span v-if="form.taskIds.length" class="selected-count">已选 {{ form.taskIds.length }} 个</span>
          </p>
        </div>
        <div class="selected-task-toolbar">
          <el-button type="primary" plain @click="openTaskDialog">
            <font-awesome-icon icon="plus"></font-awesome-icon>
            <span>添加质检任务</span>
          </el-button>
          <span class="form-tip">已选 {{ selectedTasks.length }} 个任务</span>
        </div>
        <el-table :data="selectedTasks" height="320" style="width: 100%">
          <el-table-column prop="taskName" label="任务名称" min-width="200" show-overflow-tooltip />
          <el-table-column label="数据库" min-width="160" show-overflow-tooltip>
            <template #default="{ row }">{{ dataSourceLabel(row.dataSourceId) }}</template>
          </el-table-column>
          <el-table-column label="表" min-width="180" show-overflow-tooltip>
            <template #default="{ row }">{{ taskTableLabel(row) }}</template>
          </el-table-column>
          <el-table-column label="规则数" width="90">
            <template #default="{ row }">{{ row.rules?.length || 0 }}</template>
          </el-table-column>
          <el-table-column label="最近状态" width="110">
            <template #default="{ row }">
              <el-tag size="small" :type="statusTagType(row.lastStatus || row.lastResult?.status)" effect="plain">
                {{ statusText(row.lastStatus || row.lastResult?.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="90" fixed="right">
            <template #default="{ row }">
              <el-button link type="danger" @click="removeTask(row.id)">移除</el-button>
            </template>
          </el-table-column>
          <template #empty>
            <div class="task-empty">还没有添加质检任务，点击“添加质检任务”选择</div>
          </template>
        </el-table>
      </section>

      <section class="form-section">
        <div class="section-header">
          <h4 class="section-title">统计窗口</h4>
          <p class="section-hint">聚合窗口内每个质量任务最近一次执行结果</p>
        </div>
        <el-row :gutter="20">
          <el-col :xs="24" :md="12">
            <el-form-item label="窗口类型">
              <el-select v-model="form.windowType" style="width: 100%">
                <el-option value="LAST_1_DAY" label="最近 1 天" />
                <el-option value="LAST_7_DAYS" label="最近 7 天" />
                <el-option value="LAST_30_DAYS" label="最近 30 天" />
                <el-option value="LAST_RUN" label="上次生成至今" />
                <el-option value="CUSTOM" label="自定义天数" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col v-if="form.windowType === 'CUSTOM'" :xs="24" :md="12">
            <el-form-item label="统计天数">
              <el-input-number v-model="form.windowDays" :min="1" :max="3650" :controls="false" />
              <span class="form-tip">从当前时间往前统计的天数</span>
            </el-form-item>
          </el-col>
        </el-row>
      </section>

      <section class="form-section">
        <div class="section-header">
          <h4 class="section-title">报告内容</h4>
          <p class="section-hint">控制报告详情页展示的区块</p>
        </div>
        <el-row :gutter="20">
          <el-col :xs="24" :md="12">
            <el-form-item label="汇总指标">
              <el-switch v-model="form.contentConfig.showSummary" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="12">
            <el-form-item label="趋势图">
              <el-switch v-model="form.contentConfig.showTrend" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="12">
            <el-form-item label="维度雷达图">
              <el-switch v-model="form.contentConfig.showDimensions" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="12">
            <el-form-item label="任务明细">
              <el-switch v-model="form.contentConfig.showTaskDetail" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="12">
            <el-form-item label="失败/告警规则">
              <el-switch v-model="form.contentConfig.showFailedRules" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="12">
            <el-form-item label="规则显示条数">
              <el-input-number v-model="form.contentConfig.failedRuleTopN" :min="1" :max="500" :controls="false" />
              <span class="form-tip">失败/告警规则最多展示多少条</span>
            </el-form-item>
          </el-col>
        </el-row>
      </section>
    </el-form>

    <el-dialog v-model="taskDialogVisible" title="添加质检任务" width="980px" destroy-on-close append-to-body>
      <div class="task-dialog-filter">
        <el-select
          v-model="dialogDataSourceId"
          placeholder="全部数据库"
          clearable
          filterable
          style="width: 220px"
          @change="handleDialogDataSourceChange"
        >
          <el-option v-for="source in dataSources" :key="source.id" :value="source.id" :label="source.name" />
        </el-select>
        <el-select
          v-model="dialogTableNames"
          placeholder="全部表"
          multiple
          filterable
          clearable
          collapse-tags
          collapse-tags-tooltip
          style="width: 260px"
        >
          <el-option v-for="table in dialogTableOptions" :key="table" :value="table" :label="table" />
        </el-select>
        <el-input v-model="dialogSearch" placeholder="按任务名称 / 描述 / 表名搜索" clearable style="width: 260px" />
        <span class="form-tip">共 {{ dialogFilteredTasks.length }} 个任务</span>
      </div>
      <el-table
        ref="dialogTaskTableRef"
        v-loading="isLoadingTasks"
        :data="dialogFilteredTasks"
        row-key="id"
        height="360"
        style="width: 100%"
        @selection-change="handleDialogSelectionChange"
      >
        <el-table-column type="selection" width="50" :selectable="isTaskSelectable" reserve-selection />
        <el-table-column prop="taskName" label="任务名称" min-width="200" show-overflow-tooltip />
        <el-table-column label="数据库" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ dataSourceLabel(row.dataSourceId) }}</template>
        </el-table-column>
        <el-table-column label="表" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">{{ taskTableLabel(row) }}</template>
        </el-table-column>
        <el-table-column label="规则数" width="90">
          <template #default="{ row }">{{ row.rules?.length || 0 }}</template>
        </el-table-column>
        <el-table-column label="最近状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.lastStatus || row.lastResult?.status)" effect="plain">
              {{ statusText(row.lastStatus || row.lastResult?.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="提示" width="100">
          <template #default="{ row }">
            <el-tag v-if="form.taskIds.includes(row.id)" type="info" size="small" effect="plain">已添加</el-tag>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <div class="task-dialog-footer">
          <span class="form-tip">本次勾选 {{ dialogSelectedTasks.length }} 个</span>
          <div>
            <el-button @click="taskDialogVisible = false">取消</el-button>
            <el-button type="primary" :disabled="!dialogSelectedTasks.length" @click="confirmTaskDialog">添加</el-button>
          </div>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import DataQualityReportService, { type IDataQualityReport, type IDataQualityReportContentConfig } from './data-quality-report.service';
import DataQualityTaskService, { type IDataQualityTask } from '@/entities/data-quality-task/data-quality-task.service';
import DataSourceService from '@/entities/data-source/data-source.service';

defineOptions({ name: 'DataQualityReportUpdate' });

interface ReportForm {
  id?: string;
  reportName: string;
  reportDesc: string;
  taskIds: string[];
  windowType: string;
  windowDays: number;
  enabled: boolean;
  contentConfig: Required<IDataQualityReportContentConfig>;
}

const route = useRoute();
const router = useRouter();
const service = new DataQualityReportService();
const taskService = new DataQualityTaskService();
const dataSourceService = new DataSourceService();

const isEdit = computed(() => route.name === 'DataQualityReportEdit');
const formReady = ref(false);
const isSaving = ref(false);
const isLoadingTasks = ref(false);
const tasks = ref<IDataQualityTask[]>([]);
const dataSources = ref<any[]>([]);

const taskDialogVisible = ref(false);
const dialogDataSourceId = ref('');
const dialogTableNames = ref<string[]>([]);
const dialogSearch = ref('');
const dialogSelectedTasks = ref<IDataQualityTask[]>([]);
const dialogTaskTableRef = ref<any>(null);

const form = reactive<ReportForm>({
  reportName: '',
  reportDesc: '',
  taskIds: [],
  windowType: 'LAST_7_DAYS',
  windowDays: 7,
  enabled: true,
  contentConfig: {
    showSummary: true,
    showTrend: true,
    showDimensions: true,
    showTaskDetail: true,
    showFailedRules: true,
    failedRuleTopN: 20,
  },
});

const selectedTasks = computed(
  () => form.taskIds.map(id => tasks.value.find(task => task.id === id)).filter(Boolean) as IDataQualityTask[],
);

const dataSourceLabel = (id?: string) => dataSources.value.find(source => source.id === id)?.name || id || '-';

const taskTableLabel = (task: IDataQualityTask) => `${task.schemaName ? task.schemaName + '.' : ''}${task.tableName || '-'}`;

const STATUS_LABELS: Record<string, string> = {
  APPENDING: '排队中',
  RUNNING: '运行中',
  SUCCESSFUL: '成功',
  FAILED: '失败',
  INTERRUPTED: '已停止',
  TIMEOUT: '超时',
  OFFLINE: '离线',
  ONLINE: '在线',
};

const statusText = (status?: string | null) => (status ? (STATUS_LABELS[status] ?? status) : '-');

const statusTagType = (status?: string | null) =>
  status === 'SUCCESSFUL'
    ? 'success'
    : status === 'FAILED' || status === 'TIMEOUT'
      ? 'danger'
      : status === 'RUNNING' || status === 'APPENDING'
        ? 'warning'
        : 'info';

const dialogTableOptions = computed(() => {
  const sourceTasks = dialogDataSourceId.value ? tasks.value.filter(task => task.dataSourceId === dialogDataSourceId.value) : tasks.value;
  return [...new Set(sourceTasks.map(task => task.tableName).filter((table): table is string => Boolean(table)))].sort();
});

const dialogFilteredTasks = computed(() => {
  const keyword = dialogSearch.value.trim().toLowerCase();
  return tasks.value.filter(task => {
    if (dialogDataSourceId.value && task.dataSourceId !== dialogDataSourceId.value) {
      return false;
    }
    if (dialogTableNames.value.length && task.tableName && !dialogTableNames.value.includes(task.tableName)) {
      return false;
    }
    if (keyword) {
      const haystack = [task.taskName, task.taskDesc, task.schemaName, task.tableName].filter(Boolean).join(' ').toLowerCase();
      if (!haystack.includes(keyword)) {
        return false;
      }
    }
    return true;
  });
});

const loadTasks = async () => {
  isLoadingTasks.value = true;
  try {
    const res = await taskService.retrieve({ page: 0, size: 2000, sort: ['updateTime,desc'] });
    tasks.value = res.data || [];
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.detail || e?.message || '加载质量任务失败');
  } finally {
    isLoadingTasks.value = false;
  }
};

const loadDataSources = async () => {
  try {
    const res = await dataSourceService.retrieve({ page: 0, size: 2000, sort: ['name,asc'] });
    dataSources.value = res.data || [];
  } catch {
    dataSources.value = [];
  }
};

const openTaskDialog = () => {
  dialogDataSourceId.value = '';
  dialogTableNames.value = [];
  dialogSearch.value = '';
  dialogSelectedTasks.value = [];
  taskDialogVisible.value = true;
  nextTick(() => dialogTaskTableRef.value?.clearSelection());
};

const handleDialogDataSourceChange = () => {
  dialogTableNames.value = [];
  dialogSelectedTasks.value = [];
  nextTick(() => dialogTaskTableRef.value?.clearSelection());
};

const handleDialogSelectionChange = (rows: IDataQualityTask[]) => {
  dialogSelectedTasks.value = rows;
};

const isTaskSelectable = (row: IDataQualityTask) => !row.id || !form.taskIds.includes(row.id);

const confirmTaskDialog = () => {
  const ids = dialogSelectedTasks.value.map(task => task.id).filter((id): id is string => Boolean(id));
  if (!ids.length) {
    return;
  }
  const merged = [...new Set([...form.taskIds, ...ids])];
  if (merged.length > 200) {
    ElMessage.warning('单个报告最多支持 200 个质量任务，超出部分已忽略');
  }
  form.taskIds = merged.slice(0, 200);
  ElMessage.success(`已添加 ${ids.length} 个质检任务`);
  taskDialogVisible.value = false;
};

const removeTask = (id?: string) => {
  if (!id) {
    return;
  }
  form.taskIds = form.taskIds.filter(taskId => taskId !== id);
};

const loadReport = async () => {
  if (!isEdit.value) {
    return;
  }
  const id = route.params.id as string;
  try {
    const report = await service.find(id);
    form.id = report.id;
    form.reportName = report.reportName || '';
    form.reportDesc = report.reportDesc || '';
    form.taskIds = report.taskIds || [];
    form.windowType = report.windowType || 'LAST_7_DAYS';
    form.windowDays = report.windowDays || 7;
    form.enabled = report.enabled !== false;
    form.contentConfig = {
      showSummary: report.contentConfig?.showSummary !== false,
      showTrend: report.contentConfig?.showTrend !== false,
      showDimensions: report.contentConfig?.showDimensions !== false,
      showTaskDetail: report.contentConfig?.showTaskDetail !== false,
      showFailedRules: report.contentConfig?.showFailedRules !== false,
      failedRuleTopN: report.contentConfig?.failedRuleTopN || 20,
    };
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.detail || e?.message || '加载质量报告失败');
  }
};

const buildPayload = (): IDataQualityReport => ({
  id: form.id,
  reportName: form.reportName.trim(),
  reportDesc: form.reportDesc,
  taskIds: form.taskIds,
  windowType: form.windowType,
  windowDays: form.windowType === 'CUSTOM' ? form.windowDays : undefined,
  enabled: form.enabled,
  contentConfig: { ...form.contentConfig },
});

const save = async () => {
  if (!form.reportName.trim()) {
    ElMessage.warning('请输入报告名称');
    return;
  }
  if (!form.taskIds.length) {
    ElMessage.warning('请至少选择一个质量任务');
    return;
  }
  if (form.windowType === 'CUSTOM' && (!form.windowDays || form.windowDays <= 0)) {
    ElMessage.warning('统计天数必须大于 0');
    return;
  }
  isSaving.value = true;
  try {
    const payload = buildPayload();
    const saved = isEdit.value ? await service.update(payload) : await service.create(payload);
    if (!saved?.id) {
      router.push({ name: 'DataQualityReport' });
      return;
    }
    ElMessage.success('保存成功');

    // 保存后立即生成一次报告快照，进入详情页即可看到最新结果。
    let instanceId: string | undefined;
    try {
      const instance = await service.generate(saved.id);
      instanceId = instance?.id;
      ElMessage.success('质量报告已生成');
    } catch (genError: any) {
      ElMessage.warning(genError?.response?.data?.detail || genError?.message || '报告已保存，但自动生成失败，可在详情页重试');
    }
    router.push({
      name: 'DataQualityReportView',
      params: { id: saved.id },
      query: instanceId ? { instanceId } : undefined,
    });
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.detail || e?.message || '保存失败');
  } finally {
    isSaving.value = false;
  }
};

const cancel = () => {
  router.push({ name: 'DataQualityReport' });
};

onMounted(async () => {
  await Promise.all([loadTasks(), loadDataSources(), loadReport()]);
  formReady.value = true;
});
</script>

<style scoped>
.quality-report-update-container {
  padding: 0 4px 24px;
}

.page-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
}

.page-title h3 {
  margin: 0 0 6px;
  font-size: 18px;
  font-weight: 600;
}

.page-subtitle {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.page-actions {
  display: flex;
  gap: 8px;
  flex-shrink: 0;
}

.form-section {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  padding: 16px 18px;
  margin-bottom: 16px;
  background: var(--el-bg-color);
}

.section-header {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 14px;
}

.section-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
}

.section-hint {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.selected-count {
  color: var(--el-color-primary);
  font-size: 12px;
}

.form-tip {
  margin-left: 8px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.selected-task-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.task-empty {
  padding: 24px 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.task-dialog-filter {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
}

.task-dialog-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
</style>
