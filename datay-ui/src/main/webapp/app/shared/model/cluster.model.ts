export type ClusterNodeStatus = 'ONLINE' | 'OFFLINE';

export interface IClusterNode {
  nodeId: string;
  address: string;
  roles: string[];
  standalone: boolean;
  leader: boolean;
  status: ClusterNodeStatus | string;
  startedAt: number;
  lastHeartbeat: number;
  runningTasks: number;
  activeThreads: number;
  threadCount: number;
  queueSize: number;
  queueCapacity: number;
  systemLoad: number;
  memoryUsedBytes: number;
  memoryMaxBytes: number;
}

export interface IClusterOverview {
  deploymentMode: string;
  currentNodeId: string;
  generatedAt: number;
  totalNodes: number;
  onlineNodes: number;
  masterCount: number;
  onlineMasterCount: number;
  workerCount: number;
  onlineWorkerCount: number;
  leaderNodeId: string | null;
  nodes: IClusterNode[];
}
