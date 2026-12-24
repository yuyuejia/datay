import { computed, defineComponent, inject, onBeforeUnmount, onMounted, ref, watch } from 'vue';

import ClusterService from './cluster.service';
import { useDateFormat } from '@/shared/composables';
import type { IClusterNode, IClusterOverview } from '@/shared/model/cluster.model';

const REFRESH_INTERVAL_MS = 5000;

const emptyOverview = (): IClusterOverview => ({
  deploymentMode: '',
  currentNodeId: '',
  generatedAt: 0,
  totalNodes: 0,
  onlineNodes: 0,
  masterCount: 0,
  onlineMasterCount: 0,
  workerCount: 0,
  onlineWorkerCount: 0,
  leaderNodeId: null,
  nodes: [],
});

export default defineComponent({
  name: 'ClusterManagement',
  setup() {
    const dateFormat = useDateFormat();
    const service = inject('clusterService', () => new ClusterService(), true);

    const overview = ref<IClusterOverview>(emptyOverview());
    const loading = ref(false);
    const autoRefresh = ref(true);
    const errorMessage = ref('');
    const lastUpdated = ref<number | null>(null);
    const now = ref(Date.now());
    let timer: ReturnType<typeof setInterval> | null = null;
    let inFlight = false;

    const stopTimer = () => {
      if (timer) {
        clearInterval(timer);
        timer = null;
      }
    };

    const startTimer = () => {
      stopTimer();
      if (!autoRefresh.value) {
        return;
      }
      timer = setInterval(() => {
        if (typeof document !== 'undefined' && document.hidden) {
          return;
        }
        loadOverview(false);
      }, REFRESH_INTERVAL_MS);
    };

    const loadOverview = async (showLoading = false) => {
      if (inFlight) {
        return;
      }
      inFlight = true;
      if (showLoading) {
        loading.value = true;
      }
      try {
        const data = await service.getOverview();
        overview.value = { ...emptyOverview(), ...data, nodes: data?.nodes ?? [] };
        now.value = Date.now();
        lastUpdated.value = data?.generatedAt || now.value;
        errorMessage.value = '';
      } catch (err) {
        errorMessage.value = '加载集群状态失败，请检查服务与 Redis 连接后重试';
      } finally {
        inFlight = false;
        if (showLoading) {
          loading.value = false;
        }
      }
    };

    const nodes = computed<IClusterNode[]>(() => overview.value.nodes ?? []);
    const masterNodes = computed(() => nodes.value.filter(node => !node.standalone && (node.roles ?? []).includes('master')));
    const workerNodes = computed(() => nodes.value.filter(node => !node.standalone && (node.roles ?? []).includes('worker')));
    const standaloneNodes = computed(() => nodes.value.filter(node => node.standalone));
    const hasClusterNodes = computed(() => nodes.value.some(node => !node.standalone));

    const deploymentModeLabel = computed(() => {
      const mode = (overview.value.deploymentMode || '').trim();
      if (!mode) {
        return '-';
      }
      return mode
        .split(',')
        .map(part => {
          switch (part.trim()) {
            case 'standalone':
              return '单机';
            case 'master':
              return 'Master';
            case 'worker':
              return 'Worker';
            default:
              return part;
          }
        })
        .join(' + ');
    });

    const isOnline = (node: IClusterNode) => node.status === 'ONLINE';
    const nodeStatusTagType = (node: IClusterNode) => (isOnline(node) ? 'success' : 'danger');
    const nodeStatusLabel = (node: IClusterNode) => (isOnline(node) ? '在线' : '离线');
    const isCurrentNode = (node: IClusterNode) => node.nodeId === overview.value.currentNodeId;

    const masterRoleLabel = (node: IClusterNode) => {
      if (node.standalone) {
        return '单机（Master + Worker）';
      }
      return node.leader ? '主 Master' : '备用 Master';
    };

    const formatDate = (value: number | null | undefined) => (value ? dateFormat.formatDateShort(value) : '-');

    const formatDuration = (startedAt: number) => {
      if (!startedAt) {
        return '-';
      }
      const totalSeconds = Math.max(0, Math.floor((now.value - startedAt) / 1000));
      const days = Math.floor(totalSeconds / 86400);
      const hours = Math.floor((totalSeconds % 86400) / 3600);
      const minutes = Math.floor((totalSeconds % 3600) / 60);
      const seconds = totalSeconds % 60;
      if (days > 0) {
        return `${days} 天 ${hours} 小时`;
      }
      if (hours > 0) {
        return `${hours} 小时 ${minutes} 分钟`;
      }
      if (minutes > 0) {
        return `${minutes} 分钟`;
      }
      return `${seconds} 秒`;
    };

    const formatLastHeartbeat = (lastHeartbeat: number) => {
      if (!lastHeartbeat) {
        return '-';
      }
      const diffSeconds = Math.max(0, Math.floor((now.value - lastHeartbeat) / 1000));
      if (diffSeconds < 5) {
        return '刚刚';
      }
      if (diffSeconds < 60) {
        return `${diffSeconds} 秒前`;
      }
      if (diffSeconds < 3600) {
        return `${Math.floor(diffSeconds / 60)} 分钟前`;
      }
      return formatDate(lastHeartbeat);
    };

    const formatBytes = (bytes: number) => {
      if (!bytes || bytes <= 0) {
        return '0 B';
      }
      const units = ['B', 'KB', 'MB', 'GB', 'TB'];
      let value = bytes;
      let index = 0;
      while (value >= 1024 && index < units.length - 1) {
        value /= 1024;
        index++;
      }
      return `${value.toFixed(index === 0 ? 0 : 1)} ${units[index]}`;
    };

    const memoryUsagePercent = (node: IClusterNode) => {
      if (!node.memoryMaxBytes || node.memoryMaxBytes <= 0) {
        return 0;
      }
      return Math.min(100, Math.max(0, Math.round((node.memoryUsedBytes / node.memoryMaxBytes) * 100)));
    };

    const formatMemory = (node: IClusterNode) => `${formatBytes(node.memoryUsedBytes)} / ${formatBytes(node.memoryMaxBytes)}`;

    const formatLoad = (load: number) => (load === undefined || load === null || load < 0 ? '-' : load.toFixed(2));

    watch(autoRefresh, startTimer);

    onMounted(() => {
      loadOverview(true);
      startTimer();
    });

    onBeforeUnmount(() => {
      stopTimer();
    });

    return {
      overview,
      loading,
      autoRefresh,
      errorMessage,
      lastUpdated,
      nodes,
      masterNodes,
      workerNodes,
      standaloneNodes,
      hasClusterNodes,
      deploymentModeLabel,
      isOnline,
      isCurrentNode,
      nodeStatusTagType,
      nodeStatusLabel,
      masterRoleLabel,
      formatDate,
      formatDuration,
      formatLastHeartbeat,
      formatMemory,
      memoryUsagePercent,
      formatLoad,
      loadOverview,
    };
  },
});
