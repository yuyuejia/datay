import { describe, expect, it } from 'vitest';

import { buildDemoScene3DPoiStates, buildScene3DPoiStates, collectScene3DStatuses, resolveScene3DStatus } from './data-mapping';
import type { Scene3DSpec } from '../types';

const SPEC: Scene3DSpec = {
  source: 'demo',
  mapping: { keyField: 'poi_id', valueField: 'value', statusField: 'status', thresholds: [{ upTo: 50, color: '#22d3ee' }] },
  pois: [
    { id: 'p1', label: '一号点', position: [0, 1, 0] },
    { id: 'p2', label: '二号点', position: [1, 1, 0] },
  ],
};

describe('scene3d data mapping', () => {
  it('maps status color and numeric label by key field', () => {
    const states = buildScene3DPoiStates(
      SPEC,
      [
        { poi_id: 'p1', status: 'alarm', value: 12 },
        { poi_id: 'p2', status: 'normal', value: 80 },
      ],
      '#2fa8ff',
    );

    expect(states.p1.color).toBe('#ef4444');
    expect(states.p1.valueText).toBe('12');
    expect(states.p1.scale).toBe(1);
    expect(states.p2.color).toBe('#22d3ee');
    expect(states.p2.valueText).toBe('80');
    expect(states.p2.scale).toBe(1.6);
  });

  it('uses threshold colors when status is absent', () => {
    const states = buildScene3DPoiStates(SPEC, [{ poi_id: 'p1', value: 10 }], '#2fa8ff');
    expect(states.p1.color).toBe('#22d3ee');
  });

  it('falls back to poi color and theme color', () => {
    const spec: Scene3DSpec = {
      ...SPEC,
      pois: [
        { id: 'p1', label: '一号点', position: [0, 1, 0], color: '#ff00ff' },
        { id: 'p2', label: '二号点', position: [1, 1, 0] },
      ],
    };
    const states = buildScene3DPoiStates(spec, [], '#123456');
    expect(states.p1.color).toBe('#ff00ff');
    expect(states.p2.color).toBe('#123456');
  });

  it('supports Chinese status and exposes legend entries', () => {
    const states = buildScene3DPoiStates(SPEC, [{ poi_id: 'p1', status: '预警' }], '#2fa8ff');
    expect(states.p1.color).toBe('#f59e0b');
    expect(resolveScene3DStatus('预警')?.label).toBe('预警');
    expect(collectScene3DStatuses(states).map(item => item.label)).toContain('预警');
  });

  it('builds demo states without data', () => {
    const states = buildDemoScene3DPoiStates(SPEC.pois ?? [], '#2fa8ff');
    expect(states.p1.color).toBe('#2fa8ff');
    expect(states.p1.valueText).toBe('');
  });
});
