<template>
  <div>
    <div class="page-toolbar">
      <h2 id="page-heading" class="d-flex align-items-center flex-nowrap flex-wrap-nowrap mb-0">
        <span id="data-quality-work-order-heading">质量工单</span>
      </h2>
      <div class="d-flex align-items-center">
        <el-input
          v-model="search"
          class="mr-2"
          style="width: 260px"
          placeholder="按工单号 / 标题 / 资产搜索"
          clearable
          @keyup.enter="retrieve"
          @clear="retrieve"
        />
        <el-button class="mr-2" type="info" @click="refreshAll" :disabled="isFetching">
          <font-awesome-icon icon="sync" :spin="isFetching"></font-awesome-icon>
          <span>刷新</span>
        </el-button>
      </div>
    </div>

    <div class="work-order-summary">
      <button
        v-for="card in summaryCards"
        :key="card.key || 'all'"
        type="button"
        class="work-order-summary-card"
        :class="[`is-${card.tone}`, { 'is-active': isSummaryActive(card) }]"
        @click="applySummaryFilter(card)"
      >
        <span class="work-order-summary-label">{{ card.label }}</span>
        <strong class="work-order-summary-value">{{ card.value }}</strong>
        <span v-if="card.hint" class="work-order-summary-hint">{{ card.hint }}</span>
      </button>
    </div>

    <div class="work-order-filters">
      <el-select v-model="status" placeholder="全部状态" clearable style="width: 140px" @change="retrieve">
        <el-option v-for="item in WORK_ORDER_STATUS_OPTIONS" :key="item.value" :label="item.label" :value="item.value" />
      </el-select>
      <el-select v-model="severity" placeholder="全部级别" clearable style="width: 130px" @change="retrieve">
        <el-option v-for="item in WORK_ORDER_SEVERITY_OPTIONS" :key="item.value" :label="item.label" :value="item.value" />
      </el-select>
      <el-checkbox v-model="mine" @change="retrieve">只看我的</el-checkbox>
      <el-checkbox v-model="overdue" @change="retrieve">只看逾期</el-checkbox>
      <el-button text @click="resetFilters">重置筛选</el-button>
    </div>

    <div v-if="orders.length > 0" class="list-page-scroll">
      <el-table :data="orders" style="width: 100%" row-key="id">
        <el-table-column label="工单" min-width="280" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="work-order-cell">
              <div class="work-order-cell-title">
                <el-button link type="primary" class="work-order-no" @click="openDetail(row)">{{ row.orderNo }}</el-button>
                <el-tag size="small" :type="severityTagType(row.severity)" effect="plain">{{ severityLabel(row.severity) }}</el-tag>
                <el-tag v-if="row.overdue" size="small" type="danger" effect="dark">逾期</el-tag>
              </div>
              <div class="work-order-cell-subject">{{ row.title }}</div>
              <div class="work-order-cell-sub">{{ row.assetName || row.assetNodeId }}</div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="数据权责" min-width="180">
          <template #default="{ row }">
            <div class="work-order-ownership-cell">
              <span>负责人：{{ row.dataOwner || '未维护' }}</span>
              <span>责任人：{{ row.dataSteward || '未维护' }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="statusTagType(row.status)" effect="plain">{{ statusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="处理人 / 复核人" width="170">
          <template #default="{ row }">
            <div class="work-order-ownership-cell">
              <span>{{ row.assignee || '未派单' }}</span>
              <span class="work-order-role">复核：{{ row.verifier || '未指定' }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="期望完成" width="150">
          <template #default="{ row }">
            <span :class="{ 'work-order-overdue': row.overdue }">{{ formatWorkOrderDate(row.dueTime) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="150">
          <template #default="{ row }">{{ formatWorkOrderDate(row.createTime) }}</template>
        </el-table-column>
        <el-table-column label="操作" fixed="right" width="180">
          <template #default="{ row }">
            <el-button type="primary" size="small" @click="openDetail(row)">查看</el-button>
            <el-button v-if="row.status === 'ASSIGNED' && canProcessRow(row)" type="success" size="small" @click="quickAccept(row)">
              接单
            </el-button>
            <el-button v-else-if="row.status === 'PENDING' && canManageRow(row)" type="warning" plain size="small" @click="openDetail(row)">
              派单
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-empty v-else-if="!isFetching" description="暂无质量工单" :image-size="72" />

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

    <WorkOrderDetailDrawer v-model="detailVisible" :order-id="detailId" @changed="onDetailChanged" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';

import { useStore } from '@/store';
import { ElMessage, ElMessageBox } from 'element-plus';

import DataQualityWorkOrderService, {
  type IDataQualityWorkOrder,
  type IDataQualityWorkOrderSummary,
} from './data-quality-work-order.service';
import WorkOrderDetailDrawer from './WorkOrderDetailDrawer.vue';
import {
  WORK_ORDER_SEVERITY_LABELS,
  WORK_ORDER_SEVERITY_OPTIONS,
  WORK_ORDER_STATUS_LABELS,
  WORK_ORDER_STATUS_OPTIONS,
  WORK_ORDER_STATUS_TAG_TYPES,
  extractErrorMessage,
  formatWorkOrderDate,
} from './work-order.constants';

defineOptions({ name: 'DataQualityWorkOrder' });

interface SummaryCard {
  key: string;
  label: string;
  value: number;
  tone: string;
  hint?: string;
  overdue?: boolean;
  mine?: boolean;
}

const route = useRoute();
const router = useRouter();
const accountStore = useStore();
const service = new DataQualityWorkOrderService();

const orders = ref<IDataQualityWorkOrder[]>([]);
const summary = ref<IDataQualityWorkOrderSummary>({
  total: 0,
  pending: 0,
  assigned: 0,
  processing: 0,
  pendingVerify: 0,
  closed: 0,
  cancelled: 0,
  overdue: 0,
  myPending: 0,
  avgResolveHours: null,
  bySeverity: {},
});

const search = ref('');
const status = ref('');
const severity = ref('');
const mine = ref(false);
const overdue = ref(false);
const page = ref(1);
const size = ref(20);
const total = ref(0);
const isFetching = ref(false);

const detailVisible = ref(false);
const detailId = ref<string | undefined>(undefined);

const currentLogin = computed(() => String(accountStore.account?.login || '').toLowerCase());
const isQualityManager = computed(() =>
  (accountStore.account?.authorities || []).some((authority: string) =>
    ['ROLE_ADMIN', 'ROLE_TENANT_ADMIN', 'ROLE_DATA_QUALITY_MANAGER'].includes(authority),
  ),
);
const isSameUser = (value?: string) => Boolean(value && currentLogin.value && String(value).toLowerCase() === currentLogin.value);
const canManageRow = (row: IDataQualityWorkOrder) => isQualityManager.value || isSameUser(row.reporter) || isSameUser(row.dataOwner);
const canProcessRow = (row: IDataQualityWorkOrder) =>
  isQualityManager.value || isSameUser(row.assignee) || isSameUser(row.dataSteward) || isSameUser(row.dataOwner);

const statusLabel = (value?: string) => (value ? WORK_ORDER_STATUS_LABELS[value] || value : '-');
const statusTagType = (value?: string) => (value ? WORK_ORDER_STATUS_TAG_TYPES[value] || 'info' : 'info');
const severityLabel = (value?: string) => (value ? WORK_ORDER_SEVERITY_LABELS[value] || value : '-');
const severityTagType = (value?: string) =>
  value === 'CRITICAL' ? 'danger' : value === 'HIGH' ? 'warning' : value === 'LOW' ? 'info' : 'primary';

const summaryCards = computed<SummaryCard[]>(() => [
  { key: '', label: '全部工单', value: summary.value.total, tone: 'primary', hint: '当前租户' },
  { key: 'PENDING', label: '待派单', value: summary.value.pending, tone: 'warning' },
  { key: 'ASSIGNED', label: '待接单', value: summary.value.assigned, tone: 'primary' },
  { key: 'PROCESSING', label: '处理中', value: summary.value.processing, tone: 'primary' },
  { key: 'PENDING_VERIFY', label: '待复核', value: summary.value.pendingVerify, tone: 'warning' },
  { key: 'OVERDUE', label: '已逾期', value: summary.value.overdue, tone: 'danger', overdue: true },
  {
    key: 'CLOSED',
    label: '已关闭',
    value: summary.value.closed,
    tone: 'success',
    hint: summary.value.avgResolveHours != null ? `平均 ${summary.value.avgResolveHours} 小时闭环` : undefined,
  },
]);

const isSummaryActive = (card: SummaryCard) => {
  if (card.overdue) {
    return overdue.value && !status.value;
  }
  if (card.mine) {
    return mine.value;
  }
  return !overdue.value && status.value === card.key;
};

const applySummaryFilter = (card: SummaryCard) => {
  overdue.value = Boolean(card.overdue);
  mine.value = Boolean(card.mine);
  status.value = card.overdue ? '' : card.key;
  page.value = 1;
  retrieve();
};

const retrieve = async () => {
  isFetching.value = true;
  try {
    const res = await service.retrieve({
      page: page.value - 1,
      size: size.value,
      sort: ['createTime,desc'],
      search: search.value || undefined,
      status: status.value || undefined,
      severity: severity.value || undefined,
      mine: mine.value || undefined,
      overdue: overdue.value || undefined,
    });
    orders.value = res.data || [];
    total.value = Number(res.headers['x-total-count'] || 0);
  } catch (error: any) {
    ElMessage.error(extractErrorMessage(error, '加载质量工单失败'));
  } finally {
    isFetching.value = false;
  }
};

const loadSummary = async () => {
  try {
    summary.value = await service.summary();
  } catch {
    // 概览加载失败不影响列表使用。
  }
};

const refreshAll = async () => {
  await Promise.all([retrieve(), loadSummary()]);
};

const resetFilters = () => {
  search.value = '';
  status.value = '';
  severity.value = '';
  mine.value = false;
  overdue.value = false;
  page.value = 1;
  retrieve();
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

const openDetail = (row: IDataQualityWorkOrder) => {
  if (!row.id) {
    return;
  }
  detailId.value = row.id;
  detailVisible.value = true;
  router.replace({ query: { ...route.query, open: row.id } });
};

const quickAccept = async (row: IDataQualityWorkOrder) => {
  if (!row.id) {
    return;
  }
  try {
    await ElMessageBox.confirm(`确认接单并开始处理工单「${row.orderNo}」吗？`, '接单确认', { type: 'info' });
  } catch {
    return;
  }
  try {
    await service.accept(row.id);
    ElMessage.success('已接单，工单进入处理中');
    await refreshAll();
  } catch (error: any) {
    ElMessage.error(extractErrorMessage(error, '接单失败'));
  }
};

const onDetailChanged = async () => {
  await refreshAll();
};

onMounted(async () => {
  await refreshAll();
  const open = route.query.open;
  if (typeof open === 'string' && open) {
    detailId.value = open;
    detailVisible.value = true;
  }
});

// 资产目录通过 ?open=<id> 跳转时，工作台页签可能已经被 keep-alive 缓存，
// 因此需要监听查询参数而不是只依赖 onMounted。
watch(
  () => route.query.open,
  value => {
    if (typeof value === 'string' && value) {
      detailId.value = value;
      detailVisible.value = true;
    } else if (detailVisible.value) {
      detailVisible.value = false;
    }
  },
);

watch(detailVisible, value => {
  if (!value && route.query.open) {
    const query = { ...route.query };
    delete query.open;
    router.replace({ query });
  }
});
</script>

<style scoped>
.work-order-summary {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(132px, 1fr));
  gap: 10px;
  margin-bottom: 14px;
}

.work-order-summary-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  padding: 12px 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  background: var(--el-bg-color);
  cursor: pointer;
  text-align: left;
  transition:
    border-color 0.2s,
    box-shadow 0.2s,
    transform 0.2s;
}

.work-order-summary-card:hover {
  border-color: var(--el-color-primary-light-5);
  transform: translateY(-1px);
}

.work-order-summary-card.is-active {
  border-color: var(--el-color-primary);
  box-shadow: 0 0 0 1px var(--el-color-primary-light-7) inset;
}

.work-order-summary-label {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.work-order-summary-value {
  font-size: 24px;
  line-height: 1.1;
  font-weight: 600;
}

.work-order-summary-hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.work-order-summary-card.is-warning .work-order-summary-value {
  color: var(--el-color-warning);
}

.work-order-summary-card.is-danger .work-order-summary-value {
  color: var(--el-color-danger);
}

.work-order-summary-card.is-success .work-order-summary-value {
  color: var(--el-color-success);
}

.work-order-filters {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  padding: 10px 12px;
  margin-bottom: 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
}

.work-order-filters :deep(.el-checkbox) {
  height: 32px;
  margin-right: 0;
  align-self: center;
  line-height: 1;
}

.work-order-filters :deep(.el-checkbox__label) {
  line-height: 32px;
  padding-left: 8px;
}

.work-order-filters :deep(.el-checkbox__input) {
  display: inline-flex;
  align-items: center;
}

.work-order-filters :deep(.el-button.is-text) {
  height: 32px;
  padding-top: 0;
  padding-bottom: 0;
}

.work-order-cell {
  line-height: 1.5;
}

.work-order-cell-title {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.work-order-no {
  padding: 0;
  font-weight: 600;
}

.work-order-cell-subject {
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.work-order-cell-sub {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.work-order-ownership-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 13px;
}

.work-order-role {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.work-order-overdue {
  color: var(--el-color-danger);
  font-weight: 600;
}
</style>
