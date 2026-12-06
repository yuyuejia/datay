import { vitest } from 'vitest';
import axios from 'axios';

import DataModelService from './data-model.service';

vitest.mock('axios', () => ({
  default: {
    get: vitest.fn(),
    post: vitest.fn(),
    put: vitest.fn(),
    delete: vitest.fn(),
  },
}));

describe('DataModelService materialize options', () => {
  beforeEach(() => {
    vitest.clearAllMocks();
  });

  it('loads materialize options for the selected data source', async () => {
    (axios.get as any).mockResolvedValue({
      data: {
        dbType: 'DORIS',
        options: [{ key: 'doris.buckets', type: 'text' }],
        values: { 'doris.buckets': '8' },
      },
    });

    const response = await new DataModelService().getMaterializeOptions('m1', 'ds1');

    expect(axios.get).toHaveBeenCalledWith('api/data-models/m1/materialize-options', {
      params: { dataSourceId: 'ds1' },
    });
    expect(response.data.values['doris.buckets']).toBe('8');
  });

  it('sends dbOptions when generating ddl and materializing', async () => {
    (axios.post as any).mockResolvedValue({ data: { success: true } });
    const service = new DataModelService();
    const dbOptions = { 'doris.tableModel': 'DUPLICATE', 'doris.buckets': '6' };

    await service.generateMaterializeDDL('m1', { tableName: 't', dbOptions });
    expect(axios.post).toHaveBeenCalledWith(
      'api/data-models/m1/materialize-ddl',
      expect.objectContaining({ dbOptions }),
    );

    await service.materialize('m1', { tableName: 't', dbOptions });
    expect(axios.post).toHaveBeenCalledWith(
      'api/data-models/m1/materialize',
      expect.objectContaining({ dbOptions }),
    );
  });
});
