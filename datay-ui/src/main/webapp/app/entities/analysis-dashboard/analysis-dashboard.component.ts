import { type Ref, computed, defineComponent, inject, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';

import { useAlertService } from '@/shared/alert/alert.service';
import DashboardService from '@/shared/dashboard/dashboard.service';
import type { AnalysisDashboard } from '@/shared/dashboard/dashboard.service';
import { useDateFormat } from '@/shared/composables';
import ETLTaskDirectoryService from '@/entities/etl-task/etl-task-directory.service';
import { ETLTaskDirectory, type IETLTaskDirectory } from '@/shared/model/etl-task-directory.model';

/** 分析看板目录复用 ETL 任务目录表，通过 task_type 区分。 */
const DIRECTORY_TASK_TYPE = 'ANALYSIS_DASHBOARD';

interface IDirectoryTreeNode {
  id: string;
  label: string;
  type: 'directory';
  data: IETLTaskDirectory;
  children?: IDirectoryTreeNode[];
}

/**
 * 分析看板列表：支持目录管理、搜索、新建看板、查看、设计、重命名、移动与删除。
 */
export default defineComponent({
  name: 'AnalysisDashboard',
  setup() {
    const router = useRouter();
    const dateFormat = useDateFormat();
    const alertService = inject('alertService', () => useAlertService(), true);
    const service = new DashboardService();
    const etlTaskDirectoryService = inject('etlTaskDirectoryService', () => new ETLTaskDirectoryService());

    const dashboards: Ref<AnalysisDashboard[]> = ref([]);
    const isFetching = ref(false);
    const search = ref('');
    const removeEntity = ref<any>(null);
    const removeId: Ref<string | null> = ref(null);

    // ---------------- 看板目录 ----------------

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

    const directoryPath = (dashboard: AnalysisDashboard): string =>
      dashboard.directoryId ? directoryPathMap.value.get(dashboard.directoryId) || '-' : '未分类';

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

    const selectAllDashboards = () => {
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
          `确定要删除目录「${directory.name || ''}」吗？删除后该目录下的子目录与看板将移动到未分类。`,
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
          selectAllDashboards();
        }
        alertService.showSuccess('目录删除成功');
        await loadDirectories();
        await retrieveDashboards();
      } catch (error: any) {
        alertService.showHttpError(error.response);
      }
    };

    /** 目录节点「更多」下拉：上移 / 下移 / 删除。 */
    const handleDirectoryCommand = (command: string, directory: IETLTaskDirectory) => {
      switch (command) {
        case 'move-up':
          moveDirectory(directory, -1);
          break;
        case 'move-down':
          moveDirectory(directory, 1);
          break;
        case 'delete':
          deleteDirectory(directory);
          break;
        default:
          break;
      }
    };

    const moveDialogVisible = ref(false);
    const moveDashboard: Ref<AnalysisDashboard | null> = ref(null);
    const moveTargetDirectoryId: Ref<string | null> = ref(null);

    const openMoveDialog = (dashboard: AnalysisDashboard) => {
      moveDashboard.value = dashboard;
      moveTargetDirectoryId.value = dashboard.directoryId || null;
      moveDialogVisible.value = true;
    };

    const closeMoveDialog = () => {
      moveDialogVisible.value = false;
      moveDashboard.value = null;
      moveTargetDirectoryId.value = null;
    };

    const confirmMove = async () => {
      if (!moveDashboard.value?.id) {
        return;
      }
      try {
        await service.moveToDirectory(moveDashboard.value.id, moveTargetDirectoryId.value || null);
        alertService.showSuccess('看板已移动');
        closeMoveDialog();
        await retrieveDashboards();
      } catch (error: any) {
        alertService.showHttpError(error.response);
      }
    };

    const retrieveDashboards = async () => {
      isFetching.value = true;
      try {
        dashboards.value = await service.list({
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
      searchTimer = setTimeout(retrieveDashboards, 300);
    });

    watch(selectedDirectoryId, () => {
      retrieveDashboards();
    });

    onMounted(async () => {
      await loadDirectories();
      await retrieveDashboards();
    });
    onUnmounted(() => {
      if (searchTimer) {
        clearTimeout(searchTimer);
      }
    });

    const openInNewTab = (row: AnalysisDashboard) => {
      window.open(`/dashboard.html?id=${row.id}`, '_blank');
    };

    const designVisual = (row?: AnalysisDashboard) => {
      const query: Record<string, string> = {};
      if (row?.id) {
        query.id = String(row.id);
      } else if (selectedDirectoryId.value) {
        query.directoryId = selectedDirectoryId.value;
      }
      router.push({
        name: 'AnalysisDashboardDesigner',
        query,
      });
    };

    const rename = async (row: AnalysisDashboard) => {
      try {
        const { value } = await ElMessageBox.prompt('请输入新的看板名称', '重命名看板', {
          inputValue: row.name,
          inputValidator: (input: string) => !!input && input.trim().length > 0,
        });
        const detail = await service.get(row.id as string);
        await service.update(row.id as string, {
          ...detail,
          name: value.trim(),
        });
        ElMessage.success('已重命名');
        await retrieveDashboards();
      } catch (err: any) {
        if (err !== 'cancel') {
          alertService.showHttpError(err?.response);
        }
      }
    };

    const prepareRemove = (row: AnalysisDashboard) => {
      removeId.value = row.id ?? null;
      removeEntity.value.show();
    };

    const handleRowCommand = (command: string, row: AnalysisDashboard) => {
      switch (command) {
        case 'move':
          openMoveDialog(row);
          break;
        case 'rename':
          rename(row);
          break;
        case 'delete':
          prepareRemove(row);
          break;
        default:
          break;
      }
    };

    const closeDialog = () => removeEntity.value.hide();

    const removeDashboard = async () => {
      try {
        await service.remove(removeId.value as string);
        ElMessage.success('看板已删除');
        closeDialog();
        await retrieveDashboards();
      } catch (err: any) {
        alertService.showHttpError(err.response);
      }
    };

    const statusLabel = (status?: string) => (status === 'DISABLED' ? '停用' : '启用');

    return {
      dashboards,
      isFetching,
      search,
      removeId,
      removeEntity,
      retrieveDashboards,
      prepareRemove,
      closeDialog,
      removeDashboard,
      openInNewTab,
      designVisual,
      rename,
      statusLabel,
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
      selectAllDashboards,
      handleDirectoryClick,
      directoryDialogVisible,
      directoryDialogTitle,
      directoryForm,
      editingDirectoryId,
      showAddDirectoryDialog,
      showEditDirectoryDialog,
      saveDirectory,
      handleDirectoryCommand,
      deleteDirectory,
      canMoveDirectory,
      moveDirectory,
      moveDialogVisible,
      moveDashboard,
      moveTargetDirectoryId,
      openMoveDialog,
      closeMoveDialog,
      confirmMove,
      ...dateFormat,
    };
  },
});
