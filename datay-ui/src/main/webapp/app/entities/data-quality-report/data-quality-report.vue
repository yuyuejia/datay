<template>
  <div>
    <div class="page-toolbar">
      <h2 id="page-heading" class="d-flex align-items-center flex-nowrap flex-wrap-nowrap mb-0">
        <span id="data-quality-report-heading">质量报告</span>
      </h2>
      <div class="d-flex align-items-center">
        <el-input
          v-model="search"
          class="mr-2"
          style="width: 240px"
          placeholder="按报告名称 / 描述搜索"
          clearable
          @keyup.enter="retrieve"
          @clear="retrieve"
        />
        <el-button class="mr-2" type="info" @click="retrieve" :disabled="isFetching">
          <font-awesome-icon icon="sync" :spin="isFetching"></font-awesome-icon>
          <span>刷新</span>
        </el-button>
        <router-link :to="{ name: 'DataQualityReportCreate' }" custom v-slot="{ navigate }">
          <el-button type="primary" @click="navigate">
            <font-awesome-icon icon="plus"></font-awesome-icon>
            <span>新建质量报告</span>
          </el-button>
        </router-link>
      </div>
    </div>

    <div class="alert alert-warning" v-if="!isFetching && reports.length === 0">未找到质量报告</div>

    <div v-if="reports.length > 0" class="list-page-scroll">
      <el-table :data="reports" style="width: 100%">
        <el-table-column label="报告名称" min-width="240" show-overflow-tooltip>
          <template #default="scope">
            <div class="report-cell">
              <div class="report-name">{{ scope.row.reportName }}</div>
              <div class="report-sub">{{ scope.row.reportDesc || '暂无描述' }}</div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="关联任务" width="100">
          <template #default="scope">{{ scope.row.taskCount ?? scope.row.taskIds?.length ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="统计窗口" width="150">
          <template #default="scope">{{ windowText(scope.row) }}</template>
        </el-table-column>
        <el-table-column label="最近生成" width="170">
          <template #default="scope">{{ formatDate(scope.row.lastGeneratedTime) || '-' }}</template>
        </el-table-column>
        <el-table-column label="整体状态" width="110">
          <template #default="scope">
            <el-tag v-if="scope.row.lastOverallStatus" :type="overallTagType(scope.row.lastOverallStatus)" effect="plain">
              {{ overallText(scope.row.lastOverallStatus) }}
            </el-tag>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="启用" width="80">
          <template #default="scope">
            <el-tag :type="scope.row.enabled ? 'success' : 'info'" size="small" effect="plain">
              {{ scope.row.enabled ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" fixed="right" width="320">
          <template #default="scope">
            <el-button type="primary" size="small" @click="openView(scope.row)">查看</el-button>
            <el-button type="success" size="small" :loading="generatingId === scope.row.id" @click="generateReport(scope.row)">
              立即生成
            </el-button>
            <el-button type="info" plain size="small" @click="goEdit(scope.row)">编辑</el-button>
            <el-button type="danger" plain size="small" @click="deleteReport(scope.row)">删除</el-button>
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
        @current-change="onPageChange"
        @size-change="onSizeChange"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import DataQualityReportService, { type IDataQualityReport } from './data-quality-report.service';

defineOptions({ name: 'DataQualityReport' });

const router = useRouter();
const service = new DataQualityReportService();

const reports = ref<IDataQualityReport[]>([]);
const search = ref('');
const page = ref(1);
const size = ref(20);
const total = ref(0);
const isFetching = ref(false);
const generatingId = ref<string | null>(null);

const WINDOW_LABELS: Record<string, string> = {
  LAST_1_DAY: '最近 1 天',
  LAST_7_DAYS: '最近 7 天',
  LAST_30_DAYS: '最近 30 天',
  LAST_RUN: '上次生成至今',
  CUSTOM: '自定义天数',
};

const windowText = (report: IDataQualityReport) => {
  if (report.windowType === 'CUSTOM') {
    return `最近 ${report.windowDays || '-'} 天`;
  }
  return WINDOW_LABELS[report.windowType || 'LAST_7_DAYS'] || '-';
};

const overallText = (status?: string | null) =>
  status === 'PASS' ? '通过' : status === 'WARN' ? '告警' : status === 'FAIL' ? '不通过' : status === 'UNKNOWN' ? '未知' : status || '-';

const overallTagType = (status?: string | null) =>
  status === 'PASS' ? 'success' : status === 'WARN' ? 'warning' : status === 'FAIL' ? 'danger' : 'info';

const formatDate = (value?: string | null): string => {
  if (!value) return '';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '';
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(
    date.getSeconds(),
  )}`;
};

const retrieve = async () => {
  isFetching.value = true;
  try {
    const res = await service.retrieve({
      page: page.value - 1,
      size: size.value,
      sort: ['updateTime,desc'],
      search: search.value || undefined,
    });
    reports.value = res.data || [];
    total.value = Number(res.headers['x-total-count'] || 0);
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.detail || e?.message || '加载质量报告失败');
  } finally {
    isFetching.value = false;
  }
};

const onPageChange = (value: number) => {
  page.value = value;
  retrieve();
};

const onSizeChange = (value: number) => {
  size.value = value;
  page.value = 1;
  retrieve();
};

const openView = (report: IDataQualityReport) => {
  if (report.id) {
    router.push({ name: 'DataQualityReportView', params: { id: report.id } });
  }
};

const goEdit = (report: IDataQualityReport) => {
  if (report.id) {
    router.push({ name: 'DataQualityReportEdit', params: { id: report.id } });
  }
};

const generateReport = async (report: IDataQualityReport) => {
  if (!report.id) return;
  generatingId.value = report.id;
  try {
    const instance = await service.generate(report.id);
    ElMessage.success('质量报告已生成');
    if (instance?.id) {
      router.push({ name: 'DataQualityReportView', params: { id: report.id }, query: { instanceId: instance.id } });
    } else {
      await retrieve();
    }
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.detail || e?.message || '生成失败');
  } finally {
    generatingId.value = null;
  }
};

const deleteReport = async (report: IDataQualityReport) => {
  if (!report.id) return;
  try {
    await ElMessageBox.confirm(`确定删除质量报告「${report.reportName}」吗？删除后历史快照也会一并删除。`, '删除报告', {
      type: 'warning',
    });
  } catch {
    return;
  }
  try {
    await service.delete(report.id);
    ElMessage.success('删除成功');
    retrieve();
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.detail || e?.message || '删除失败');
  }
};

onMounted(retrieve);
</script>

<style scoped>
.page-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.report-cell {
  line-height: 1.5;
}

.report-name {
  font-weight: 600;
}

.report-sub {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
