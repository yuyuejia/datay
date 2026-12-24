import axios from 'axios';

import type { IClusterOverview } from '@/shared/model/cluster.model';

const baseApiUrl = 'api/admin/cluster';

export default class ClusterService {
  getOverview(): Promise<IClusterOverview> {
    return axios.get(`${baseApiUrl}/nodes`).then(res => res.data);
  }
}
