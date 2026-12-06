import type { Scene3DBookmark, Scene3DCamera, Scene3DMapping, Scene3DOptions, Scene3DPoi, Scene3DSpec, Scene3DVec3 } from '../types';

/** 3D 场景默认相机：等距俯视，能同时看到园区与玻璃罩。 */
export const DEFAULT_SCENE3D_CAMERA: Scene3DCamera = {
  fov: 38,
  position: [44, 38, 50],
  target: [0, 2, 0],
  minDistance: 10,
  maxDistance: 140,
};

export const DEFAULT_SCENE3D_BOOKMARKS: Scene3DBookmark[] = [
  { id: 'overview', label: '全景', position: [44, 38, 50], target: [0, 2, 0] },
  { id: 'core', label: '核心装置区', position: [20, 16, 24], target: [-1, 3, 0] },
  { id: 'remediation', label: '修复作业区', position: [-28, 20, 24], target: [-4, 1, 3] },
];

export const DEFAULT_SCENE3D_POIS: Scene3DPoi[] = [
  { id: 'site', label: '场地实景模型', position: [-12, 5.4, -8], offset: [-120, -92], size: 1.1 },
  { id: 'plume', label: '污染羽流模型', position: [-1, 7.6, 2], offset: [-30, -132], size: 1.2 },
  { id: 'geology', label: '地层结构模型', position: [9, 7.2, -3], offset: [72, -82], size: 1.1 },
  { id: 'prediction', label: '修复效果预测', position: [12, 6.4, 7], offset: [96, -32], size: 1.1 },
  { id: 'risk', label: '风险预警', position: [2, 4.8, 10], offset: [-150, -28], size: 1.3 },
];

export const DEFAULT_SCENE3D_MAPPING: Scene3DMapping = {
  keyField: 'poi_id',
  valueField: 'value',
  statusField: 'status',
  labelField: 'label',
  unit: '',
  thresholds: [],
};

export const DEFAULT_SCENE3D_OPTIONS: Required<Scene3DOptions> = {
  showLabels: true,
  showTabs: true,
  showLegend: true,
  autoRotate: false,
  autoFit: true,
  showGlassBox: true,
  transparentBackground: false,
  fallbackImage: '',
};

export const DEFAULT_SCENE3D_SPEC: Scene3DSpec = {
  source: 'demo',
  url: '',
  model: { scale: 1, position: [0, 0, 0], rotation: [0, 0, 0] },
  camera: DEFAULT_SCENE3D_CAMERA,
  bookmarks: DEFAULT_SCENE3D_BOOKMARKS,
  pois: DEFAULT_SCENE3D_POIS,
  mapping: DEFAULT_SCENE3D_MAPPING,
  options: DEFAULT_SCENE3D_OPTIONS,
};

export const SCENE3D_LIMITS = {
  maxPois: 50,
  maxBookmarks: 12,
  maxThresholds: 10,
  maxLabelLength: 60,
  maxUrlLength: 1024,
};

const clamp = (value: number, min: number, max: number): number => Math.min(max, Math.max(min, value));

const asNumber = (value: unknown, fallback: number): number => {
  const parsed = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(parsed) ? parsed : fallback;
};

const asVec3 = (value: unknown, fallback: Scene3DVec3, min = -10000, max = 10000): Scene3DVec3 => {
  const items = Array.isArray(value) ? value : [];
  return [0, 1, 2].map(index => clamp(asNumber(items[index], fallback[index]), min, max)) as Scene3DVec3;
};

