<template>
  <el-drawer :model-value="modelValue" size="760px" destroy-on-close append-to-body @update:model-value="visible = $event" @open="load">
    <template #header>
      <div class="work-order-drawer-header">
        <div class="work-order-drawer-title">
          <span class="work-order-no">{{ order?.orderNo || '质量工单' }}</span>
          <el-tag v-if="order?.status" :type="statusTagType(order.status)" effect="plain">
            {{ statusLabel(order.status) }}
          </el-tag>
          <el-tag v-if="order?.overdue" type="danger" effect="dark">已逾期</el-tag>
        </div>
        <el-tag v-if="order?.severity" :type="severityTagType(order.severity)" effect="dark">
          {{ severityLabel(order.severity) }}
        </el-tag>
      </div>
    </template>

    <div v-loading="loading" class="work-order-drawer-body">
      <template v-if="order">
        <div class="work-order-headline">
          <div>
            <h3 class="work-order-title">{{ order.title }}</h3>
            <div class="work-order-subtitle">
              <el-tag size="small" :type="severityTagType(order.severity)" effect="plain">
                {{ severityLabel(order.severity) }}
              </el-tag>
              <span>{{ sourceLabel(order.source) }}</span>
              <span>创建于 {{ formatWorkOrderDate(order.createTime) }}</span>
            </div>
          </div>
        </div>

        <div v-if="hasActions" class="work-order-actions">
          <el-button v-if="order.status === 'PENDING' && canManage" type="primary" size="small" @click="openAssign">派单</el-button>
          <el-button v-if="order.status === 'ASSIGNED' && canProcess" type="primary" size="small" @click="accept">接单</el-button>
          <el-button
            v-if="['PENDING', 'ASSIGNED', 'PROCESSING'].includes(order.status || '') && canManage"
            size="small"
            @click="openAssign"
          >
            改派
          </el-button>
          <el-button v-if="order.status === 'PROCESSING' && canProcess" type="primary" size="small" @click="openSubmit">
            提交处理
          </el-button>
          <el-button v-if="order.status === 'PENDING_VERIFY' && canVerify" type="success" size="small" @click="openVerify(true)">
            复核通过
          </el-button>
          <el-button v-if="order.status === 'PENDING_VERIFY' && canVerify" type="warning" size="small" @click="openVerify(false)">
            复核驳回
          </el-button>
          <el-button v-if="isOpen && canManage" size="small" @click="closeOrder">关闭</el-button>
          <el-button v-if="isOpen && canManage" type="danger" plain size="small" @click="cancelOrder">取消</el-button>
          <el-button v-if="!isOpen && canManage" type="warning" plain size="small" @click="reopenOrder">重新打开</el-button>
        </div>
        <div v-else class="work-order-actions work-order-actions-readonly">当前账号仅可查看该工单，无流转操作权限</div>

        <el-alert
          v-if="!order.dataOwner && !order.dataSteward"
          type="warning"
          :closable="false"
          show-icon
          class="work-order-ownership-alert"
          title="发起时该资产尚未维护数据权责"
          description="工单已进入待派单，请手工指定处理人，或先在资产目录补充负责人 / 数据责任人。"
        />

        <el-descriptions :column="2" size="small" border class="work-order-descriptions">
          <el-descriptions-item label="关联资产" :span="2">
            <div class="work-order-asset">
              <span class="work-order-asset-name">{{ order.assetName || order.assetNodeId }}</span>
              <span v-if="order.assetPath" class="work-order-asset-path">{{ order.assetPath }}</span>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="数据负责人">{{ order.dataOwner || '未维护' }}</el-descriptions-item>
          <el-descriptions-item label="数据责任人">{{ order.dataSteward || '未维护' }}</el-descriptions-item>
          <el-descriptions-item label="处理人">{{ order.assignee || '未派单' }}</el-descriptions-item>
          <el-descriptions-item label="复核人">{{ order.verifier || '未指定' }}</el-descriptions-item>
          <el-descriptions-item label="发起人">{{ order.reporter || '-' }}</el-descriptions-item>
          <el-descriptions-item label="来源">{{ sourceLabel(order.source) }}</el-descriptions-item>
          <el-descriptions-item v-if="order.sourceRefName || order.sourceRefId" label="来源单据">
            <el-button v-if="order.source === 'QUALITY_TASK' && order.sourceRefId" link type="primary" @click="openSourceTask">
              {{ order.sourceRefName || order.sourceRefId }}
            </el-button>
            <span v-else>{{ order.sourceRefName || order.sourceRefId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="期望完成时间">
            <span :class="{ 'work-order-overdue': order.overdue }">{{ formatWorkOrderDate(order.dueTime) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="当前状态">{{ statusLabel(order.status) }}</el-descriptions-item>
          <el-descriptions-item v-if="order.acceptTime" label="接单时间">
            {{ formatWorkOrderDate(order.acceptTime) }}
          </el-descriptions-item>
          <el-descriptions-item v-if="order.submitTime" label="提交时间">
            {{ formatWorkOrderDate(order.submitTime) }}
          </el-descriptions-item>
          <el-descriptions-item v-if="order.closeTime" label="关闭时间">
            {{ formatWorkOrderDate(order.closeTime) }}
          </el-descriptions-item>
        </el-descriptions>

        <el-divider content-position="left">问题描述</el-divider>
        <div class="work-order-text">{{ order.description || '暂无描述' }}</div>

        <template v-if="order.rootCause || order.fixAction || order.verifyComment">
          <el-divider content-position="left">处理与复核</el-divider>
          <el-descriptions :column="1" size="small" border>
            <el-descriptions-item v-if="order.rootCause" label="问题根因">{{ order.rootCause }}</el-descriptions-item>
            <el-descriptions-item v-if="order.fixAction" label="处理措施">{{ order.fixAction }}</el-descriptions-item>
            <el-descriptions-item v-if="order.verifyComment" label="复核意见">{{ order.verifyComment }}</el-descriptions-item>
          </el-descriptions>
        </template>

        <el-divider content-position="left">流转记录</el-divider>
        <el-timeline v-if="order.logs?.length" class="work-order-timeline">
          <el-timeline-item
            v-for="log in order.logs"
            :key="log.id"
            :timestamp="formatWorkOrderDate(log.createTime)"
            :type="timelineType(log.action)"
            placement="top"
          >
            <div class="work-order-log-title">
              <span class="work-order-log-action">{{ actionLabel(log.action) }}</span>
              <el-tag v-if="log.toStatus" size="small" :type="statusTagType(log.toStatus)" effect="plain">
                {{ statusLabel(log.toStatus) }}
              </el-tag>
              <span class="work-order-log-operator">{{ log.operator || '-' }}</span>
            </div>
            <div v-if="log.comment" class="work-order-log-comment">{{ log.comment }}</div>
          </el-timeline-item>
        </el-timeline>
        <el-empty v-else description="暂无流转记录" :image-size="56" />
      </template>
      <el-empty v-else-if="!loading" description="工单不存在" :image-size="64" />
    </div>

    <el-dialog v-model="assignVisible" title="派单" width="520px" append-to-body>
      <el-form label-width="96px">
        <el-form-item label="处理人" required>
          <el-select v-model="assignForm.assignee" class="full-width" filterable allow-create default-first-option>
            <el-option v-for="user in candidates" :key="user.login" :label="userLabel(user)" :value="user.login" />
          </el-select>
        </el-form-item>
        <el-form-item label="复核人">
          <el-select v-model="assignForm.verifier" class="full-width" filterable allow-create clearable default-first-option>
            <el-option v-for="user in candidates" :key="user.login" :label="userLabel(user)" :value="user.login" />
          </el-select>
        </el-form-item>
        <el-form-item label="期望完成">
          <el-date-picker
            v-model="assignForm.dueTime"
            type="datetime"
            class="full-width"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="留空时保留原时间"
          />
        </el-form-item>
        <el-form-item label="派单说明">
          <el-input v-model="assignForm.comment" type="textarea" :rows="3" maxlength="2000" placeholder="可填写处理要求或背景说明" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="assignVisible = false">取消</el-button>
        <el-button type="primary" :loading="actionLoading" @click="submitAssign">确认派单</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="submitVisible" title="提交处理结果" width="600px" append-to-body>
      <el-form label-width="96px">
        <el-form-item label="问题根因">
          <el-input v-model="submitForm.rootCause" type="textarea" :rows="3" maxlength="2000" placeholder="说明导致质量问题的根因" />
        </el-form-item>
        <el-form-item label="处理措施" required>
          <el-input
            v-model="submitForm.fixAction"
            type="textarea"
            :rows="4"
            maxlength="4000"
            placeholder="说明已执行的修复、清洗或规则调整"
          />
        </el-form-item>
        <el-form-item label="补充说明">
          <el-input v-model="submitForm.comment" type="textarea" :rows="2" maxlength="2000" placeholder="提交给复核人的说明" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="submitVisible = false">取消</el-button>
        <el-button type="primary" :loading="actionLoading" @click="submitResult">提交复核</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="verifyVisible" :title="verifyForm.pass ? '复核通过' : '复核驳回'" width="560px" append-to-body>
      <el-alert
        :type="verifyForm.pass ? 'success' : 'warning'"
        :closable="false"
        show-icon
        :title="verifyForm.pass ? '复核通过后工单将直接关闭，形成处理闭环。' : '复核驳回后工单将退回处理中，由处理人继续整改。'"
        class="verify-alert"
      />
      <el-form label-width="96px">
        <el-form-item label="复核意见" :required="!verifyForm.pass">
          <el-input
            v-model="verifyForm.verifyComment"
            type="textarea"
            :rows="4"
            maxlength="2000"
            :placeholder="verifyForm.pass ? '可填写复核结论' : '请填写驳回原因和整改要求'"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="verifyVisible = false">取消</el-button>
        <el-button :type="verifyForm.pass ? 'success' : 'warning'" :loading="actionLoading" @click="submitVerify">
          {{ verifyForm.pass ? '确认通过并关闭' : '确认驳回' }}
        </el-button>
      </template>
    </el-dialog>
  </el-drawer>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { useRouter } from 'vue-router';

import { useStore } from '@/store';

import DataQualityWorkOrderService, {
  type IDataQualityWorkOrder,
  type IDataQualityWorkOrderAction,
  type IDataQualityWorkOrderUserOption,
} from './data-quality-work-order.service';
import {
  WORK_ORDER_ACTION_LABELS,
  WORK_ORDER_ACTION_TAG_TYPES,
  WORK_ORDER_SEVERITY_LABELS,
  WORK_ORDER_SOURCE_LABELS,
  WORK_ORDER_STATUS_LABELS,
  WORK_ORDER_STATUS_TAG_TYPES,
  extractErrorMessage,
  formatWorkOrderDate,
} from './work-order.constants';

const props = defineProps<{
  modelValue: boolean;
  orderId?: string;
}>();

const emit = defineEmits<{
  'update:modelValue': [value: boolean];
  changed: [workOrder: IDataQualityWorkOrder];
}>();

const routeStore = useStore();
const router = useRouter();
const service = new DataQualityWorkOrderService();

const visible = computed({
  get: () => props.modelValue,
  set: value => emit('update:modelValue', value),
});

const order = ref<IDataQualityWorkOrder | null>(null);
const loading = ref(false);
const actionLoading = ref(false);
const candidates = ref<IDataQualityWorkOrderUserOption[]>([]);
let candidatesLoaded = false;

const assignVisible = ref(false);
const submitVisible = ref(false);
const verifyVisible = ref(false);

const assignForm = reactive({ assignee: '', verifier: '', dueTime: '', comment: '' });
const submitForm = reactive({ rootCause: '', fixAction: '', comment: '' });
const verifyForm = reactive({ pass: true, verifyComment: '' });

const currentLogin = computed(() => String(routeStore.account?.login || '').toLowerCase());
const isQualityManager = computed(() =>
  (routeStore.account?.authorities || []).some((authority: string) =>
    ['ROLE_ADMIN', 'ROLE_TENANT_ADMIN', 'ROLE_DATA_QUALITY_MANAGER'].includes(authority),
  ),
);
const isSameUser = (value?: string) => Boolean(value && currentLogin.value && String(value).toLowerCase() === currentLogin.value);
const canManage = computed(() => {
  const current = order.value;
  return Boolean(current && (isQualityManager.value || isSameUser(current.reporter) || isSameUser(current.dataOwner)));
});
const canProcess = computed(() => {
  const current = order.value;
  return Boolean(
    current && (isQualityManager.value || isSameUser(current.assignee) || isSameUser(current.dataSteward) || isSameUser(current.dataOwner)),
  );
});
const canVerify = computed(() => {
  const current = order.value;
  return Boolean(current && (isQualityManager.value || isSameUser(current.verifier) || isSameUser(current.dataOwner)));
});
const hasActions = computed(() => {
  const current = order.value;
  if (!current) {
    return false;
  }
  if (current.status === 'PENDING') {
    return canManage.value;
  }
  if (current.status === 'ASSIGNED' || current.status === 'PROCESSING') {
    return canProcess.value || canManage.value;
  }
  if (current.status === 'PENDING_VERIFY') {
    return canVerify.value || canManage.value;
  }
  return canManage.value;
});
const isOpen = computed(() => Boolean(order.value && !['CLOSED', 'CANCELLED'].includes(order.value.status || '')));

const statusLabel = (status?: string) => (status ? WORK_ORDER_STATUS_LABELS[status] || status : '-');
const statusTagType = (status?: string) => (status ? WORK_ORDER_STATUS_TAG_TYPES[status] || 'info' : 'info');
const severityLabel = (severity?: string) => (severity ? WORK_ORDER_SEVERITY_LABELS[severity] || severity : '-');
const severityTagType = (severity?: string) =>
  severity === 'CRITICAL' ? 'danger' : severity === 'HIGH' ? 'warning' : severity === 'LOW' ? 'info' : 'primary';
const sourceLabel = (source?: string) => (source ? WORK_ORDER_SOURCE_LABELS[source] || source : '-');
const actionLabel = (action?: string) => (action ? WORK_ORDER_ACTION_LABELS[action] || action : '-');
const timelineType = (action?: string) => (action ? WORK_ORDER_ACTION_TAG_TYPES[action] || 'primary' : 'primary');

const userLabel = (user: IDataQualityWorkOrderUserOption) =>
  user.displayName && user.displayName !== user.login ? `${user.displayName}（${user.login}）` : user.login;

const loadCandidates = async () => {
  if (candidatesLoaded) {
    return;
  }
  try {
    candidates.value = await service.candidates();
    candidatesLoaded = true;
  } catch {
    // 候选用户不可用时仍允许手工填写。
  }
};

const load = async () => {
  if (!props.orderId) {
    order.value = null;
    return;
  }
  loading.value = true;
  await loadCandidates();
  try {
    order.value = await service.find(props.orderId);
    assignForm.assignee = order.value.assignee || '';
    assignForm.verifier = order.value.verifier || '';
    assignForm.dueTime = order.value.dueTime || '';
    assignForm.comment = '';
    submitForm.rootCause = order.value.rootCause || '';
    submitForm.fixAction = '';
    submitForm.comment = '';
  } catch (error: any) {
    order.value = null;
    ElMessage.error(extractErrorMessage(error, '加载质量工单失败'));
  } finally {
    loading.value = false;
  }
};

const runAction = async (action: () => Promise<IDataQualityWorkOrder>, message: string) => {
  actionLoading.value = true;
  try {
    const updated = await action();
    order.value = updated;
    await load();
    ElMessage.success(message);
    if (order.value) {
      emit('changed', order.value);
    }
    return true;
  } catch (error: any) {
    ElMessage.error(extractErrorMessage(error, '操作失败'));
    return false;
  } finally {
    actionLoading.value = false;
  }
};

const openAssign = () => {
  assignForm.assignee = order.value?.assignee || '';
  assignForm.verifier = order.value?.verifier || '';
  assignForm.dueTime = order.value?.dueTime || '';
  assignForm.comment = '';
  assignVisible.value = true;
};

const submitAssign = async () => {
  if (!assignForm.assignee) {
    ElMessage.warning('请选择处理人');
    return;
  }
  if (!order.value?.id) {
    return;
  }
  const payload: IDataQualityWorkOrderAction = {
    assignee: assignForm.assignee,
    verifier: assignForm.verifier || undefined,
    dueTime: assignForm.dueTime ? new Date(assignForm.dueTime).toISOString() : undefined,
    comment: assignForm.comment || undefined,
  };
  const ok = await runAction(() => service.assign(order.value!.id!, payload), '派单成功');
  if (ok) {
    assignVisible.value = false;
  }
};

const accept = async () => {
  if (!order.value?.id) {
    return;
  }
  try {
    await ElMessageBox.confirm('确认接单并开始处理该数据质量问题吗？', '接单确认', { type: 'info' });
  } catch {
    return;
  }
  await runAction(() => service.accept(order.value!.id!), '已接单，工单进入处理中');
};

const openSubmit = () => {
  submitForm.rootCause = order.value?.rootCause || '';
  submitForm.fixAction = '';
  submitForm.comment = '';
  submitVisible.value = true;
};

const submitResult = async () => {
  if (!submitForm.fixAction.trim()) {
    ElMessage.warning('请填写处理措施');
    return;
  }
  if (!order.value?.id) {
    return;
  }
  const ok = await runAction(
    () =>
      service.submit(order.value!.id!, {
        rootCause: submitForm.rootCause || undefined,
        fixAction: submitForm.fixAction,
        comment: submitForm.comment || undefined,
      }),
    '处理结果已提交，等待复核',
  );
  if (ok) {
    submitVisible.value = false;
  }
};

const openVerify = (pass: boolean) => {
  verifyForm.pass = pass;
  verifyForm.verifyComment = order.value?.verifyComment || '';
  verifyVisible.value = true;
};

const submitVerify = async () => {
  if (!verifyForm.pass && !verifyForm.verifyComment.trim()) {
    ElMessage.warning('复核驳回时必须填写复核意见');
    return;
  }
  if (!order.value?.id) {
    return;
  }
  const ok = await runAction(
    () =>
      service.verify(order.value!.id!, {
        pass: verifyForm.pass,
        verifyComment: verifyForm.verifyComment || undefined,
      }),
    verifyForm.pass ? '复核通过，工单已关闭' : '复核驳回，工单已退回处理',
  );
  if (ok) {
    verifyVisible.value = false;
  }
};

const openSourceTask = () => {
  if (order.value?.sourceRefId) {
    router.push({ name: 'DataQualityTaskEdit', params: { id: order.value.sourceRefId } });
  }
};

const promptComment = async (title: string, placeholder: string): Promise<string | null> => {
  try {
    const result = await ElMessageBox.prompt(placeholder, title, {
      confirmButtonText: '确认',
      cancelButtonText: '取消',
      inputPlaceholder: '可填写说明',
      inputValidator: () => true,
    });
    return result.value || '';
  } catch {
    return null;
  }
};

const closeOrder = async () => {
  if (!order.value?.id) {
    return;
  }
  const comment = await promptComment('关闭工单', '确认关闭该质量工单吗？');
  if (comment == null) {
    return;
  }
  await runAction(() => service.close(order.value!.id!, { comment }), '工单已关闭');
};

const cancelOrder = async () => {
  if (!order.value?.id) {
    return;
  }
  const comment = await promptComment('取消工单', '请填写取消原因');
  if (comment == null) {
    return;
  }
  await runAction(() => service.cancel(order.value!.id!, { comment }), '工单已取消');
};

const reopenOrder = async () => {
  if (!order.value?.id) {
    return;
  }
  const comment = await promptComment('重新打开工单', '请说明重新打开的原因');
  if (comment == null) {
    return;
  }
  await runAction(() => service.reopen(order.value!.id!, { comment }), '工单已重新打开');
};
</script>

<style scoped>
.work-order-drawer-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.work-order-drawer-title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.work-order-no {
  font-weight: 600;
  font-size: 15px;
}

.work-order-drawer-body {
  min-height: 240px;
}

.work-order-headline {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 14px;
}

.work-order-title {
  margin: 0 0 8px;
  font-size: 18px;
  font-weight: 600;
  line-height: 1.4;
}

.work-order-subtitle {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.work-order-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  padding: 10px 12px;
  margin-bottom: 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-lighter);
}

.work-order-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.work-order-actions-readonly {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.work-order-ownership-alert {
  margin-bottom: 14px;
}

.work-order-descriptions {
  margin-bottom: 4px;
}

.work-order-asset {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.work-order-asset-name {
  font-weight: 500;
}

.work-order-asset-path {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.work-order-overdue {
  color: var(--el-color-danger);
  font-weight: 600;
}

.work-order-text {
  white-space: pre-wrap;
  line-height: 1.7;
  color: var(--el-text-color-regular);
}

.work-order-timeline {
  padding-left: 4px;
}

.work-order-log-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.work-order-log-action {
  font-weight: 600;
}

.work-order-log-operator {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.work-order-log-comment {
  margin-top: 4px;
  color: var(--el-text-color-regular);
  font-size: 13px;
  white-space: pre-wrap;
}

.verify-alert {
  margin-bottom: 14px;
}

.full-width {
  width: 100%;
}
</style>
