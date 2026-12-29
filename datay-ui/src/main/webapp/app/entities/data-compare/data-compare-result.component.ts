import { computed, defineComponent, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import axios from 'axios';
import { ElMessage } from 'element-plus';
import DataCompareService, {
  type CompensationDirection,
  type CompensationSelectionMode,
  type IDataCompareCompensation,
  type IDataCompareCompensationPreview,
  type IDataCompareCompensationRequest,
  type IDataCompareCompensationStatement,
  type IDataCompareResult,
  type IDataCompareTableResult,
  type IDataCompareTask,
} from './data-compare.service';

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

type DiffCategory = 'ONLY_LEFT' | 'ONLY_RIGHT' | 'VALUE_DIFF';

interface CategoryMeta {
  key: DiffCategory;
  label: string;
  shortLabel: string;
  description: string;
  emptyText: string;
  countField: 'onlyLeftCount' | 'onlyRightCount' | 'valueDiffCount';
}

const CATEGORIES: CategoryMeta[] = [
  {
    key: 'ONLY_LEFT',
    label: '左侧多出',
    shortLabel: '仅左侧存在',
    description: '左侧存在、右侧缺少的数据（右侧数据较少）。',
    emptyText: '该表没有左侧多出的数据',
    countField: 'onlyLeftCount',
  },
  {
    key: 'ONLY_RIGHT',
    label: '右侧多出',
    shortLabel: '仅右侧存在',
    description: '右侧存在、左侧缺少的数据（左侧数据较少）。',
    emptyText: '该表没有右侧多出的数据',
    countField: 'onlyRightCount',
  },
  {
    key: 'VALUE_DIFF',
    label: '内容差异',
    shortLabel: '字段值不同',
    description: '主键相同但字段值不同的数据，差异字段高亮显示。',
    emptyText: '该表没有内容差异数据',
    countField: 'valueDiffCount',
  },
];

const CATEGORY_MAP: Record<DiffCategory, CategoryMeta> = {
  ONLY_LEFT: CATEGORIES[0],
  ONLY_RIGHT: CATEGORIES[1],
  VALUE_DIFF: CATEGORIES[2],
};

const DIFF_TYPE_LABELS: Record<string, string> = {
  VALUE_DIFF: '字段值不同',
  ONLY_LEFT: '仅左侧存在',
  ONLY_RIGHT: '仅右侧存在',
  SAME: '一致',
};

const DIFF_TYPE_TAG_TYPES: Record<string, string> = {
  VALUE_DIFF: 'primary',
  ONLY_LEFT: 'danger',
  ONLY_RIGHT: 'warning',
  SAME: 'success',
};

const PREVIEW_LIMIT = 100;

export default defineComponent({
  name: 'DataCompareResultPage',
  setup() {
    const route = useRoute();
    const router = useRouter();
    const service = new DataCompareService();

    const task = ref<IDataCompareTask | null>(null);
    const results = ref<IDataCompareResult[]>([]);
    const activeResult = ref<IDataCompareResult | null>(null);
    const latestResultId = ref<string | null>(null);
    const isLoading = ref(false);
    const loadError = ref('');
    const downloadingResult = ref(false);
    const downloadingSummary = ref(false);

    const selectedTableIndex = ref(0);
    const activeCategory = ref<DiffCategory>('VALUE_DIFF');
    const categoryTouched = ref(false);

    const detailLoading = ref(false);
    const detailColumns = ref<string[]>([]);
    const detailRows = ref<Record<string, any>[]>([]);
    const detailTruncated = ref(false);
    const detailHint = ref('');
    const detailVersion = ref(0);
    let detailRequestSeq = 0;
    let syncingDetailSelection = false;

    const detailTableRef = ref<any>(null);
    const selectedDetailRows = ref<Record<string, any>[]>([]);
    const selectAllCategory = ref(false);

    const compensationDialogVisible = ref(false);
    const compensationLoading = ref(false);
    const compensationExecuting = ref(false);
    const compensationPreview = ref<IDataCompareCompensationPreview | null>(null);
    const compensationDirection = ref<CompensationDirection>('LEFT_TO_RIGHT');
    const compensationRecord = ref<IDataCompareCompensation | null>(null);
    const compensationError = ref('');
    const compensationRequestId = ref('');
    const deleteConfirmChecked = ref(false);
    let compensationPollTimer: number | null = null;

    const logDialogVisible = ref(false);
    const logContent = ref('');
    const currentLogResult = ref<IDataCompareResult | null>(null);
    let pollTimer: number | null = null;

    const taskName = computed(() => task.value?.taskName || activeResult.value?.taskName || String(route.params.id || ''));
    const isLatestResult = computed(() => Boolean(activeResult.value?.id) && activeResult.value?.id === latestResultId.value);
    const tables = computed<IDataCompareTableResult[]>(() => activeResult.value?.tables || []);
    const selectedTable = computed<IDataCompareTableResult | null>(
      () => tables.value.find(item => (item.index ?? 0) === selectedTableIndex.value) || tables.value[0] || null,
    );
    const hasDownloadableResult = computed<boolean>(() => {
      if (!activeResult.value) return false;
      if (tables.value.length > 1) {
        return tables.value.some(table => Boolean(table.resultPath));
      }
      return Boolean(selectedTable.value?.resultPath || activeResult.value.resultPath);
    });
    const hasDownloadableSummary = computed<boolean>(() => {
      if (!activeResult.value?.jobInstanceId) return false;
      if (tables.value.length > 1) {
        return tables.value.some(table => Boolean(table.summaryPath));
      }
      return Boolean(selectedTable.value?.summaryPath || activeResult.value.summaryPath);
    });
    const currentCategory = computed<CategoryMeta>(() => CATEGORY_MAP[activeCategory.value]);
    const summarySource = computed<any>(() => selectedTable.value || activeResult.value || null);

    const selectedTableFormat = computed<string>(() =>
      (selectedTable.value?.resultFormat || activeResult.value?.resultFormat || 'CSV').toUpperCase(),
    );
    const allowCompensation = computed<boolean>(
      () =>
        activeResult.value?.status === 'SUCCESSFUL' &&
        activeResult.value?.compareDetail !== false &&
        selectedTableFormat.value === 'CSV' &&
        Boolean(activeResult.value?.id) &&
        Boolean(selectedTable.value?.resultPath || activeResult.value?.resultPath),
    );
    const statusText = (status?: string | null) => (status ? (STATUS_LABELS[status] ?? status) : '-');

    const isTaskRunning = (result?: IDataCompareResult | null) => result?.status === 'APPENDING' || result?.status === 'RUNNING';

    const formatDate = (value?: string | number | null): string => {
      if (!value) return '';
      const date = new Date(value);
      if (Number.isNaN(date.getTime())) return '';
      const pad = (n: number) => String(n).padStart(2, '0');
      return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(
        date.getSeconds(),
      )}`;
    };

    const shortInstanceId = (id?: string | null) => (id ? (id.length > 16 ? `${id.slice(0, 8)}…${id.slice(-6)}` : id) : '-');

    const historyOptionLabel = (item: IDataCompareResult): string => {
      const time = formatDate(item.startTime || item.createTime) || '-';
      const diff = item.diffRowCount ?? '-';
      return `${time} · ${statusText(item.status)} · 差异 ${diff} · ${shortInstanceId(item.jobInstanceId)}`;
    };

    const categoryCount = (key: DiffCategory): number | null => {
      const source = summarySource.value;
      if (!source) return null;
      const value = source[CATEGORY_MAP[key].countField];
      return value == null ? null : Number(value);
    };

    const currentCategoryTotal = computed<number>(() => categoryCount(activeCategory.value) ?? 0);
    const selectedCompensationCount = computed<number>(() =>
      selectAllCategory.value ? currentCategoryTotal.value : selectedDetailRows.value.length,
    );
    const compensationTerminal = computed<boolean>(() => {
      const status = compensationRecord.value?.status;
      return status === 'SUCCESS' || status === 'PARTIAL_SUCCESS' || status === 'FAILED';
    });
    const canSubmitCompensation = computed<boolean>(
      () =>
        Boolean(compensationPreview.value) &&
        (compensationPreview.value?.statements || []).length > 0 &&
        !compensationLoading.value &&
        !compensationExecuting.value &&
        !compensationTerminal.value &&
        selectedCompensationCount.value > 0 &&
        (compensationPreview.value?.action !== 'DELETE' || deleteConfirmChecked.value),
    );

    const pickDefaultCategory = (table?: IDataCompareTableResult | null, result?: IDataCompareResult | null): DiffCategory => {
      const source: any = table || result;
      if (!source) return 'VALUE_DIFF';
      if ((source.valueDiffCount || 0) > 0) return 'VALUE_DIFF';
      const firstNonZero = CATEGORIES.find(item => (source[item.countField] || 0) > 0);
      return firstNonZero?.key || 'VALUE_DIFF';
    };

    const detailCellValue = (column: string, value: any): any => {
      if (column === 'diff_type' && value != null) {
        return DIFF_TYPE_LABELS[value] ?? value;
      }
      return value;
    };

    const diffTypeTagType = (value?: string | null): any => (value ? DIFF_TYPE_TAG_TYPES[value] || 'info' : 'info');

    const categoryTagType = (key: DiffCategory): any => {
      if (key === 'ONLY_LEFT') return 'danger';
      if (key === 'ONLY_RIGHT') return 'warning';
      return 'primary';
    };

    const MERGED_FIELD_PREFIX = 'field__';

    const isMergedField = (column: string): boolean => column.startsWith(MERGED_FIELD_PREFIX);

    const mergedFieldName = (column: string): string => column.substring(MERGED_FIELD_PREFIX.length);

    const normalizeCell = (value: any): string => (value == null ? '' : String(value));

    const displayCellValue = (value: any): any => (value == null || value === '' ? '-' : value);

    const isMergedFieldDiff = (row: Record<string, any>, column: string): boolean => {
      const field = mergedFieldName(column);
      return normalizeCell(row[`left__${field}`]) !== normalizeCell(row[`right__${field}`]);
    };

    const visibleColumns = computed<string[]>(() => {
      if (activeCategory.value === 'VALUE_DIFF') {
        const merged: string[] = [];
        const seenFields = new Set<string>();
        detailColumns.value.forEach(column => {
          if (column.startsWith('left__') || column.startsWith('right__')) {
            const field = column.startsWith('left__') ? column.substring(6) : column.substring(7);
            if (!seenFields.has(field)) {
              seenFields.add(field);
              merged.push(`${MERGED_FIELD_PREFIX}${field}`);
            }
          } else {
            merged.push(column);
          }
        });
        return merged;
      }
      if (activeCategory.value === 'ONLY_LEFT') {
        return detailColumns.value.filter(column => !column.startsWith('right__'));
      }
      if (activeCategory.value === 'ONLY_RIGHT') {
        return detailColumns.value.filter(column => !column.startsWith('left__'));
      }
      return detailColumns.value;
    });

    const detailColumnLabel = (column: string): string => {
      if (column === 'diff_type') return '差异类型';
      if (column.startsWith('key__')) return `主键（${column.substring(5)}）`;
      if (isMergedField(column)) return mergedFieldName(column);
      if (column.startsWith('left__')) {
        return `左侧·${column.substring(6)}`;
      }
      if (column.startsWith('right__')) {
        return `右侧·${column.substring(7)}`;
      }
      return column;
    };

    const clearDetailTableSelection = () => {
      syncingDetailSelection = true;
      try {
        detailTableRef.value?.clearSelection?.();
      } finally {
        syncingDetailSelection = false;
      }
    };

    const resetDetailSelection = () => {
      selectedDetailRows.value = [];
      selectAllCategory.value = false;
      clearDetailTableSelection();
    };

    const onDetailSelectionChange = (rows: Record<string, any>[]) => {
      if (syncingDetailSelection) return;
      selectedDetailRows.value = rows || [];
      if (selectedDetailRows.value.length > 0 && selectAllCategory.value) {
        selectAllCategory.value = false;
      }
    };

    watch(selectAllCategory, enabled => {
      if (!enabled) return;
      selectedDetailRows.value = [];
      clearDetailTableSelection();
    });

    const loadDetail = async (result: IDataCompareResult | null) => {
      const requestSeq = ++detailRequestSeq;
      detailColumns.value = [];
      detailRows.value = [];
      resetDetailSelection();
      detailTruncated.value = false;
      detailHint.value = '';
      detailLoading.value = false;
      if (!result) {
        detailHint.value = '暂无比对结果';
        return;
      }
      if (result.status !== 'SUCCESSFUL') {
        detailHint.value =
          result.status === 'FAILED' || result.status === 'TIMEOUT' ? '执行未成功，无差异明细' : '任务执行完成后可查看差异明细';
        return;
      }
      if (result.compareDetail === false) {
        detailHint.value = '本次仅比对记录数，未生成差异明细';
        return;
      }
      const table = selectedTable.value;
      if (!table) {
        detailHint.value = '无表比对结果';
        return;
      }
      const tableFormat = table.resultFormat || result.resultFormat;
      if ((tableFormat || '').toUpperCase() !== 'CSV') {
        detailHint.value = 'Parquet 格式请下载结果文件查看';
        return;
      }
      if (!result.id) {
        detailHint.value = '结果文件不存在';
        return;
      }
      detailLoading.value = true;
      try {
        const preview = await service.previewResult(result.id, PREVIEW_LIMIT, table.index ?? 0, activeCategory.value);
        if (requestSeq !== detailRequestSeq) {
          return;
        }
        detailColumns.value = preview.columns || [];
        const rowIds: number[] = preview.rowIds || [];
        detailRows.value = (preview.rows || []).map((row: Record<string, any>, index: number) => ({
          ...row,
          __compRowId: rowIds[index] ?? index + 1,
        }));
        detailTruncated.value = Boolean(preview.truncated);
        if (detailRows.value.length === 0) {
          detailHint.value = currentCategory.value.emptyText;
        }
      } catch (e: any) {
        if (requestSeq === detailRequestSeq) {
          detailHint.value = e?.response?.data?.detail || e?.message || '加载差异明细失败';
        }
      } finally {
        if (requestSeq === detailRequestSeq) {
          detailLoading.value = false;
        }
      }
    };

    watch(
      () => activeResult.value?.id,
      () => {
        selectedTableIndex.value = 0;
        categoryTouched.value = false;
        activeCategory.value = pickDefaultCategory(activeResult.value?.tables?.[0] || null, activeResult.value);
      },
    );

    watch(
      () => activeResult.value?.status,
      status => {
        if (status === 'SUCCESSFUL' && !categoryTouched.value) {
          activeCategory.value = pickDefaultCategory(selectedTable.value, activeResult.value);
        }
      },
    );

    watch([() => activeResult.value?.id, () => activeResult.value?.status, selectedTableIndex, activeCategory, detailVersion], () => {
      void loadDetail(activeResult.value);
    });

    const selectCategory = (key: DiffCategory) => {
      categoryTouched.value = true;
      activeCategory.value = key;
    };

    const selectTable = (index: number) => {
      if (index === selectedTableIndex.value) return;
      selectedTableIndex.value = index;
      categoryTouched.value = false;
      const table = tables.value.find(item => (item.index ?? 0) === index) || null;
      activeCategory.value = pickDefaultCategory(table, activeResult.value);
    };

    const applyActiveResult = (result: IDataCompareResult | null) => {
      activeResult.value = result;
      detailVersion.value += 1;
    };

    const selectHistoryResult = (instanceId: string) => {
      const row = results.value.find(item => (item.jobInstanceId || item.id) === instanceId);
      if (!row) return;
      applyActiveResult(row);
      ensurePolling();
      void router.replace({ query: { ...route.query, instanceId } });
    };

    const clearPolling = () => {
      if (pollTimer != null) {
        window.clearInterval(pollTimer);
        pollTimer = null;
      }
    };

    const ensurePolling = () => {
      clearPolling();
      if (!isTaskRunning(activeResult.value)) {
        return;
      }
      pollTimer = window.setInterval(async () => {
        const current = activeResult.value;
        if (!current) {
          clearPolling();
          return;
        }
        const currentId = current.jobInstanceId || current.id || '';
        const listTaskId = task.value?.id || current.taskId || String(route.params.id || '');
        try {
          let updated: IDataCompareResult | null = null;
          if (listTaskId && listTaskId !== 'unknown') {
            const res = await service.getResults(listTaskId, 0, 100);
            results.value = res.data || [];
            latestResultId.value = results.value[0]?.id || null;
            updated = results.value.find(item => (item.jobInstanceId || item.id) === currentId) || null;
          }
          if (!updated && currentId) {
            updated = await service.getResultByInstanceId(currentId);
            if (updated && !results.value.some(item => (item.jobInstanceId || item.id) === currentId)) {
              results.value = [updated, ...results.value];
            }
          }
          if (updated && activeResult.value && (activeResult.value.jobInstanceId || activeResult.value.id) === currentId) {
            activeResult.value = updated;
          }
          if (!updated || !isTaskRunning(updated)) {
            clearPolling();
          }
        } catch {
          // ignore polling failure
        }
      }, 3000);
    };

    const loadPage = async (preferredInstanceId?: string) => {
      isLoading.value = true;
      loadError.value = '';
      const routeTaskId = String(route.params.id || '');
      const queryInstanceId = typeof route.query.instanceId === 'string' ? route.query.instanceId : '';
      const targetInstanceId = preferredInstanceId || queryInstanceId;
      try {
        if (routeTaskId && routeTaskId !== 'unknown') {
          try {
            task.value = await service.find(routeTaskId);
          } catch {
            task.value = null;
          }
        }
        let list: IDataCompareResult[] = [];
        const listTaskId = task.value?.id || (routeTaskId !== 'unknown' ? routeTaskId : '');
        if (listTaskId) {
          try {
            const res = await service.getResults(listTaskId, 0, 100);
            list = res.data || [];
          } catch {
            list = [];
          }
        }
        let selected: IDataCompareResult | null = null;
        if (targetInstanceId) {
          selected = list.find(item => (item.jobInstanceId || item.id) === targetInstanceId) || null;
          if (!selected) {
            try {
              selected = await service.getResultByInstanceId(targetInstanceId);
            } catch (e) {
              if (targetInstanceId !== queryInstanceId) {
                throw e;
              }
            }
          }
        }
        if (!selected) {
          selected = list[0] || null;
        }
        if (selected && !task.value && selected.taskId) {
          try {
            task.value = await service.find(selected.taskId);
          } catch {
            // 任务可能已删除，仍展示已有结果
          }
        }
        results.value = list;
        if (selected && task.value?.id && results.value.length === 0) {
          try {
            const res = await service.getResults(task.value.id, 0, 100);
            results.value = res.data || [];
          } catch {
            results.value = [];
          }
        }
        if (selected && !results.value.some(item => (item.jobInstanceId || item.id) === (selected!.jobInstanceId || selected!.id))) {
          results.value = [selected, ...results.value];
        }
        latestResultId.value = results.value[0]?.id || null;
        if (!selected) {
          activeResult.value = null;
          loadError.value = task.value ? '该任务暂无执行结果' : '未找到任务或比对结果';
          clearPolling();
          return;
        }
        applyActiveResult(selected);
        ensurePolling();
      } catch (e: any) {
        loadError.value =
          e?.response?.status === 404
            ? '未找到该执行实例对应的比对结果'
            : e?.response?.data?.detail || e?.response?.data?.message || e?.message || '加载比对结果失败';
      } finally {
        isLoading.value = false;
      }
    };

    const refresh = async () => {
      const currentId = activeResult.value?.jobInstanceId || activeResult.value?.id;
      await loadPage(currentId);
    };

    const goBack = () => {
      router.push({ name: 'DataCompare' });
    };

    const downloadResult = async (result: IDataCompareResult, table?: IDataCompareTableResult) => {
      downloadingResult.value = true;
      try {
        if (!table && (result.tables || []).length > 1) {
          await service.downloadAllResultFiles(result);
        } else {
          await service.downloadResultFile(result, table || selectedTable.value || undefined);
        }
      } catch (e: any) {
        ElMessage.error(e?.response?.data?.detail || e?.message || '下载差异文件失败');
      } finally {
        downloadingResult.value = false;
      }
    };

    const downloadSummary = async (result: IDataCompareResult, table?: IDataCompareTableResult) => {
      if (!result.jobInstanceId) return;
      downloadingSummary.value = true;
      try {
        if (!table && (result.tables || []).length > 1) {
          await service.downloadAllSummaryFiles(result.jobInstanceId);
        } else {
          await service.downloadSummaryFile(result.jobInstanceId, table || selectedTable.value || undefined);
        }
      } catch (e: any) {
        ElMessage.error(e?.response?.data?.detail || e?.message || '下载汇总文件失败');
      } finally {
        downloadingSummary.value = false;
      }
    };

    const loadLog = async () => {
      const result = currentLogResult.value;
      if (!result?.jobId || !result?.instanceCode) return;
      try {
        const res = await axios.get('api/worker/log', {
          params: {
            jobCode: result.jobId,
            jobInstanceCode: result.instanceCode,
            offset: 0,
            maxSize: 10 * 1024 * 1024,
          },
        });
        logContent.value = res.data?.success ? res.data.content || '' : res.data?.message || '加载日志失败';
      } catch (e: any) {
        logContent.value = e?.response?.data?.message || e?.message || '加载日志失败';
      }
    };

    const openLog = (result: IDataCompareResult) => {
      currentLogResult.value = result;
      logContent.value = '';
      logDialogVisible.value = true;
      loadLog();
    };

    const refreshLog = () => loadLog();

    const ACTION_LABELS: Record<string, string> = { INSERT: '插入', UPDATE: '更新', DELETE: '删除' };
    const COMPENSATION_STATUS_LABELS: Record<string, string> = {
      PENDING: '等待执行',
      RUNNING: '执行中',
      SUCCESS: '执行成功',
      PARTIAL_SUCCESS: '部分成功',
      FAILED: '执行失败',
    };
    const COMPENSATION_STATUS_TAG_TYPES: Record<string, string> = {
      PENDING: 'info',
      RUNNING: 'warning',
      SUCCESS: 'success',
      PARTIAL_SUCCESS: 'warning',
      FAILED: 'danger',
    };

    const actionLabel = (action?: string | null) => (action ? (ACTION_LABELS[action] ?? action) : '-');
    const compensationStatusLabel = (status?: string | null) => (status ? (COMPENSATION_STATUS_LABELS[status] ?? status) : '-');
    const compensationStatusTagType = (status?: string | null) => (status ? COMPENSATION_STATUS_TAG_TYPES[status] || 'info' : 'info');

    const compensationProcessedCount = computed<number>(() => {
      const record = compensationRecord.value;
      if (!record) return 0;
      return (record.successCount || 0) + (record.skippedCount || 0) + (record.failedCount || 0);
    });

    const compensationProgressPercent = computed<number>(() => {
      const total = compensationRecord.value?.totalCount || 0;
      if (total <= 0) return compensationTerminal.value ? 100 : 0;
      return Math.min(100, Math.round((compensationProcessedCount.value / total) * 100));
    });

    const formatParamValue = (value: any): string => {
      if (value == null) return 'NULL';
      if (typeof value === 'object') return JSON.stringify(value);
      const text = String(value);
      return text.length > 160 ? `${text.slice(0, 160)}…` : text;
    };

    const statementParamsText = (statement: IDataCompareCompensationStatement): string => {
      const params = statement.parameters || [];
      if (!params.length) return '无参数';
      return params.map(param => `${param.name ?? '?'}=${formatParamValue(param.value)}`).join(', ');
    };

    const buildCompensationPayload = (): IDataCompareCompensationRequest | null => {
      if (!activeResult.value?.id || !selectedTable.value) return null;
      const selectionMode: CompensationSelectionMode = selectAllCategory.value ? 'ALL' : 'ROWS';
      const rowIds =
        selectionMode === 'ROWS'
          ? selectedDetailRows.value.map(row => Number(row.__compRowId)).filter(id => Number.isFinite(id) && id > 0)
          : [];
      return {
        tableIndex: selectedTable.value.index ?? 0,
        diffType: activeCategory.value,
        direction: compensationDirection.value,
        selectionMode,
        rowIds,
      };
    };

    const clearCompensationPolling = () => {
      if (compensationPollTimer != null) {
        window.clearInterval(compensationPollTimer);
        compensationPollTimer = null;
      }
    };

    const pollCompensation = (recordId: string) => {
      clearCompensationPolling();
      const resultId = activeResult.value?.id;
      if (!resultId) return;
      compensationPollTimer = window.setInterval(async () => {
        try {
          const latest = await service.getCompensation(resultId, recordId);
          compensationRecord.value = latest;
          const status = latest.status;
          if (status === 'SUCCESS' || status === 'PARTIAL_SUCCESS' || status === 'FAILED') {
            clearCompensationPolling();
            compensationExecuting.value = false;
            if (status === 'SUCCESS') {
              ElMessage.success(latest.message || '数据补偿执行完成');
            } else if (status === 'PARTIAL_SUCCESS') {
              ElMessage.warning(latest.message || '数据补偿部分成功');
            } else {
              ElMessage.error(latest.message || '数据补偿执行失败');
            }
          }
        } catch (e: any) {
          compensationError.value = e?.response?.data?.detail || e?.message || '查询补偿进度失败';
        }
      }, 1500);
    };

    const loadCompensationPreview = async () => {
      const resultId = activeResult.value?.id;
      const payload = buildCompensationPayload();
      if (!resultId || !payload) return;
      compensationLoading.value = true;
      compensationError.value = '';
      compensationPreview.value = null;
      try {
        compensationPreview.value = await service.previewCompensation(resultId, payload);
      } catch (e: any) {
        compensationError.value = e?.response?.data?.detail || e?.response?.data?.message || e?.message || '加载补偿预览失败';
      } finally {
        compensationLoading.value = false;
      }
    };

    const generateRequestId = (): string => `cmp-${Date.now()}-${Math.random().toString(36).slice(2, 12)}`;

    const openCompensationDialog = () => {
      if (!allowCompensation.value) {
        ElMessage.warning('当前结果不支持数据补偿');
        return;
      }
      if (selectedCompensationCount.value <= 0) {
        ElMessage.warning('请先选择需要补偿的差异数据');
        return;
      }
      clearCompensationPolling();
      compensationDirection.value = 'LEFT_TO_RIGHT';
      compensationRecord.value = null;
      compensationError.value = '';
      compensationPreview.value = null;
      compensationExecuting.value = false;
      compensationRequestId.value = generateRequestId();
      deleteConfirmChecked.value = false;
      compensationDialogVisible.value = true;
      void loadCompensationPreview();
    };

    const submitCompensation = async () => {
      const resultId = activeResult.value?.id;
      const payload = buildCompensationPayload();
      if (!resultId || !payload || !canSubmitCompensation.value) return;
      compensationExecuting.value = true;
      compensationError.value = '';
      try {
        const record = await service.executeCompensation(resultId, { ...payload, requestId: compensationRequestId.value });
        compensationRecord.value = record;
        if (record.status === 'SUCCESS' || record.status === 'PARTIAL_SUCCESS' || record.status === 'FAILED') {
          compensationExecuting.value = false;
        } else if (record.id) {
          pollCompensation(record.id);
        } else {
          compensationExecuting.value = false;
        }
      } catch (e: any) {
        compensationExecuting.value = false;
        compensationError.value = e?.response?.data?.detail || e?.response?.data?.message || e?.message || '提交数据补偿失败';
      }
    };

    const handleCompensationClose = (done: () => void) => {
      if (compensationExecuting.value) {
        ElMessage.warning('补偿正在执行中，请等待执行完成');
        return;
      }
      done();
    };

    const onCompensationDialogClosed = () => {
      clearCompensationPolling();
      compensationLoading.value = false;
    };

    watch(compensationDirection, () => {
      if (!compensationDialogVisible.value || compensationExecuting.value || compensationRecord.value) return;
      deleteConfirmChecked.value = false;
      void loadCompensationPreview();
    });

    onMounted(async () => {
      await loadPage();
    });

    onUnmounted(() => {
      clearPolling();
      clearCompensationPolling();
    });

    return {
      CATEGORIES,
      task,
      taskName,
      results,
      activeResult,
      latestResultId,
      isLoading,
      loadError,
      selectedTableIndex,
      selectedTable,
      hasDownloadableResult,
      hasDownloadableSummary,
      downloadingResult,
      downloadingSummary,
      activeCategory,
      currentCategory,
      detailLoading,
      detailRows,
      detailTruncated,
      detailHint,
      visibleColumns,
      detailTableRef,
      selectedDetailRows,
      selectAllCategory,
      allowCompensation,
      currentCategoryTotal,
      selectedCompensationCount,
      compensationDialogVisible,
      compensationLoading,
      compensationExecuting,
      compensationPreview,
      compensationDirection,
      compensationRecord,
      compensationError,
      deleteConfirmChecked,
      compensationTerminal,
      canSubmitCompensation,
      compensationProcessedCount,
      compensationProgressPercent,
      actionLabel,
      compensationStatusLabel,
      compensationStatusTagType,
      statementParamsText,
      onDetailSelectionChange,
      openCompensationDialog,
      submitCompensation,
      handleCompensationClose,
      onCompensationDialogClosed,
      logDialogVisible,
      logContent,
      isLatestResult,
      statusText,
      isTaskRunning,
      formatDate,
      historyOptionLabel,
      categoryCount,
      categoryTagType,
      diffTypeTagType,
      detailColumnLabel,
      detailCellValue,
      isMergedField,
      mergedFieldName,
      isMergedFieldDiff,
      displayCellValue,
      selectCategory,
      selectTable,
      selectHistoryResult,
      refresh,
      goBack,
      downloadResult,
      downloadSummary,
      openLog,
      refreshLog,
    };
  },
});
