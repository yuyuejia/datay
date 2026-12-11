import { type Ref, computed, defineComponent, inject, onMounted, onUnmounted, ref, watch } from 'vue';

import ExecutionLoadPanel from './ExecutionLoadPanel.vue';
import JobInstanceService from './job-instance.service';
import SyncProgressPanel from '@/components/SyncProgressPanel.vue';
import { createSyncProgressParser, parseSyncProgress, type SyncProgressState } from '@/shared/job/sync-progress';
import { type IJobInstance } from '@/shared/model/job-instance.model';
import { useDateFormat } from '@/shared/composables';
import { useAlertService } from '@/shared/alert/alert.service';
import { jobTypeLabel } from '@/shared/job/job-type';

export default defineComponent({
  name: 'JobInstance',
  components: { ExecutionLoadPanel, SyncProgressPanel },
  setup() {
    const dateFormat = useDateFormat();
    const jobInstanceService = inject('jobInstanceService', () => new JobInstanceService());
    const alertService = inject('alertService', () => useAlertService(), true);
    const loadPanel = ref<{ reload?: () => Promise<void> } | null>(null);

    const itemsPerPage = ref(20);
    const queryCount: Ref<number> = ref(null);
    const page: Ref<number> = ref(1);
    const propOrder = ref('createTime');
    const reverse = ref(true);
    const totalItems = ref(0);

    const jobInstances: Ref<IJobInstance[]> = ref([]);

    const isFetching = ref(false);

    // 时间范围过滤：按任务实例创建时间筛选，值为空表示不过滤
    const timeRange = ref<[Date, Date] | null>(null);

    // 状态过滤：值为空表示不过滤
    const statusFilter = ref('');
    const statusOptions = [
      { value: 'FAILED', label: '失败' },
      { value: 'RUNNING', label: '运行中' },
      { value: 'APPENDING', label: '等待中' },
      { value: 'WAITING', label: '等待依赖' },
      { value: 'SUCCESSFUL', label: '成功' },
      { value: 'TIMEOUT', label: '超时' },
      { value: 'INTERRUPTED', label: '已中断' },
    ];

    // 新增：日志相关状态
    const logContent = ref('');
    const isLogLoading = ref(false);
    const logEntity = ref<any>(null);
    const currentLogInstance: Ref<IJobInstance> = ref<IJobInstance>({});
    const logOffset = ref(0);
    const hasMoreLog = ref(false);
    const logFileSize = ref(0);
    const logAutoRefresh = ref(false);
    const LOG_AUTO_REFRESH_INTERVAL_MS = 3000;
    let logAutoRefreshTimer: ReturnType<typeof setInterval> | null = null;
    let logRefreshing = false;

    // 新增：DAG 子任务日志相关状态
    interface SubTaskLog {
      instance: IJobInstance;
      content: string;
      loading: boolean;
      depth: number;
      offset: number;
      syncProgress: SyncProgressState | null;
    }
    const isDagLog = ref(false);
    const subTaskLogs: Ref<SubTaskLog[]> = ref([]);
    const activeSubTaskPanels = ref<string[]>([]);

    const TERMINAL_STATUSES = ['SUCCESSFUL', 'FAILED', 'TIMEOUT', 'INTERRUPTED'];
    const isLogTerminal = computed(() => TERMINAL_STATUSES.includes((currentLogInstance.value?.status || '').toUpperCase()));
    const syncProgress = ref<SyncProgressState | null>(null);
    const syncProgressParser = createSyncProgressParser();

    const stopLogAutoRefresh = () => {
      if (logAutoRefreshTimer) {
        clearInterval(logAutoRefreshTimer);
        logAutoRefreshTimer = null;
      }
      logAutoRefresh.value = false;
    };

    const resetSyncProgress = () => {
      syncProgressParser.reset();
      syncProgress.value = null;
    };

    const consumeSyncProgress = (chunk: string | null | undefined) => {
      if (!chunk) {
        return;
      }
      syncProgress.value = syncProgressParser.consume(chunk);
    };

    const flushSyncProgress = () => {
      if (!syncProgress.value) {
        return;
      }
      syncProgress.value = syncProgressParser.consume('\n');
    };

    // 新增：终止任务相关状态
    const stopEntity = ref<any>(null);
    const currentStopInstance: Ref<IJobInstance> = ref<IJobInstance>({});

    const clear = () => {
      page.value = 1;
    };

    // 可终止的任务状态：运行中、启动中，以及尚未开始执行的等待/排队状态
    const STOPPABLE_STATUSES = ['RUNNING', 'STARTING'];
    const canStop = (status?: string | null): boolean => {
      const normalized = status?.toUpperCase();
      return normalized != null && STOPPABLE_STATUSES.includes(normalized);
    };

    // 新增：状态标签类型映射（成功绿、失败红、终止黄、其他灰）
    const getStatusType = (status?: string | null): 'success' | 'danger' | 'warning' | 'info' => {
      const normalized = status?.toUpperCase();
      switch (normalized) {
        case 'SUCCESSFUL':
        case 'SUCCESS':
          return 'success';
        case 'FAILED':
          return 'danger';
        case 'INTERRUPTED':
        case 'STOPPED':
        case 'KILLED':
        case 'TERMINATED':
          return 'warning';
        default:
          return 'info';
      }
    };

    const sort = (): Array<any> => {
      const result = [`${propOrder.value},${reverse.value ? 'desc' : 'asc'}`];
      if (propOrder.value !== 'id') {
        result.push('id');
      }
      return result;
    };

    const retrieveJobInstances = async () => {
      isFetching.value = true;
      try {
        const paginationQuery: any = {
          page: page.value - 1,
          size: itemsPerPage.value,
          sort: sort(),
        };
        if (statusFilter.value) {
          paginationQuery.status = statusFilter.value;
        }
        if (timeRange.value && timeRange.value.length === 2) {
          const [start, end] = timeRange.value;
          if (start && end) {
            paginationQuery.startTime = new Date(start).getTime();
            paginationQuery.endTime = new Date(end).getTime();
          }
        }
        const res = await jobInstanceService().retrieve(paginationQuery);
        totalItems.value = Number(res.headers['x-total-count']);
        queryCount.value = totalItems.value;
        jobInstances.value = res.data;
      } catch (err) {
        alertService.showHttpError(err.response);
      } finally {
        isFetching.value = false;
      }
    };

    const handleSyncList = () => {
      retrieveJobInstances();
      loadPanel.value?.reload?.();
    };

    onMounted(async () => {
      await retrieveJobInstances();
    });

    onUnmounted(() => {
      stopLogAutoRefresh();
    });

    const removeId: Ref<string> = ref(null);
    const removeEntity = ref<any>(null);
    const prepareRemove = (instance: IJobInstance) => {
      removeId.value = instance.id;
      removeEntity.value.show();
    };
    const closeDialog = () => {
      removeEntity.value.hide();
    };
    const removeJobInstance = async () => {
      try {
        await jobInstanceService().delete(removeId.value);
        const message = `A JobInstance is deleted with identifier ${removeId.value}`;
        alertService.showInfo(message, { variant: 'danger' });
        removeId.value = null;
        retrieveJobInstances();
        loadPanel.value?.reload?.();
        closeDialog();
      } catch (error) {
        alertService.showHttpError(error.response);
      }
    };

    // 新增：准备终止任务
    const prepareStopJobInstance = (instance: IJobInstance) => {
      currentStopInstance.value = instance;
      stopEntity.value.show();
    };
    // 新增：终止任务实例
    const stopJobInstance = async () => {
      const instance = currentStopInstance.value;
      if (!instance?.instanceCode) {
        alertService.showWarning('任务实例编码为空，无法终止');
        return;
      }

      try {
        const result = await jobInstanceService().stopJobInstance(instance.instanceCode);
        if (result?.success === false) {
          alertService.showWarning(result.message || '任务实例已结束，无需终止');
          closeStopDialog();
          return;
        }
        const message = result?.message || `任务实例 ${instance.instanceCode} 已成功终止`;
        alertService.showInfo(message, { variant: 'success' });
        retrieveJobInstances(); // 刷新列表
        loadPanel.value?.reload?.();
        closeStopDialog();
      } catch (error) {
        alertService.showHttpError(error.response);
      }
    };
    // 新增：关闭终止对话框
    const closeStopDialog = () => {
      stopEntity.value.hide();
      currentStopInstance.value = null;
    };

    // 新增：准备查看日志
    const prepareViewLog = async (instance: IJobInstance) => {
      stopLogAutoRefresh();
      currentLogInstance.value = instance;
      logContent.value = '';
      logOffset.value = 0;
      hasMoreLog.value = false;
      logFileSize.value = 0;
      subTaskLogs.value = [];
      activeSubTaskPanels.value = [];
      resetSyncProgress();

      // DAG 编排任务的日志按各子任务分别展示
      isDagLog.value = (instance.type || '').toUpperCase() === 'DAG';

      logEntity.value.show();

      try {
        if (isDagLog.value) {
          await loadSubTaskLogs(instance);
          // 兼容历史数据：DAG 实例没有子任务记录时，回退为聚合日志展示
          if (subTaskLogs.value.length === 0) {
            isDagLog.value = false;
            await loadLogContent();
          }
        } else {
          await loadLogContent();
        }
      } catch (error) {
        alertService.showHttpError(error.response);
      }

      logAutoRefresh.value = !isLogTerminal.value;
      if (logAutoRefresh.value) {
        startLogAutoRefresh();
      }
    };

    // 新增：加载 DAG 所有子任务实例（含嵌套子编排的后代实例）并逐个加载日志
    const loadSubTaskLogs = async (instance?: IJobInstance) => {
      const target = instance || currentLogInstance.value;
      if (!target?.instanceCode) return;

      isLogLoading.value = true;
      try {
        const subs = await jobInstanceService().getSubInstances(target.instanceCode, true);
        const items: SubTaskLog[] = (subs || []).map(sub => ({
          instance: sub,
          content: '',
          loading: true,
          depth: 0,
          offset: 0,
          syncProgress: null,
        }));
        const byInstanceCode = new Map<string, SubTaskLog>();
        items.forEach(item => {
          if (item.instance.instanceCode) {
            byInstanceCode.set(item.instance.instanceCode, item);
          }
        });
        const depthCache = new Map<string, number>();
        const resolveDepth = (item: SubTaskLog): number => {
          const instanceCode = item.instance.instanceCode;
          if (instanceCode && depthCache.has(instanceCode)) {
            return depthCache.get(instanceCode)!;
          }
          let depth = 0;
          let parentCode = item.instance.parentInstanceCode || '';
          const guard = new Set<string>();
          while (parentCode && parentCode !== target.instanceCode && !guard.has(parentCode)) {
            guard.add(parentCode);
            const parent = byInstanceCode.get(parentCode);
            if (!parent) {
              break;
            }
            depth += 1;
            parentCode = parent.instance.parentInstanceCode || '';
          }
          if (instanceCode) {
            depthCache.set(instanceCode, depth);
          }
          return depth;
        };
        items.forEach(item => {
          item.depth = resolveDepth(item);
        });
        subTaskLogs.value = items;
        // 默认不展开任何子任务，由用户按需点击查看（prepareViewLog 已重置展开项，刷新时保留当前展开状态）
        await Promise.all(subTaskLogs.value.map(item => loadSubTaskLog(item)));
      } catch (error) {
        alertService.showHttpError(error.response);
      } finally {
        isLogLoading.value = false;
      }
    };

    // 新增：加载单个子任务日志
    const loadSubTaskLog = async (item: SubTaskLog, silent = false) => {
      if (!silent) {
        item.loading = true;
      }
      try {
        const logData = await jobInstanceService().getTaskLog(item.instance.jobCode, item.instance.instanceCode, item.offset || 0);
        if (logData?.success) {
          item.content += logData.content || '';
          item.offset = Number(logData.newOffset ?? item.offset ?? 0);
          item.syncProgress = parseSyncProgress(item.content);
        } else if (!silent) {
          item.content = logData?.message || '';
          item.syncProgress = parseSyncProgress(item.content);
        }
      } catch (error) {
        if (!silent) {
          item.content = '日志加载失败';
          item.syncProgress = parseSyncProgress(item.content);
        }
      } finally {
        item.loading = false;
      }
    };

    const refreshSubTaskLogs = async () => {
      const target = currentLogInstance.value;
      if (target?.instanceCode) {
        try {
          const subs = await jobInstanceService().getSubInstances(target.instanceCode, true);
          const byInstanceCode = new Map((subs || []).map(sub => [sub.instanceCode, sub]));
          subTaskLogs.value.forEach(item => {
            const latest = item.instance.instanceCode ? byInstanceCode.get(item.instance.instanceCode) : null;
            if (latest) {
              item.instance = { ...item.instance, ...latest };
            }
          });
        } catch {
          // 状态刷新失败不影响日志增量刷新
        }
      }
      await Promise.all(subTaskLogs.value.map(item => loadSubTaskLog(item, true)));
    };

    // 新增：刷新日志（DAG 重新加载所有子任务，普通任务继续增量加载）
    const refreshLog = async () => {
      if (logRefreshing) {
        return;
      }
      logRefreshing = true;
      try {
        if (isDagLog.value) {
          await loadSubTaskLogs();
        } else {
          await loadLogContent();
        }
      } finally {
        logRefreshing = false;
      }
    };

    // 新增：加载日志内容
    const loadLogContent = async (silent = false) => {
      if (!currentLogInstance.value) return;

      if (!silent) {
        isLogLoading.value = true;
      }
      try {
        const logData = await jobInstanceService().getTaskLog(
          currentLogInstance.value.jobCode,
          currentLogInstance.value.instanceCode,
          logOffset.value,
        );

        if (logData.success) {
          logContent.value += logData.content || '';
          logOffset.value = logData.newOffset;
          hasMoreLog.value = logData.hasMore;
          consumeSyncProgress(logData.content);
          if (!logData.hasMore && TERMINAL_STATUSES.includes((currentLogInstance.value?.status || '').toUpperCase())) {
            flushSyncProgress();
          }
        } else if (!silent) {
          alertService.showInfo(logData.message, { variant: 'warning' });
        }
      } catch (error) {
        if (!silent) {
          alertService.showHttpError(error.response);
        }
      } finally {
        if (!silent) {
          isLogLoading.value = false;
        }
      }
    };

    // 新增：加载更多日志
    const loadMoreLog = async () => {
      await loadLogContent();
      // if (hasMoreLog.value) {
      //   await loadLogContent();
      // }
    };

    const refreshLogSilently = async () => {
      if (isDagLog.value) {
        await refreshSubTaskLogs();
      } else {
        await loadLogContent(true);
      }
    };

    const checkLogFinished = async (): Promise<boolean> => {
      const instance = currentLogInstance.value;
      if (!instance?.id) {
        return false;
      }
      try {
        const latest = await jobInstanceService().find(instance.id);
        if (latest) {
          currentLogInstance.value = { ...instance, ...latest };
        }
        return TERMINAL_STATUSES.includes((latest?.status || instance.status || '').toUpperCase());
      } catch {
        return false;
      }
    };

    const refreshLogTick = async () => {
      if (logRefreshing) {
        return;
      }
      logRefreshing = true;
      try {
        await refreshLogSilently();
        const finished = await checkLogFinished();
        if (finished) {
          await refreshLogSilently();
          stopLogAutoRefresh();
        }
      } finally {
        logRefreshing = false;
      }
    };

    const startLogAutoRefresh = () => {
      stopLogAutoRefresh();
      logAutoRefresh.value = true;
      logAutoRefreshTimer = setInterval(() => {
        void refreshLogTick();
      }, LOG_AUTO_REFRESH_INTERVAL_MS);
    };

    const handleLogAutoRefreshChange = (enabled: boolean) => {
      if (enabled) {
        startLogAutoRefresh();
      } else {
        stopLogAutoRefresh();
      }
    };

    // 新增：关闭日志对话框
    const closeLogDialog = () => {
      stopLogAutoRefresh();
      logRefreshing = false;
      logEntity.value.hide();
      currentLogInstance.value = null;
      logContent.value = '';
      logOffset.value = 0;
      hasMoreLog.value = false;
      logFileSize.value = 0;
      isDagLog.value = false;
      subTaskLogs.value = [];
      activeSubTaskPanels.value = [];
      resetSyncProgress();
    };

    // 新增：复制日志内容到剪贴板
    const copyLogToClipboard = () => {
      navigator.clipboard
        .writeText(logContent.value)
        .then(() => {
          alertService.showInfo('日志内容已复制到剪贴板', { variant: 'success' });
        })
        .catch(() => {
          alertService.showInfo('复制失败，请手动选择文本复制', { variant: 'warning' });
        });
    };

    // 新增：下载日志文件
    const downloadLog = () => {
      let content: string;
      let fileName: string;
      if (isDagLog.value) {
        content = subTaskLogs.value
          .map(
            sub =>
              `${'  '.repeat(sub.depth || 0)}===== ${sub.instance.jobName} (${sub.instance.instanceCode}) [${sub.instance.status}] =====\n${
                sub.content || ''
              }`,
          )
          .join('\n\n');
        fileName = `dag-log-${currentLogInstance.value.instanceCode}.txt`;
      } else {
        content = logContent.value;
        fileName = `job-log-${currentLogInstance.value.jobCode}-${currentLogInstance.value.instanceCode}.txt`;
      }
      if (!content) return;

      const blob = new Blob([content], { type: 'text/plain' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = fileName;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
    };

    const changeOrder = (newOrder: string) => {
      if (propOrder.value === newOrder) {
        reverse.value = !reverse.value;
      } else {
        reverse.value = false;
      }
      propOrder.value = newOrder;
    };

    // 新增：el-table 排序事件处理
    // const handleSortChange = (sortInfo: any) => {
    //   if (sortInfo.prop) {
    //     propOrder.value = sortInfo.prop;
    //     reverse.value = sortInfo.order === 'descending';
    //     retrieveJobInstances();
    //   }
    // };
    const handleSortChange = (column: { prop: string; order: 'ascending' | 'descending' | null }) => {
      if (column.prop && column.order) {
        if (column.order === 'ascending') {
          reverse.value = false;
        } else {
          reverse.value = true;
        }
        propOrder.value = column.prop;
      }
    };

    // 新增：日期时间格式化函数
    const formatDateTime = (timestamp: number | string): string => {
      if (!timestamp) return '';

      // 如果是字符串，尝试转换为数字
      const timeValue = typeof timestamp === 'string' ? parseInt(timestamp, 10) : timestamp;

      // 检查是否为有效的时间戳
      if (isNaN(timeValue) || timeValue <= 0) return '';

      try {
        const date = new Date(timeValue);
        // 检查日期是否有效
        if (isNaN(date.getTime())) return '';

        const year = date.getFullYear();
        const month = String(date.getMonth() + 1).padStart(2, '0');
        const day = String(date.getDate()).padStart(2, '0');
        const hours = String(date.getHours()).padStart(2, '0');
        const minutes = String(date.getMinutes()).padStart(2, '0');
        const seconds = String(date.getSeconds()).padStart(2, '0');

        return `${year}-${month}-${day} ${hours}:${minutes}:${seconds}`;
      } catch (error) {
        console.error('日期格式化错误:', error);
        return '';
      }
    };

    // Whenever order changes, reset the pagination
    watch([propOrder, reverse, itemsPerPage], async () => {
      if (page.value === 1) {
        // first page, retrieve new data
        await retrieveJobInstances();
      } else {
        // reset the pagination
        clear();
      }
    });

    // Whenever page changes, switch to the new page.
    watch(page, async () => {
      await retrieveJobInstances();
    });

    // 状态过滤变化时，回到第一页重新查询
    const handleStatusFilterChange = async () => {
      if (page.value === 1) {
        await retrieveJobInstances();
      } else {
        clear();
      }
    };

    // 时间范围变化时，回到第一页重新查询
    const handleTimeRangeChange = async () => {
      if (page.value === 1) {
        await retrieveJobInstances();
      } else {
        clear();
      }
    };

    return {
      loadPanel,
      jobInstances,
      handleSyncList,
      isFetching,
      retrieveJobInstances,
      clear,
      statusFilter,
      statusOptions,
      handleStatusFilterChange,
      timeRange,
      handleTimeRangeChange,
      ...dateFormat,
      removeId,
      removeEntity,
      prepareRemove,
      closeDialog,
      removeJobInstance,
      itemsPerPage,
      queryCount,
      page,
      propOrder,
      reverse,
      totalItems,
      changeOrder,
      // 新增：日志相关方法和状态
      logContent,
      isLogLoading,
      logEntity,
      currentLogInstance,
      hasMoreLog,
      logFileSize,
      logAutoRefresh,
      isLogTerminal,
      syncProgress,
      prepareViewLog,
      loadMoreLog,
      refreshLog,
      handleLogAutoRefreshChange,
      closeLogDialog,
      copyLogToClipboard,
      downloadLog,
      // 新增：DAG 子任务日志相关状态
      isDagLog,
      subTaskLogs,
      activeSubTaskPanels,
      handleSortChange,
      formatDateTime,
      jobTypeLabel,
      getStatusType,
      canStop,
      prepareStopJobInstance,
      stopJobInstance,
      closeStopDialog,
      stopEntity,
      currentStopInstance,
    };
  },
});
