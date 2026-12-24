import { defineComponent, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import DataCompareService, { type IDataCompareTask } from './data-compare.service';
import DataSourceService from '@/entities/data-source/data-source.service';
import TaskOnlineModal from '@/components/TaskOnlineModal.vue';
import type { ITaskOnlineConfirmPayload } from '@/shared/model/task-dependency.model';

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

export default defineComponent({
  name: 'DataCompare',
  components: { TaskOnlineModal },
  setup() {
    const router = useRouter();
    const service = new DataCompareService();
    const dataSourceService = new DataSourceService();

    const tasks = ref<IDataCompareTask[]>([]);
    const search = ref('');
    const page = ref(1);
    const size = ref(20);
    const total = ref(0);
    const isFetching = ref(false);
    const executingId = ref<string | null>(null);
    const schedulingId = ref<string | null>(null);
    const dataSourceNames = ref<Record<string, string>>({});

    const scheduleModal = ref<any>(null);
    const scheduleTask = ref<IDataCompareTask | null>(null);
    const isScheduleSubmitting = ref(false);

    const instanceQueryId = ref('');

    const statusText = (status?: string | null) => (status ? (STATUS_LABELS[status] ?? status) : '-');

    const formatDate = (value?: string | number | null): string => {
      if (!value) return '';
      const date = new Date(value);
      if (Number.isNaN(date.getTime())) return '';
      const pad = (n: number) => String(n).padStart(2, '0');
      return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(
        date.getSeconds(),
      )}`;
    };

    const dataSourceLabel = (id?: string | null) => (id ? dataSourceNames.value[id] || id : '-');

    const isTaskRunning = (task: IDataCompareTask) =>
      task.lastStatus === 'APPENDING' ||
      task.lastStatus === 'RUNNING' ||
      task.lastResult?.status === 'APPENDING' ||
      task.lastResult?.status === 'RUNNING';

    const isScheduled = (task: IDataCompareTask) => task.status === 'ONLINE';

    const openResultPage = async (taskId?: string | null, instanceId?: string | null) => {
      const query: Record<string, string> = {};
      if (instanceId) {
        query.instanceId = instanceId;
      }
      await router.push({
        name: 'DataCompareResult',
        params: { id: taskId || 'unknown' },
        query,
      });
    };

    const loadDataSources = async () => {
      try {
        const res = await dataSourceService.retrieve({ page: 0, size: 2000, sort: ['id,asc'] });
        const names: Record<string, string> = {};
        (res.data || []).forEach((item: any) => {
          if (item.id) names[item.id] = item.name || item.id;
        });
        dataSourceNames.value = names;
      } catch {
        // 数据源名称加载失败不影响任务列表
      }
    };

    const retrieveTasks = async () => {
      isFetching.value = true;
      try {
        const res = await service.retrieve({
          page: page.value - 1,
          size: size.value,
          sort: ['updateTime,desc'],
          search: search.value || undefined,
        });
        tasks.value = res.data || [];
        total.value = Number(res.headers['x-total-count'] || 0);
      } catch (e: any) {
        ElMessage.error(e?.response?.data?.detail || e?.message || '加载数据比对任务失败');
      } finally {
        isFetching.value = false;
      }
    };

    const handlePageChange = (value: number) => {
      page.value = value;
      retrieveTasks();
    };

    const handleSizeChange = (value: number) => {
      size.value = value;
      page.value = 1;
      retrieveTasks();
    };

    const goEdit = (task: IDataCompareTask) => {
      router.push({ name: 'DataCompareEdit', params: { id: task.id } });
    };

    const executeTask = async (task: IDataCompareTask) => {
      if (!task.id) return;
      try {
        await ElMessageBox.confirm(`确定立即执行数据比对任务「${task.taskName}」吗？`, '立即执行', { type: 'warning' });
      } catch {
        return;
      }
      executingId.value = task.id;
      try {
        const result = await service.execute(task.id);
        ElMessage.success('数据比对任务已提交');
        await openResultPage(task.id, result.jobInstanceId || result.id);
      } catch (e: any) {
        ElMessage.error(e?.response?.data?.detail || e?.response?.data?.message || e?.message || '执行失败');
      } finally {
        executingId.value = null;
      }
    };

    const openSchedule = (task: IDataCompareTask) => {
      scheduleTask.value = task;
      scheduleModal.value?.show({ jobId: task.jobId || '', cron: task.cron || '' });
    };

    const confirmOnline = async (payload: ITaskOnlineConfirmPayload) => {
      if (!scheduleTask.value?.id) return;
      isScheduleSubmitting.value = true;
      try {
        await service.online(scheduleTask.value.id, payload.cron);
        ElMessage.success('任务已上线调度');
        scheduleModal.value?.hide();
        await retrieveTasks();
      } catch (e: any) {
        ElMessage.error(e?.response?.data?.detail || e?.message || '上线失败');
      } finally {
        isScheduleSubmitting.value = false;
      }
    };

    const offlineTask = async (task: IDataCompareTask) => {
      if (!task.id) return;
      try {
        await ElMessageBox.confirm(`确定要将比对任务「${task.taskName}」下线吗？下线后将取消定时调度。`, '下线确认', {
          confirmButtonText: '确认下线',
          cancelButtonText: '取消',
          type: 'warning',
        });
      } catch {
        return;
      }
      schedulingId.value = task.id;
      try {
        await service.offline(task.id);
        ElMessage.success('任务已下线');
        await retrieveTasks();
      } catch (e: any) {
        ElMessage.error(e?.response?.data?.detail || e?.message || '下线失败');
      } finally {
        schedulingId.value = null;
      }
    };

    const deleteTask = async (task: IDataCompareTask) => {
      if (!task.id) return;
      try {
        await ElMessageBox.confirm(`确定删除数据比对任务「${task.taskName}」吗？`, '删除确认', { type: 'warning' });
      } catch {
        return;
      }
      try {
        await service.delete(task.id);
        ElMessage.success('删除成功');
        retrieveTasks();
      } catch (e: any) {
        ElMessage.error(e?.response?.data?.detail || e?.message || '删除失败');
      }
    };

    const openResults = async (task: IDataCompareTask) => {
      await openResultPage(task.id, task.lastResult?.jobInstanceId || undefined);
    };

    const queryByInstanceId = async () => {
      const id = instanceQueryId.value.trim();
      if (!id) return;
      try {
        const result = await service.getResultByInstanceId(id);
        await openResultPage(result.taskId, result.jobInstanceId || result.id || id);
      } catch (e: any) {
        if (e?.response?.status === 404) {
          ElMessage.warning('未找到该执行实例 ID 对应的比对结果');
        } else {
          ElMessage.error(e?.response?.data?.detail || e?.message || '查询失败');
        }
      }
    };

    onMounted(async () => {
      await Promise.all([retrieveTasks(), loadDataSources()]);
    });

    return {
      tasks,
      search,
      page,
      size,
      total,
      isFetching,
      executingId,
      schedulingId,
      scheduleModal,
      scheduleTask,
      isScheduleSubmitting,
      instanceQueryId,
      dataSourceLabel,
      statusText,
      formatDate,
      isTaskRunning,
      isScheduled,
      retrieveTasks,
      handlePageChange,
      handleSizeChange,
      goEdit,
      executeTask,
      openSchedule,
      confirmOnline,
      offlineTask,
      openResults,
      deleteTask,
      queryByInstanceId,
    };
  },
});