/** 前端兜底归一化：后端已归一化的 spec 可以安全通过，旧数据/预览草稿也能拿到完整默认值。 */
export function normalizeScene3DSpec(raw?: Scene3DSpec | null): Scene3DSpec {
  const input = raw ?? {};
  const cameraInput = input.camera ?? DEFAULT_SCENE3D_CAMERA;
  const minDistance = clamp(asNumber(cameraInput.minDistance, 8), 0, 1000);
  const maxDistance = clamp(asNumber(cameraInput.maxDistance, 90), Math.max(minDistance, 1), 5000);
  const bookmarks = Array.isArray(input.bookmarks) ? input.bookmarks : DEFAULT_SCENE3D_BOOKMARKS;
  const pois = Array.isArray(input.pois) ? input.pois : DEFAULT_SCENE3D_POIS;
  const mappingInput = input.mapping ?? DEFAULT_SCENE3D_MAPPING;
  const optionsInput = input.options ?? DEFAULT_SCENE3D_OPTIONS;
  const modelInput = input.model ?? {};

  const seenBookmarkIds = new Set<string>();
  const normalizedBookmarks = bookmarks.slice(0, SCENE3D_LIMITS.maxBookmarks).map((bookmark, index) => {
    const id = normalizeId(bookmark?.id, `bm_${index + 1}`, seenBookmarkIds);
    return {
      id,
      label: (bookmark?.label || `视角 ${index + 1}`).slice(0, 40),
      position: asVec3(bookmark?.position, DEFAULT_SCENE3D_CAMERA.position, -10000, 10000),
      target: asVec3(bookmark?.target, DEFAULT_SCENE3D_CAMERA.target, -10000, 10000),
    };
  });

  const seenPoiIds = new Set<string>();
  const normalizedPois = pois.slice(0, SCENE3D_LIMITS.maxPois).map((poi, index) => {
    const id = normalizeId(poi?.id, `poi_${index + 1}`, seenPoiIds);
    const offset = Array.isArray(poi?.offset) ? poi.offset : undefined;
    return {
      id,
      label: (poi?.label || `标注 ${index + 1}`).slice(0, SCENE3D_LIMITS.maxLabelLength),
      position: asVec3(poi?.position, [0, 1, 0], -10000, 10000),
      ...(poi?.color ? { color: poi.color } : {}),
      ...(offset
        ? { offset: [clamp(asNumber(offset[0], 0), -400, 400), clamp(asNumber(offset[1], 0), -400, 400)] as [number, number] }
        : {}),
      size: clamp(asNumber(poi?.size, 1), 0.2, 5),
    };
  });

  const thresholds = Array.isArray(mappingInput.thresholds)
    ? mappingInput.thresholds
        .slice(0, SCENE3D_LIMITS.maxThresholds)
        .map(item => ({ upTo: asNumber(item?.upTo, 0), color: item?.color || '#2fa8ff' }))
        .sort((left, right) => left.upTo - right.upTo)
    : [];

  return {
    source: input.source === 'gltf' ? 'gltf' : 'demo',
    url: typeof input.url === 'string' ? input.url.trim().slice(0, SCENE3D_LIMITS.maxUrlLength) : '',
    model: {
      scale: clamp(asNumber(modelInput.scale, 1), 0.01, 100),
      position: asVec3(modelInput.position, [0, 0, 0], -10000, 10000),
      rotation: asVec3(modelInput.rotation, [0, 0, 0], -360, 360),
    },
    camera: {
      fov: clamp(asNumber(cameraInput.fov, 38), 20, 90),
      position: asVec3(cameraInput.position, DEFAULT_SCENE3D_CAMERA.position, -10000, 10000),
      target: asVec3(cameraInput.target, DEFAULT_SCENE3D_CAMERA.target, -10000, 10000),
      minDistance,
      maxDistance,
    },
    bookmarks: normalizedBookmarks,
    pois: normalizedPois,
    mapping: {
      keyField: normalizeField(mappingInput.keyField) || DEFAULT_SCENE3D_MAPPING.keyField,
      valueField: normalizeField(mappingInput.valueField) || '',
      statusField: normalizeField(mappingInput.statusField) || '',
      labelField: normalizeField(mappingInput.labelField) || '',
      unit: typeof mappingInput.unit === 'string' ? mappingInput.unit.slice(0, 16) : '',
      thresholds,
    },
    options: {
      showLabels: optionsInput.showLabels !== false,
      showTabs: optionsInput.showTabs !== false,
      showLegend: optionsInput.showLegend !== false,
      autoRotate: optionsInput.autoRotate === true,
      autoFit: optionsInput.autoFit !== false,
      showGlassBox: optionsInput.showGlassBox !== false,
      transparentBackground: optionsInput.transparentBackground === true,
      fallbackImage: typeof optionsInput.fallbackImage === 'string' ? optionsInput.fallbackImage.slice(0, SCENE3D_LIMITS.maxUrlLength) : '',
    },
  };
}

function normalizeId(value: unknown, fallback: string, seen: Set<string>): string {
  let id = typeof value === 'string' && value.trim() ? value.trim().slice(0, 64) : fallback;
  while (seen.has(id)) {
    id = `${id}_${seen.size + 1}`;
  }
  seen.add(id);
  return id;
}

function normalizeField(value: unknown): string {
  return typeof value === 'string' ? value.trim().slice(0, 128) : '';
}

/** 由后端/前端共用的字段名合法性：字段名只允许常见标识符与点号。 */
export function isValidScene3DField(value: string): boolean {
  return /^[A-Za-z_][A-Za-z0-9_.]{0,127}$/.test(value);
}

export function isValidScene3DUrl(value: string): boolean {
  if (!value) {
    return true;
  }
  if (value.length > SCENE3D_LIMITS.maxUrlLength || value.includes('..')) {
    return false;
  }
  return /^(https?:\/\/|\/|dashboard-models\/|[A-Za-z0-9_-]+\/)/i.test(value) && !/^javascript:/i.test(value);
}
