import { afterEach, describe, expect, it, vi } from 'vitest';
import { listExtensionMenus, listUiExtensions, registerUiExtensions } from './registry';
import type { DataYUiExtension } from './types';

describe('UI extension registry', () => {
  afterEach(() => registerUiExtensions([]));

  it('registers extensions and sorts menus by order', () => {
    const setup = vi.fn();
    const extensions: DataYUiExtension[] = [
      {
        id: 'ent.a',
        version: '1',
        setup,
        menus: [
          { id: 'late', label: 'Late', order: 20 },
          { id: 'early', label: 'Early', order: 10 },
        ],
      },
    ];

    registerUiExtensions(extensions);

    expect(setup).toHaveBeenCalledTimes(1);
    expect(listUiExtensions()).toHaveLength(1);
    expect(listExtensionMenus().map(menu => menu.id)).toEqual(['early', 'late']);
  });

  it('replaces previous extensions on re-register', () => {
    registerUiExtensions([{ id: 'a', version: '1' }]);
    registerUiExtensions([{ id: 'b', version: '1' }]);

    expect(listUiExtensions().map(extension => extension.id)).toEqual(['b']);
  });
});
