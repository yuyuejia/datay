import { describe, expect, it } from 'vitest';

import { layoutScene3DLabels } from './labels';

describe('scene3d label layout', () => {
  it('places the default label above the anchor and connects to the bottom edge', () => {
    const [label] = layoutScene3DLabels([{ id: 'p1', x: 400, y: 300, visible: true }], { width: 800, height: 600 });
    expect(label.x).toBe(316);
    expect(label.y).toBe(232);
    expect(label.lineX1).toBe(400);
    expect(label.lineY1).toBe(300);
    expect(label.lineX2).toBe(400);
    expect(label.lineY2).toBe(278);
  });

  it('clamps labels inside the viewport', () => {
    const [label] = layoutScene3DLabels([{ id: 'p1', x: 4, y: 4, visible: true }], { width: 800, height: 600 });
    expect(label.x).toBe(8);
    expect(label.y).toBe(8);
  });

  it('honours per-poi offset and keeps hidden points hidden', () => {
    const [visible, hidden] = layoutScene3DLabels(
      [
        { id: 'p1', x: 400, y: 300, visible: true, offset: [20, 30] },
        { id: 'p2', x: 100, y: 100, visible: false },
      ],
      { width: 800, height: 600 },
    );
    expect(visible.x).toBe(420);
    expect(visible.y).toBe(330);
    expect(hidden.visible).toBe(false);
  });

  it('returns no labels for an empty viewport', () => {
    expect(layoutScene3DLabels([{ id: 'p1', x: 0, y: 0, visible: true }], { width: 0, height: 0 })).toEqual([]);
  });
});
