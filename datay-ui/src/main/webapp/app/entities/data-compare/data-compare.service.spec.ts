import { vi } from 'vitest';

import DataCompareService from './data-compare.service';

describe('DataCompareService multi-table downloads', () => {
  let service: DataCompareService;
  let downloadBlob: ReturnType<typeof vi.spyOn>;

  beforeEach(() => {
    service = new DataCompareService();
    downloadBlob = vi.spyOn(service as any, 'downloadBlob').mockResolvedValue(undefined);
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('should download all diff files as a zip by instance id', async () => {
    await service.downloadAllResultFiles({ jobInstanceId: 'instance-1' });

    expect(downloadBlob).toHaveBeenCalledWith(
      'api/data-compare-results/by-instance-id/instance-1/download/all',
      'diff_result_instance-1.zip',
    );
  });

  it('should download all summary files as a zip by instance id', async () => {
    await service.downloadAllSummaryFiles('instance-1');

    expect(downloadBlob).toHaveBeenCalledWith('api/data-compare-results/by-instance-id/instance-1/summary/all', 'summary_instance-1.zip');
  });
});
