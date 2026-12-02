import { type Ref, computed, defineComponent, inject, nextTick, onActivated, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';

import { useAlertService } from '@/shared/alert/alert.service';
import { useDateFormat } from '@/shared/composables';
import CronExpressionSelector from '@/components/CronExpressionSelector.vue';
import DataSourceSelector from '@/components/DataSourceSelector.vue';
import DatasetService from '@/shared/dataset/dataset.service';
import DataApiService from '@/entities/data-api/data-api.service';
import ETLTaskDirectoryService from '@/entities/etl-task/etl-task-directory.service';
import { ETLTaskDirectory, type IETLTaskDirectory } from '@/shared/model/etl-task-directory.model';
import type { AnalysisDataset, DatasetPersistWriteMode } from '@/shared/dataset/types';

/** 分析数据集目录复用 ETL 任务目录表，通过 task_type 区分。 */
const DIRECTORY_TASK_TYPE = 'ANALYSIS_DATASET';

interface IDirectoryTreeNode {
  id: string;
  label: string;
  type: 'directory';
  data: IETLTaskDirectory;
  children?: IDirectoryTreeNode[];
}

interface DataSourceSelection {
  dataSourceId?: string;
  schema?: string;
}

interface PersistFormState {
  persistEnabled: boolean;
  persistTargetDataSourceId?: string;
  persistTargetSchema?: string;
  persistTargetTable?: string;
  persistWriteMode: DatasetPersistWriteMode;
  persistCron?: string;
}

/**
 * 分析数据集列表：独立管理可被多个看板复用的指标 / SQL 数据集。
 */
export default defineComponent({
  name: 'AnalysisDataset',
  components: { CronExpressionSelector, DataSourceSelector },
  setup() {
    const router = useRouter();
    const alertService = inject('alertService', () => useAlertService(), true);
    const service = new DatasetService();
    const dataApiService = new DataApiService();
    const dateFormat = useDateFormat();
    const etlTaskDirectoryService = inject('etlTaskDirectoryService', () => new ETLTaskDirectoryService());

    const datasets: Ref<AnalysisDataset[]> = ref([]);
    const isFetching = ref(false);
    const search = ref('');
    const removeId: Ref<string | null> = ref(null);
    const removeEntity = ref<any>(null);

    const previewVisible = ref(false);
    const previewLoading = ref(false);
    const previewColumns = ref<string[]>([]);
    const previewRows = ref<Record<string, any>[]>([]);
    const previewColumnLabels = ref<Record<string, string>>({});
    const previewDataset = ref<AnalysisDataset | null>(null);
    const previewError = ref('');

    const persistVisible = ref(false);
    const persistLoading = ref(false);
    const persistSaving = ref(false);
    const persistDataset = ref<AnalysisDataset | null>(null);
    const persistForm = ref<PersistFormState>({
      persistEnabled: false,
      persistWriteMode: 'REPLACE',
      persistCron: '',
    });

    // ---------------- 数据集目录 ----------------

    const directories: Ref<IETLTaskDirectory[]> = ref([]);
    const directoryLoading = ref(false);
    const selectedDirectoryId: Ref<string | null> = ref(null);
    const treeProps = { children: 'children', label: 'label' };
    const directoryTreeRef = ref<any>(null);

    const compareDirectories = (a: IETLTaskDirectory, b: IETLTaskDirectory): number =>
      (a.sortOrder ?? 0) - (b.sortOrder ?? 0) || String(a.name || '').localeCompare(String(b.name || ''));

    const directoryTree = computed<IDirectoryTreeNode[]>(() => {
      const byParent = new Map<string, IETLTaskDirectory[]>();
      directories.value.forEach(directory => {
        const parentId = directory.parentId || '';
        if (!byParent.has(parentId)) {
          byParent.set(parentId, []);
        }
        byParent.get(parentId)!.push(directory);
      });
      const build = (parentId: string): IDirectoryTreeNode[] =>
        (byParent.get(parentId) || [])
          .slice()
          .sort(compareDirectories)
          .map(directory => {
            const children = build(directory.id!);
            const node: IDirectoryTreeNode = {
              id: directory.id!,
              label: directory.name || '',
              type: 'directory',
              data: directory,
            };
            if (children.length > 0) {
              node.children = children;
            }
            return node;
          });
      return build('');
    });

    const siblingDirectories = (directory: IETLTaskDirectory): IETLTaskDirectory[] =>
      directories.value
        .filter(item => (item.parentId || '') === (directory.parentId || ''))
        .slice()
        .sort(compareDirectories);

    const canMoveDirectory = (directory: IETLTaskDirectory, offset: number): boolean => {
      const siblings = siblingDirectories(directory);
      const index = siblings.findIndex(item => item.id === directory.id);
      const targetIndex = index + offset;
      return index >= 0 && targetIndex >= 0 && targetIndex < siblings.length;
    };

    /** 在同一父目录下上移 / 下移，通过重排 sortOrder 持久化顺序。 */
    const moveDirectory = async (directory: IETLTaskDirectory, offset: number) => {
      const siblings = siblingDirectories(directory);
      const index = siblings.findIndex(item => item.id === directory.id);
      const targetIndex = index + offset;
      if (index < 0 || targetIndex < 0 || targetIndex >= siblings.length) {
        return;
      }
      const reordered = siblings.slice();
      [reordered[index], reordered[targetIndex]] = [reordered[targetIndex], reordered[index]];
      try {
        await Promise.all(
          reordered
            .map((item, order) => ({ item, order }))
            .filter(({ item, order }) => (item.sortOrder ?? -1) !== order)
            .map(({ item, order }) => etlTaskDirectoryService().update({ ...item, sortOrder: order })),
        );
        await loadDirectories();
      } catch (error: any) {
        alertService.showHttpError(error.response);
      }
    };

    /** 目录 ID -> 完整路径，用于表格「所属目录」列。 */
    const directoryPathMap = computed(() => {
      const byId = new Map(directories.value.filter(item => item.id).map(item => [item.id!, item]));
      const paths = new Map<string, string>();
      const resolve = (id: string, guard = new Set<string>()): string => {
        if (paths.has(id)) {
          return paths.get(id)!;
        }
        const directory = byId.get(id);
        if (!directory || guard.has(id)) {
          return '';
        }
        guard.add(id);
        const name = directory.name || '';
        const parentPath = directory.parentId ? resolve(directory.parentId, guard) : '';
        const path = parentPath ? `${parentPath} / ${name}` : name;
        paths.set(id, path);
        return path;
      };
      directories.value.forEach(directory => {
        if (directory.id) {
          resolve(directory.id);
        }
      });
      return paths;
    });

    const directoryPath = (dataset: AnalysisDataset): string =>
      dataset.directoryId ? directoryPathMap.value.get(dataset.directoryId) || '-' : '未分类';

    const loadDirectories = async () => {
      directoryLoading.value = true;
      try {
        const res = await etlTaskDirectoryService().retrieve(DIRECTORY_TASK_TYPE);
        directories.value = res.data || [];
        if (selectedDirectoryId.value && !directories.value.some(item => item.id === selectedDirectoryId.value)) {
          selectedDirectoryId.value = null;
        }
      } catch (error: any) {
        alertService.showHttpError(error.response);
      } finally {
        directoryLoading.value = false;
      }
    };

    const clearTreeSelection = () => {
      nextTick(() => {
        if (typeof directoryTreeRef.value?.setCurrentKey === 'function') {
          directoryTreeRef.value.setCurrentKey(undefined);
        }
      });
    };

    const selectAllDatasets = () => {
      selectedDirectoryId.value = null;
      clearTreeSelection();
    };

    const handleDirectoryClick = (data: IDirectoryTreeNode) => {
      selectedDirectoryId.value = data.id;
    };

    const directoryDialogVisible = ref(false);
    const directoryDialogTitle = ref('新增目录');
    const directoryForm: Ref<IETLTaskDirectory> = ref(new ETLTaskDirectory());
    const editingDirectoryId: Ref<string | null> = ref(null);

    const showAddDirectoryDialog = (parentId: string | null) => {
      editingDirectoryId.value = null;
      directoryDialogTitle.value = '新增目录';
      directoryForm.value = new ETLTaskDirectory();
      directoryForm.value.parentId = parentId;
      directoryForm.value.taskType = DIRECTORY_TASK_TYPE;
      directoryForm.value.sortOrder = 0;
      directoryDialogVisible.value = true;
    };

    const showEditDirectoryDialog = (directory: IETLTaskDirectory) => {
      editingDirectoryId.value = directory.id || null;
      directoryDialogTitle.value = '重命名目录';
      directoryForm.value = { ...directory };
      directoryDialogVisible.value = true;
    };

    const saveDirectory = async () => {
      if (!directoryForm.value.name || !directoryForm.value.name.trim()) {
        alertService.showError('请输入目录名称');
        return;
      }
      directoryForm.value.taskType = DIRECTORY_TASK_TYPE;
      try {
        if (editingDirectoryId.value) {
          directoryForm.value.id = editingDirectoryId.value;
          await etlTaskDirectoryService().update(directoryForm.value);
        } else {
          await etlTaskDirectoryService().create(directoryForm.value);
        }
        directoryDialogVisible.value = false;
        alertService.showSuccess('目录保存成功');
        await loadDirectories();
      } catch (error: any) {
        alertService.showHttpError(error.response);
      }
    };

    const deleteDirectory = async (directory: IETLTaskDirectory) => {
      try {
        await ElMessageBox.confirm(
          `确定要删除目录「${directory.name || ''}」吗？删除后该目录下的子目录与数据集将移动到未分类。`,
          '删除目录',
          {
            confirmButtonText: '删除',
            cancelButtonText: '取消',
            type: 'warning',
          },
        );
      } catch {
        return;
      }
      try {
        await etlTaskDirectoryService().delete(directory.id!);
        if (selectedDirectoryId.value === directory.id) {
          selectAllDatasets();
        }
        alertService.showSuccess('目录删除成功');
        await loadDirectories();
        await retrieve();
      } catch (error: any) {
        alertService.showHttpError(error.response);
      }
    };

    const moveDialogVisible = ref(false);
    const moveDataset: Ref<AnalysisDataset | null> = ref(null);
    const moveTargetDirectoryId: Ref<string | null> = ref(null);

    const openMoveDialog = (dataset: AnalysisDataset) => {
      moveDataset.value = dataset;
      moveTargetDirectoryId.value = dataset.directoryId || null;
      moveDialogVisible.value = true;
    };

    const closeMoveDialog = () => {
      moveDialogVisible.value = false;
      moveDataset.value = null;
      moveTargetDirectoryId.value = null;
    };

    const confirmMove = async () => {
      if (!moveDataset.value?.id) {
        return;
      }
      try {
        await service.moveToDirectory(moveDataset.value.id, moveTargetDirectoryId.value || null);
        alertService.showSuccess('数据集已移动');
        closeMoveDialog();
        await retrieve();
      } catch (error: any) {
        alertService.showHttpError(error.response);
      }
    };

    const retrieve = async () => {
      isFetching.value = true;
      try {
        datasets.value = await service.list({
          page: 0,
          size: 200,
          search: search.value,
          directoryId: selectedDirectoryId.value || undefined,
        });
      } catch (err: any) {
        alertService.showHttpError(err.response);
      } finally {
        isFetching.value = false;
      }
    };

    let searchTimer: ReturnType<typeof setTimeout> | null = null;
    watch(search, () => {
      if (searchTimer) {
        clearTimeout(searchTimer);
      }
      searchTimer = setTimeout(retrieve, 300);
    });

    watch(selectedDirectoryId, () => {
      retrieve();
    });

    let skipFirstActivation = true;
    onMounted(async () => {
      await loadDirectories();
      await retrieve();
    });
    onActivated(() => {
      // 首次挂载由 onMounted 负责取数；之后从编辑页返回时刷新，避免 keep-alive 列表停留在旧数据。
      if (skipFirstActivation) {
        skipFirstActivation = false;
        return;
      }
      retrieve();
    });
    onUnmounted(() => {
      if (searchTimer) {
        clearTimeout(searchTimer);
      }
    });

    const create = () =>
      router.push({
        name: 'AnalysisDatasetEdit',
        query: selectedDirectoryId.value ? { directoryId: selectedDirectoryId.value } : {},
      });

    const edit = (row: AnalysisDataset) =>
      router.push({
        name: 'AnalysisDatasetEdit',
        query: { id: row.id },
      });

    const openPreview = async (row: AnalysisDataset) => {
      previewDataset.value = row;
      previewVisible.value = true;
      previewLoading.value = true;
      previewError.value = '';
      previewColumns.value = [];
      previewRows.value = [];
      previewColumnLabels.value = {};
      try {
        const result = await service.preview(row.id as string);
        previewColumns.value = result.columns ?? [];
        previewRows.value = result.rows ?? [];
        previewColumnLabels.value = result.columnLabels ?? {};
      } catch (err: any) {
        previewError.value =
          err?.response?.data?.errorMessage || err?.response?.data?.title || err?.response?.data?.detail || err?.message || '预览失败';
      } finally {
        previewLoading.value = false;
      }
    };

    const previewColumnLabel = (column: string): string => previewColumnLabels.value[column] || column;

    const prepareRemove = (row: AnalysisDataset) => {
      removeId.value = row.id ?? null;
      removeEntity.value.show();
    };

    const closeDialog = () => removeEntity.value.hide();

    const remove = async () => {
      try {
        await service.remove(removeId.value as string);
        ElMessage.success('数据集已删除');
        closeDialog();
        await retrieve();
      } catch (err: any) {
        alertService.showHttpError(err.response);
      }
    };

    const copyCode = async (row: AnalysisDataset) => {
      if (!row.code) {
        return;
      }
      try {
        await navigator.clipboard.writeText(row.code);
        ElMessage.success('编码已复制');
      } catch {
        ElMessage.warning('复制失败，请手动复制');
      }
    };

    const typeLabel = (type?: string) => (type === 'SQL' ? 'SQL 数据集' : '指标数据集');

    const persistStatusLabel = (status?: string) => {
      switch (status) {
        case 'READY':
          return '结果可用';
        case 'RUNNING':
          return '执行中';
        case 'FAILED':
          return '执行失败';
        case 'STALE':
          return '结果过期';
        case 'PENDING':
          return '待执行';
        default:
          return '未启用';
      }
    };

    const persistStatusType = (status?: string): 'success' | 'warning' | 'danger' | 'info' | 'primary' => {
      switch (status) {
        case 'READY':
          return 'success';
        case 'FAILED':
          return 'danger';
        case 'STALE':
        case 'RUNNING':
          return 'warning';
        case 'PENDING':
          return 'primary';
        default:
          return 'info';
      }
    };

    const persistMessage = computed(() => {
      if (!persistForm.value.persistEnabled) {
        return '';
      }
      if (!persistDataset.value?.persistEnabled) {
        return '保存配置后将生成「数据集任务」，可配置 Cron 或手动执行。';
      }
      switch (persistDataset.value.persistStatus) {
        case 'READY':
          return '持久化结果可用，数据集查询优先读取结果集。';
        case 'RUNNING':
          return '持久化任务执行中，查询暂回退实时结果。';
        case 'FAILED':
          return '最近一次执行失败，查询自动回退实时结果。';
        case 'STALE':
          return '数据集定义或目标配置已变化，持久化结果已过期，请重新执行。';
        default:
          return '尚未生成可用结果，查询暂时使用实时数据。';
      }
    });

    const persistMessageType = computed(() => {
      switch (persistDataset.value?.persistStatus) {
        case 'READY':
          return 'success';
        case 'FAILED':
          return 'error';
        case 'STALE':
        case 'RUNNING':
          return 'warning';
        default:
          return 'info';
      }
    });

    const persistDefinitionHasParams = computed(() => {
      if (persistDataset.value?.type !== 'SQL') {
        return false;
      }
      const definition = DatasetService.parseDefinition(persistDataset.value);
      const sql = typeof definition.sql === 'string' ? definition.sql : '';
      return sql.includes('${');
    });

    const defaultPersistTable = (dataset: AnalysisDataset | null): string => {
      const base = (dataset?.code || dataset?.name || 'dataset')
        .trim()
        .toLowerCase()
        .replace(/[^a-z0-9_]+/g, '_')
        .replace(/^_+|_+$/g, '');
      const safeBase = /^[a-z_]/.test(base) ? base : `ds_${base || 'dataset'}`;
      return `${safeBase.slice(0, 48)}_result`;
    };

    const applyPersistStatus = (status: Record<string, any>) => {
      if (!persistDataset.value) {
        return;
      }
      persistDataset.value = {
        ...persistDataset.value,
        persistStatus: status.status ?? persistDataset.value.persistStatus,
        persistLastRunTime: status.lastRunTime ?? persistDataset.value.persistLastRunTime,
        persistLastSuccessTime: status.lastSuccessTime ?? persistDataset.value.persistLastSuccessTime,
        persistLastError: status.lastError || undefined,
        persistRowCount: status.rowCount ?? persistDataset.value.persistRowCount,
        persistDefinitionHash: status.definitionHash ?? persistDataset.value.persistDefinitionHash,
        persistEtlTaskId: status.etlTaskId ?? persistDataset.value.persistEtlTaskId,
        persistJobId: status.jobId ?? persistDataset.value.persistJobId,
      };
    };

    const openPersist = async (row: AnalysisDataset) => {
      if (!row.id) {
        return;
      }
      persistVisible.value = true;
      persistLoading.value = true;
      persistDataset.value = row;
      try {
        const dataset = await service.get(row.id);
        persistDataset.value = dataset;
        persistForm.value = {
          persistEnabled: !!dataset.persistEnabled,
          persistTargetDataSourceId: dataset.persistTargetDataSourceId,
          persistTargetSchema: dataset.persistTargetSchema,
          persistTargetTable: dataset.persistTargetTable,
          persistWriteMode: dataset.persistWriteMode || 'REPLACE',
          persistCron: dataset.persistCron || '',
        };
      } catch (err: any) {
        persistVisible.value = false;
        alertService.showHttpError(err.response);
      } finally {
        persistLoading.value = false;
      }
    };

    const onPersistToggle = (enabled: boolean) => {
      if (!enabled) {
        return;
      }
      persistForm.value.persistWriteMode = persistForm.value.persistWriteMode || 'REPLACE';
      if (!persistForm.value.persistTargetTable) {
        persistForm.value.persistTargetTable = defaultPersistTable(persistDataset.value);
      }
    };

    const handlePersistDataSourceSelected = (selection: DataSourceSelection) => {
      persistForm.value.persistTargetDataSourceId = selection.dataSourceId || undefined;
      persistForm.value.persistTargetSchema = selection.schema || undefined;
    };

    const savePersist = async () => {
      if (!persistDataset.value?.id) {
        return;
      }
      if (persistForm.value.persistEnabled) {
        if (persistDefinitionHasParams.value) {
          ElMessage.error('当前 SQL 数据集包含 ${param} 占位符，暂不支持启用持久化，请先移除参数');
          return;
        }
        if (!persistForm.value.persistTargetDataSourceId) {
          ElMessage.error('请选择持久化目标数据源');
          return;
        }
        if (!persistForm.value.persistTargetTable?.trim()) {
          ElMessage.error('请填写持久化目标表');
          return;
        }
      }
      persistSaving.value = true;
      try {
        const updated = await service.update(persistDataset.value.id, {
          ...persistDataset.value,
          persistEnabled: persistForm.value.persistEnabled,
          persistTargetDataSourceId: persistForm.value.persistTargetDataSourceId || undefined,
          persistTargetSchema: persistForm.value.persistTargetSchema?.trim() || undefined,
          persistTargetTable: persistForm.value.persistTargetTable?.trim() || undefined,
          persistWriteMode: persistForm.value.persistWriteMode,
          persistCron: persistForm.value.persistCron?.trim() || '',
        });
        persistDataset.value = updated;
        persistForm.value = {
          persistEnabled: !!updated.persistEnabled,
          persistTargetDataSourceId: updated.persistTargetDataSourceId,
          persistTargetSchema: updated.persistTargetSchema,
          persistTargetTable: updated.persistTargetTable,
          persistWriteMode: updated.persistWriteMode || 'REPLACE',
          persistCron: updated.persistCron || '',
        };
        ElMessage.success('持久化配置已保存');
        await retrieve();
      } catch (err: any) {
        alertService.showHttpError(err.response);
      } finally {
        persistSaving.value = false;
      }
    };

    const loadPersistStatus = async () => {
      if (!persistDataset.value?.id) {
        return;
      }
      persistLoading.value = true;
      try {
        applyPersistStatus(await service.persistStatus(persistDataset.value.id));
        await retrieve();
      } catch (err: any) {
        alertService.showHttpError(err.response);
      } finally {
        persistLoading.value = false;
      }
    };

    const syncPersist = async () => {
      if (!persistDataset.value?.id) {
        return;
      }
      persistLoading.value = true;
      try {
        const updated = await service.syncPersist(persistDataset.value.id);
        persistDataset.value = { ...persistDataset.value, ...updated };
        ElMessage.success('持久化任务已同步');
        await retrieve();
      } catch (err: any) {
        alertService.showHttpError(err.response);
      } finally {
        persistLoading.value = false;
      }
    };

    const runPersist = async () => {
      if (!persistDataset.value?.id) {
        return;
      }
      persistLoading.value = true;
      try {
        applyPersistStatus(await service.runPersist(persistDataset.value.id));
        ElMessage.success('持久化任务已提交执行');
        await retrieve();
      } catch (err: any) {
        alertService.showHttpError(err.response);
      } finally {
        persistLoading.value = false;
      }
    };

    const handleRowCommand = (command: string, row: AnalysisDataset) => {
      switch (command) {
        case 'persist':
          void openPersist(row);
          break;
        case 'move':
          openMoveDialog(row);
          break;
        case 'delete':
          prepareRemove(row);
          break;
        default:
          break;
      }
    };

    const publishApi = async (row: AnalysisDataset) => {
      try {
        const existing = await dataApiService.findByDataset(row.id as string);
        if (existing?.id) {
          router.push({ name: 'DataApiEdit', params: { dataApiId: existing.id } });
          return;
        }
        router.push({
          name: 'DataApiCreate',
          query: {
            sourceType: 'DATASET',
            datasetId: row.id,
            name: row.name,
            code: row.code || '',
          },
        });
      } catch (err: any) {
        alertService.showHttpError(err.response);
      }
    };

    return {
      datasets,
      isFetching,
      search,
      removeId,
      removeEntity,
      previewVisible,
      previewLoading,
      previewColumns,
      previewRows,
      previewDataset,
      previewError,
      previewColumnLabel,
      retrieve,
      create,
      edit,
      openPreview,
      prepareRemove,
      closeDialog,
      remove,
      copyCode,
      typeLabel,
      persistStatusLabel,
      persistStatusType,
      publishApi,
      persistVisible,
      persistLoading,
      persistSaving,
      persistDataset,
      persistForm,
      persistMessage,
      persistMessageType,
      persistDefinitionHasParams,
      openPersist,
      onPersistToggle,
      handlePersistDataSourceSelected,
      savePersist,
      loadPersistStatus,
      syncPersist,
      runPersist,
      handleRowCommand,
      // 目录管理
      directories,
      directoryLoading,
      directoryTree,
      directoryTreeRef,
      treeProps,
      selectedDirectoryId,
      directoryPath,
      loadDirectories,
      selectAllDatasets,
      handleDirectoryClick,
      directoryDialogVisible,
      directoryDialogTitle,
      directoryForm,
      editingDirectoryId,
      showAddDirectoryDialog,
      showEditDirectoryDialog,
      saveDirectory,
      deleteDirectory,
      canMoveDirectory,
      moveDirectory,
      moveDialogVisible,
      moveDataset,
      moveTargetDirectoryId,
      openMoveDialog,
      closeMoveDialog,
      confirmMove,
      ...dateFormat,
    };
  },
});
