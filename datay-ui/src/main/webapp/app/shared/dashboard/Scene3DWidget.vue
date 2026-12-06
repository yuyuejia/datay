<template>
  <div
    class="scene3d-widget"
    :class="{ 'is-dark': theme === 'dark', 'is-editable': editable, 'is-transparent': spec.options?.transparentBackground }"
  >
    <div ref="hostRef" class="scene3d-host"></div>

    <div v-if="spec.options?.showTabs !== false && spec.bookmarks?.length" class="scene3d-tabs" @pointerdown.stop>
      <button
        v-for="bookmark in spec.bookmarks"
        :key="bookmark.id"
        type="button"
        class="scene3d-tab"
        :class="{ 'is-active': activeBookmark === bookmark.id }"
        @click="focusBookmark(bookmark)"
      >
        {{ bookmark.label }}
      </button>
    </div>

    <div v-if="spec.options?.showLabels !== false" class="scene3d-label-layer">
      <svg class="scene3d-lines" :width="viewport.width" :height="viewport.height" aria-hidden="true">
        <g v-for="label in visibleLabels" :key="`line-${label.id}`">
          <line
            :x1="label.lineX1"
            :y1="label.lineY1"
            :x2="label.lineX2"
            :y2="label.lineY2"
            :stroke="stateOf(label.id).color"
            stroke-width="1"
            stroke-dasharray="3 3"
            opacity="0.7"
          />
          <circle :cx="label.anchorX" :cy="label.anchorY" r="2.2" :fill="stateOf(label.id).color" />
        </g>
      </svg>
      <button
        v-for="label in visibleLabels"
        :key="label.id"
        type="button"
        class="scene3d-label"
        :class="{ 'is-selected': selectedId === label.id }"
        :style="{
          left: `${label.x}px`,
          top: `${label.y}px`,
          width: `${label.width}px`,
          height: `${label.height}px`,
          borderColor: stateOf(label.id).color,
        }"
        @pointerdown.stop
        @click.stop="selectPoi(label.id)"
      >
        <span class="scene3d-label-title">{{ stateOf(label.id).label }}</span>
        <span v-if="stateOf(label.id).valueText" class="scene3d-label-value">{{ stateOf(label.id).valueText }}</span>
        <span class="scene3d-label-dot" :style="{ backgroundColor: stateOf(label.id).color }"></span>
      </button>
    </div>

    <div v-if="spec.options?.showLegend !== false && legend.length" class="scene3d-legend">
      <span v-for="item in legend" :key="item.key" class="scene3d-legend-item">
        <i :style="{ backgroundColor: item.color }"></i>{{ item.label }}
      </span>
    </div>

    <div v-if="notice" class="scene3d-notice" role="status">{{ notice }}</div>
    <div v-if="loading" class="scene3d-loading">
      <span class="scene3d-spinner"></span>
      3D 场景加载中
    </div>

    <div v-if="fallback" class="scene3d-fallback">
      <img v-if="fallbackImageUrl" :src="fallbackImageUrl" alt="3D 场景静态视图" class="scene3d-fallback-image" />
      <div class="scene3d-fallback-body">
        <strong>当前环境不支持 WebGL</strong>
        <span>已切换为静态视图；标注数据仍会随筛选更新。</span>
        <div class="scene3d-fallback-pois">
          <span v-for="poi in spec.pois" :key="poi.id" class="scene3d-fallback-poi" :style="{ borderColor: stateOf(poi.id).color }">
            {{ stateOf(poi.id).label }}
            <em v-if="stateOf(poi.id).valueText">{{ stateOf(poi.id).valueText }}</em>
          </span>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import axios from 'axios';
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';

import type { DashboardTheme, DashboardWidget, DatasetResult, Scene3DBookmark, Scene3DPoi, Scene3DSpec } from './types';
import { buildDemoScene3DPoiStates, buildScene3DPoiStates, collectScene3DStatuses } from './scene3d/data-mapping';
import type { Scene3DPoiState } from './scene3d/data-mapping';
import { layoutScene3DLabels } from './scene3d/labels';
import type { Scene3DLabelLayout, Scene3DProjectedPoint } from './scene3d/labels';
import { normalizeScene3DSpec } from './scene3d/defaults';
import type { Scene3DEngine } from './scene3d/engine';

