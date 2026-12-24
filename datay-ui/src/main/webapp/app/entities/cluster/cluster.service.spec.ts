import axios from 'axios';
import sinon from 'sinon';

import ClusterService from './cluster.service';

const axiosStub = {
  get: sinon.stub(axios, 'get'),
};

describe('Cluster Service', () => {
  let service: ClusterService;

  beforeEach(() => {
    service = new ClusterService();
    axiosStub.get.reset();
  });

  it('should load cluster overview', async () => {
    const overview = { deploymentMode: 'master,worker', nodes: [{ nodeId: '127.0.0.1:8080' }] };
    axiosStub.get.resolves({ data: overview });

    const result = await service.getOverview();

    expect(axiosStub.get.calledWith('api/admin/cluster/nodes')).toBe(true);
    expect(result).toEqual(overview);
  });
});
