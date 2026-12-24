import { flushPromises, shallowMount } from '@vue/test-utils';
import sinon from 'sinon';

import ClusterManagement from './cluster.vue';
import ClusterService from './cluster.service';

type ClusterComponentType = InstanceType<typeof ClusterManagement>;

const overview = {
  deploymentMode: 'master,worker',
  currentNodeId: '10.0.0.2:8080',
  generatedAt: 1700000000000,
  totalNodes: 3,
  onlineNodes: 2,
  masterCount: 2,
  onlineMasterCount: 1,
  workerCount: 2,
  onlineWorkerCount: 2,
  leaderNodeId: '10.0.0.1:8080',
  nodes: [
    {
      nodeId: '10.0.0.1:8080',
      address: '10.0.0.1:8080',
      roles: ['master'],
      standalone: false,
      leader: true,
      status: 'ONLINE',
      startedAt: 1699999000000,
      lastHeartbeat: 1700000000000,
      runningTasks: 0,
      activeThreads: 0,
      threadCount: 50,
      queueSize: 0,
      queueCapacity: 50,
      systemLoad: 0.5,
      memoryUsedBytes: 1024 * 1024 * 100,
      memoryMaxBytes: 1024 * 1024 * 1024,
    },
    {
      nodeId: '10.0.0.2:8080',
      address: '10.0.0.2:8080',
      roles: ['master', 'worker'],
      standalone: false,
      leader: false,
      status: 'ONLINE',
      startedAt: 1699999000000,
      lastHeartbeat: 1700000000000,
      runningTasks: 2,
      activeThreads: 2,
      threadCount: 50,
      queueSize: 1,
      queueCapacity: 50,
      systemLoad: 1.2,
      memoryUsedBytes: 1024 * 1024 * 200,
      memoryMaxBytes: 1024 * 1024 * 1024,
    },
    {
      nodeId: '10.0.0.3:8080',
      address: '10.0.0.3:8080',
      roles: ['worker'],
      standalone: false,
      leader: false,
      status: 'OFFLINE',
      startedAt: 1699999000000,
      lastHeartbeat: 1699999900000,
      runningTasks: 0,
      activeThreads: 0,
      threadCount: 50,
      queueSize: 0,
      queueCapacity: 50,
      systemLoad: -1,
      memoryUsedBytes: 1024 * 1024 * 50,
      memoryMaxBytes: 1024 * 1024 * 512,
    },
  ],
};

describe('ClusterManagement Component', () => {
  let sandbox: sinon.SinonSandbox;
  let getOverview: sinon.SinonStub;
  let wrapper: ReturnType<typeof shallowMount> | null;

  beforeEach(() => {
    wrapper = null;
    sandbox = sinon.createSandbox();
    getOverview = sandbox.stub(ClusterService.prototype, 'getOverview').resolves(overview);
  });

  afterEach(() => {
    wrapper?.unmount();
    sandbox.restore();
  });

  it('should load cluster overview and group master/worker nodes', async () => {
    wrapper = shallowMount(ClusterManagement, {
      global: {
        stubs: {
          'font-awesome-icon': true,
        },
      },
    });
    const component = wrapper.vm as ClusterComponentType;

    await flushPromises();

    expect(getOverview.calledOnce).toBe(true);
    expect(component.overview.totalNodes).toBe(3);
    expect(component.masterNodes.map(node => node.nodeId)).toEqual(['10.0.0.1:8080', '10.0.0.2:8080']);
    expect(component.workerNodes.map(node => node.nodeId)).toEqual(['10.0.0.2:8080', '10.0.0.3:8080']);
    expect(component.standaloneNodes).toEqual([]);
    expect(component.nodeStatusLabel(overview.nodes[0] as any)).toBe('在线');
    expect(component.nodeStatusLabel(overview.nodes[2] as any)).toBe('离线');
    expect(component.isCurrentNode(overview.nodes[1] as any)).toBe(true);
    expect(component.memoryUsagePercent(overview.nodes[0] as any)).toBe(10);
  });

  it('should show standalone node separately', async () => {
    getOverview.resolves({
      ...overview,
      deploymentMode: 'standalone',
      currentNodeId: '127.0.0.1:8080',
      nodes: [
        {
          ...overview.nodes[0],
          nodeId: '127.0.0.1:8080',
          address: '127.0.0.1:8080',
          roles: ['standalone'],
          standalone: true,
          leader: true,
        },
      ],
    });
    wrapper = shallowMount(ClusterManagement, {
      global: {
        stubs: {
          'font-awesome-icon': true,
        },
      },
    });
    const component = wrapper.vm as ClusterComponentType;

    await flushPromises();

    expect(component.standaloneNodes).toHaveLength(1);
    expect(component.hasClusterNodes).toBe(false);
    expect(component.deploymentModeLabel).toBe('单机');
    expect(component.masterRoleLabel(component.standaloneNodes[0])).toBe('单机（Master + Worker）');
  });

  it('should show error message when request fails', async () => {
    getOverview.rejects(new Error('network error'));
    wrapper = shallowMount(ClusterManagement, {
      global: {
        stubs: {
          'font-awesome-icon': true,
        },
      },
    });
    const component = wrapper.vm as ClusterComponentType;

    await flushPromises();

    expect(component.errorMessage).toContain('加载集群状态失败');
    expect(component.loading).toBe(false);
  });
});
