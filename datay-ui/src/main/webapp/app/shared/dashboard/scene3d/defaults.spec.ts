import { describe, expect, it } from 'vitest';

import { DEFAULT_SCENE3D_CAMERA, isValidScene3DField, isValidScene3DUrl, normalizeScene3DSpec } from './defaults';

describe('scene3d defaults', () => {
  it('fills camera and demo defaults', () => {
    const spec = normalizeScene3DSpec();
    expect(spec.source).toBe('demo');
    expect(spec.camera?.fov).toBe(DEFAULT_SCENE3D_CAMERA.fov);
    expect(spec.pois?.length).toBeGreaterThan(0);
    expect(spec.bookmarks?.length).toBeGreaterThan(0);
    expect(spec.options?.showLabels).toBe(true);
  });

  it('clamps camera and preserves explicitly empty arrays', () => {
    const spec = normalizeScene3DSpec({
      source: 'gltf',
      url: 'dashboard-models/site.glb',
      camera: { fov: 200, position: [99999, 0, 0], target: [0, 0, 0] },
      pois: [],
      bookmarks: [],
    });
    expect(spec.camera?.fov).toBe(90);
    expect(spec.camera?.position[0]).toBe(10000);
    expect(spec.pois).toEqual([]);
    expect(spec.bookmarks).toEqual([]);
  });

  it('de-duplicates poi ids', () => {
    const spec = normalizeScene3DSpec({
      pois: [
        { id: 'p', label: 'a', position: [0, 0, 0] },
        { id: 'p', label: 'b', position: [0, 0, 0] },
        { id: 'p', label: 'c', position: [0, 0, 0] },
      ],
    });
    expect(spec.pois?.map(poi => poi.id)).toEqual(['p', 'p_2', 'p_3']);
  });

  it('validates asset urls and field names', () => {
    expect(isValidScene3DUrl('https://example.com/a.glb')).toBe(true);
    expect(isValidScene3DUrl('dashboard-models/a.glb')).toBe(true);
    expect(isValidScene3DUrl('/api/files/view?path=a.glb')).toBe(true);
    expect(isValidScene3DUrl('javascript:alert(1)')).toBe(false);
    expect(isValidScene3DUrl('../secret.glb')).toBe(false);
    expect(isValidScene3DField('poi_id')).toBe(true);
    expect(isValidScene3DField('poi-id')).toBe(false);
  });
});
