import { describe, expect, it, vi } from 'vitest';

import { resolveTableSchema } from './data-source-schema';

describe('resolveTableSchema', () => {
  it('keeps the explicit schema without querying data source', async () => {
    const service = { find: vi.fn(), getSchemas: vi.fn() };

    await expect(resolveTableSchema(service, 'ds-1', ' main ')).resolves.toBe('main');
    expect(service.find).not.toHaveBeenCalled();
  });

  it('falls back to the data source default schema', async () => {
    const service = {
      find: vi.fn().mockResolvedValue({ id: 'ds-1', schemaName: 'main' }),
      getSchemas: vi.fn(),
    };

    await expect(resolveTableSchema(service, 'ds-1', null)).resolves.toBe('main');
    expect(service.find).toHaveBeenCalledWith('ds-1');
    expect(service.getSchemas).not.toHaveBeenCalled();
  });

  it('falls back to the first available schema when default schema is missing', async () => {
    const service = {
      find: vi.fn().mockResolvedValue({ id: 'ds-1', schemaName: null }),
      getSchemas: vi.fn().mockResolvedValue({ data: ['public'] }),
    };

    await expect(resolveTableSchema(service, 'ds-1', '')).resolves.toBe('public');
  });

  it('returns empty string when schema cannot be resolved', async () => {
    const service = {
      find: vi.fn().mockRejectedValue(new Error('network')),
      getSchemas: vi.fn().mockRejectedValue(new Error('network')),
    };

    await expect(resolveTableSchema(service, 'ds-1', null)).resolves.toBe('');
  });
});