const props = withDefaults(
  defineProps<{
    widget: DashboardWidget;
    result?: DatasetResult;
    theme?: DashboardTheme;
    palette?: string[];
    editable?: boolean;
    selectedPoiId?: string | null;
  }>(),
  {
    result: undefined,
    theme: 'dark',
    palette: () => [],
    editable: false,
    selectedPoiId: null,
  },
);

const emit = defineEmits<{
  select: [poiId: string, poi: Scene3DPoi];
  groundPick: [x: number, z: number];
}>();

const hostRef = ref<HTMLElement | null>(null);
const viewport = ref({ width: 0, height: 0 });
const labels = ref<Scene3DLabelLayout[]>([]);
const activeBookmark = ref('');
const selectedId = ref<string | null>(props.selectedPoiId ?? null);
const loading = ref(true);
const fallback = ref(false);
const notice = ref('');
const fallbackImageUrl = ref('');

let engine: Scene3DEngine | null = null;
let disposed = false;
let fallbackObjectUrl: string | null = null;
let specUpdateTimer: ReturnType<typeof setTimeout> | null = null;
let loadedFallbackPath = '';

const spec = computed<Scene3DSpec>(() => normalizeScene3DSpec(props.widget.scene3d));
const accentColor = computed(() => props.palette?.[0] || '#2fa8ff');
const stateMap = computed<Record<string, Scene3DPoiState>>(() => {
  const rows = props.result?.rows ?? [];
  if (rows.length > 0) {
    return buildScene3DPoiStates(spec.value, rows, accentColor.value);
  }
  return buildDemoScene3DPoiStates(spec.value.pois ?? [], accentColor.value);
});
const legend = computed(() => collectScene3DStatuses(stateMap.value));
const visibleLabels = computed(() => labels.value.filter(label => label.visible));

const stateOf = (id: string): Scene3DPoiState => {
  const state = stateMap.value[id];
  if (state) {
    return state;
  }
  const poi = spec.value.pois?.find(item => item.id === id);
  return {
    id,
    label: poi?.label ?? id,
    color: poi?.color || accentColor.value,
    scale: 1,
    valueText: '',
  };
};

const supportsWebGL = (): boolean => {
  try {
    const canvas = document.createElement('canvas');
    return !!(window.WebGL2RenderingContext && canvas.getContext('webgl2')) || !!canvas.getContext('webgl');
  } catch {
    return false;
  }
};

const updateViewport = () => {
  const host = hostRef.value;
  if (!host) {
    return;
  }
  viewport.value = { width: host.clientWidth || 1, height: host.clientHeight || 1 };
};

const updateLabels = (points: Scene3DProjectedPoint[]) => {
  const host = hostRef.value;
  if (host) {
    viewport.value = { width: host.clientWidth || 1, height: host.clientHeight || 1 };
  }
  labels.value = layoutScene3DLabels(points, viewport.value);
};

const initEngine = async () => {
  await Promise.resolve();
  if (disposed) {
    return;
  }
  updateViewport();
  if (!hostRef.value || !supportsWebGL()) {
    fallback.value = true;
    loading.value = false;
    return;
  }
  try {
    const module = await import('./scene3d/engine');
    if (disposed || !hostRef.value) {
      return;
    }
    engine = new module.Scene3DEngine({
      container: hostRef.value,
      spec: spec.value,
      themeColor: accentColor.value,
      editable: props.editable,
      onSelect: (poi, state) => {
        selectedId.value = poi.id;
        emit('select', poi.id, poi);
        if (state?.valueText) {
          notice.value = `${state.label} · ${state.valueText}`;
        }
      },
      onGroundPick: (x, z) => emit('groundPick', x, z),
      onFrame: points => updateLabels(points),
      onReady: () => {
        loading.value = false;
      },
      onError: message => {
        notice.value = message;
      },
      onInteract: () => {
        activeBookmark.value = '';
      },
    });
    engine.setStates(stateMap.value);
    if (props.selectedPoiId) {
      engine.setSelected(props.selectedPoiId);
    }
  } catch (error) {
    fallback.value = true;
    loading.value = false;
    notice.value = error instanceof Error ? `3D 引擎加载失败：${error.message}` : '3D 引擎加载失败';
  }
};

onMounted(() => {
  activeBookmark.value = spec.value.bookmarks?.[0]?.id ?? '';
  void initEngine();
  loadFallbackImage();
});

watch(
  () => props.widget.scene3d,
  () => {
    // 设计器里改文案/坐标会连续触发，防抖后再重建场景，避免每敲一个字都重绘。
    if (specUpdateTimer) {
      clearTimeout(specUpdateTimer);
    }
    specUpdateTimer = setTimeout(() => {
      engine?.updateSpec(spec.value);
      engine?.setStates(stateMap.value);
      loadFallbackImage();
    }, 120);
  },
  { deep: true },
);

watch(
  stateMap,
  states => {
    engine?.setStates(states);
  },
  { deep: true },
);

watch(accentColor, color => engine?.setThemeColor(color));

watch(
  () => spec.value.bookmarks?.map(bookmark => bookmark.id).join('|') ?? '',
  () => {
    if (!spec.value.bookmarks?.some(bookmark => bookmark.id === activeBookmark.value)) {
      activeBookmark.value = spec.value.bookmarks?.[0]?.id ?? '';
    }
  },
);

watch(
  () => props.editable,
  editable => engine?.setEditable(!!editable),
);

watch(
  () => props.selectedPoiId,
  selected => {
    selectedId.value = selected ?? null;
    engine?.setSelected(selected);
  },
);

onBeforeUnmount(() => {
  disposed = true;
  if (specUpdateTimer) {
    clearTimeout(specUpdateTimer);
    specUpdateTimer = null;
  }
  engine?.dispose();
  engine = null;
  if (fallbackObjectUrl) {
    URL.revokeObjectURL(fallbackObjectUrl);
    fallbackObjectUrl = null;
  }
});

function focusBookmark(bookmark: Scene3DBookmark): void {
  activeBookmark.value = bookmark.id;
  engine?.flyToBookmark(bookmark);
}

function selectPoi(id: string): void {
  selectedId.value = id;
  engine?.selectPoi(id);
}

async function loadFallbackImage(): Promise<void> {
  const path = spec.value.options?.fallbackImage?.trim() ?? '';
  if (path === loadedFallbackPath) {
    return;
  }
  loadedFallbackPath = path;
  if (fallbackObjectUrl) {
    URL.revokeObjectURL(fallbackObjectUrl);
    fallbackObjectUrl = null;
  }
  fallbackImageUrl.value = '';
  if (!path) {
    return;
  }
  try {
    if (/^(https?:|data:|blob:)/i.test(path) || (path.startsWith('/') && !path.startsWith('/api/'))) {
      fallbackImageUrl.value = path;
      return;
    }
    const directApi = path.startsWith('api/') || path.startsWith('/api/');
    const response = await axios.get(directApi ? path : 'api/files/view', {
      responseType: 'blob',
      ...(directApi ? {} : { params: { path } }),
    });
    if (disposed) {
      return;
    }
    fallbackObjectUrl = URL.createObjectURL(response.data);
    fallbackImageUrl.value = fallbackObjectUrl;
  } catch {
    // 静态兜底图加载失败时保留文字降级。
  }
}
</script>

<style scoped>
.scene3d-widget {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  color: var(--dashboard-text, #e5e7eb);
  background:
    radial-gradient(ellipse at 50% 70%, rgb(25 73 99 / 35%), transparent 60%),
    linear-gradient(180deg, #07111c 0%, #0a1a27 55%, #071019 100%);
  border-radius: inherit;
}

.scene3d-widget.is-transparent {
  background: transparent;
}

.scene3d-widget.is-transparent::after {
  display: none;
}

.scene3d-widget::after {
  position: absolute;
  inset: 0;
  z-index: 2;
  pointer-events: none;
  content: '';
  background: radial-gradient(ellipse at 50% 45%, transparent 42%, rgb(2 8 14 / 58%) 100%);
}

.scene3d-host {
  position: absolute;
  inset: 0;
}

.scene3d-host :deep(canvas) {
  display: block;
  width: 100%;
  height: 100%;
}

.scene3d-tabs {
  position: absolute;
  top: 12px;
  left: 14px;
  z-index: 4;
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-width: calc(100% - 28px);
}

.scene3d-tab {
  padding: 5px 12px;
  color: #a9cce0;
  font-size: 12px;
  background: rgb(7 20 32 / 72%);
  border: 1px solid rgb(95 224 255 / 28%);
  border-radius: 3px;
  cursor: pointer;
  transition: all 0.2s ease;
}

.scene3d-tab:hover {
  color: #dff6ff;
  border-color: rgb(95 224 255 / 65%);
}

.scene3d-tab.is-active {
  color: #04121c;
  background: linear-gradient(135deg, #5fe0ff, #2fa8ff);
  border-color: #5fe0ff;
  box-shadow: 0 0 14px rgb(47 168 255 / 45%);
}

.scene3d-label-layer {
  position: absolute;
  inset: 0;
  z-index: 3;
  pointer-events: none;
}

.scene3d-lines {
  position: absolute;
  inset: 0;
  overflow: visible;
  pointer-events: none;
}

.scene3d-label {
  position: absolute;
  display: flex;
  flex-direction: column;
  justify-content: center;
  box-sizing: border-box;
  padding: 5px 10px 5px 12px;
  overflow: hidden;
  color: #dff6ff;
  text-align: left;
  background: linear-gradient(90deg, rgb(6 22 36 / 94%), rgb(6 22 36 / 72%));
  border: 1px solid rgb(95 224 255 / 55%);
  border-left-width: 3px;
  border-radius: 3px;
  box-shadow: 0 4px 18px rgb(0 0 0 / 30%);
  cursor: pointer;
  pointer-events: auto;
  backdrop-filter: blur(4px);
}

.scene3d-label:hover,
.scene3d-label.is-selected {
  background: linear-gradient(90deg, rgb(12 44 66 / 96%), rgb(8 30 48 / 82%));
  box-shadow: 0 0 18px rgb(47 168 255 / 35%);
}

.scene3d-label-title {
  overflow: hidden;
  font-size: 12px;
  font-weight: 600;
  line-height: 1.25;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.scene3d-label-value {
  margin-top: 1px;
  overflow: hidden;
  color: #7fe3ff;
  font-size: 11px;
  line-height: 1.2;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.scene3d-label-dot {
  position: absolute;
  top: 8px;
  right: 7px;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  box-shadow: 0 0 8px currentcolor;
}

.scene3d-legend {
  position: absolute;
  right: 14px;
  bottom: 12px;
  z-index: 4;
  display: flex;
  gap: 10px;
  padding: 5px 10px;
  color: #9fbfd4;
  font-size: 11px;
  background: rgb(7 20 32 / 68%);
  border: 1px solid rgb(95 224 255 / 20%);
  border-radius: 3px;
}

.scene3d-legend-item {
  display: inline-flex;
  gap: 5px;
  align-items: center;
}

.scene3d-legend-item i {
  width: 7px;
  height: 7px;
  border-radius: 50%;
}

.scene3d-notice {
  position: absolute;
  top: 12px;
  right: 14px;
  z-index: 5;
  max-width: 46%;
  padding: 6px 10px;
  overflow: hidden;
  color: #ffd8a8;
  font-size: 11px;
  text-overflow: ellipsis;
  white-space: nowrap;
  background: rgb(60 30 8 / 82%);
  border: 1px solid rgb(245 158 11 / 45%);
  border-radius: 3px;
}

.scene3d-loading {
  position: absolute;
  inset: 0;
  z-index: 6;
  display: flex;
  gap: 10px;
  align-items: center;
  justify-content: center;
  color: #8fc6e4;
  font-size: 12px;
  letter-spacing: 1px;
  background: rgb(5 14 23 / 55%);
  pointer-events: none;
}

.scene3d-spinner {
  width: 16px;
  height: 16px;
  border: 2px solid rgb(95 224 255 / 25%);
  border-top-color: #5fe0ff;
  border-radius: 50%;
  animation: scene3d-spin 0.9s linear infinite;
}

@keyframes scene3d-spin {
  to {
    transform: rotate(360deg);
  }
}

.scene3d-fallback {
  position: absolute;
  inset: 0;
  z-index: 7;
  display: flex;
  flex-direction: column;
  background: #07111c;
}

.scene3d-fallback-image {
  width: 100%;
  height: 100%;
  object-fit: cover;
  opacity: 0.6;
}

.scene3d-fallback-body {
  position: absolute;
  inset: auto 16px 16px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px 14px;
  color: #b9d7e8;
  font-size: 12px;
  background: rgb(6 18 30 / 88%);
  border: 1px solid rgb(95 224 255 / 25%);
  border-radius: 4px;
}

.scene3d-fallback-body strong {
  color: #ffd8a8;
  font-size: 13px;
}

.scene3d-fallback-pois {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 4px;
}

.scene3d-fallback-poi {
  padding: 3px 8px;
  color: #dff6ff;
  border: 1px solid rgb(95 224 255 / 35%);
  border-left-width: 3px;
  border-radius: 2px;
}

.scene3d-fallback-poi em {
  margin-left: 6px;
  color: #7fe3ff;
  font-style: normal;
}
</style>
