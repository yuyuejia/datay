<template>
  <div v-if="scene" class="scene3d-config">
    <div class="scene3d-config-hint">3D 场景组件：支持内置演示园区与 glTF/GLB 模型；标注点可绑定数据集字段，点击标注可联动或下钻。</div>

    <el-collapse v-model="openSections">
      <el-collapse-item name="model" title="场景与模型">
        <label>场景来源</label>
        <el-radio-group v-model="scene.source" size="small">
          <el-radio-button value="demo">内置演示园区</el-radio-button>
          <el-radio-button value="gltf">glTF 模型</el-radio-button>
        </el-radio-group>

        <template v-if="scene.source === 'gltf'">
          <label>模型地址</label>
          <el-input v-model="scene.url" placeholder="上传 .glb 或填写 https:// / dashboard-models/ 路径" clearable />
          <div class="scene3d-config-actions">
            <el-button size="small" :loading="uploading" @click="fileInput?.click()">上传 .glb</el-button>
            <span class="scene3d-config-hint">单文件 glb，贴图需内嵌，最大 50MB。</span>
          </div>
          <input ref="fileInput" type="file" accept=".glb,.gltf" class="scene3d-file-input" @change="onFileChange" />

          <label>模型缩放</label>
          <el-input-number v-model="scene.model.scale" :min="0.01" :max="100" :step="0.1" :controls="false" style="width: 100%" />
          <label>模型位置（X / Y / Z）</label>
          <div class="scene3d-vec3">
            <el-input-number v-model="scene.model.position[0]" :controls="false" />
            <el-input-number v-model="scene.model.position[1]" :controls="false" />
            <el-input-number v-model="scene.model.position[2]" :controls="false" />
          </div>
          <el-checkbox v-model="scene.options.autoFit">加载后自动适配相机</el-checkbox>
        </template>

        <el-checkbox v-model="scene.options.showGlassBox">显示玻璃罩（演示园区）</el-checkbox>
        <el-checkbox v-model="scene.options.autoRotate">自动旋转</el-checkbox>
      </el-collapse-item>

      <el-collapse-item name="camera" title="相机与视角">
        <label>视场角 FOV</label>
        <el-input-number v-model="scene.camera.fov" :min="20" :max="90" :step="1" :controls="false" style="width: 100%" />
        <label>相机位置（X / Y / Z）</label>
        <div class="scene3d-vec3">
          <el-input-number v-model="scene.camera.position[0]" :controls="false" />
          <el-input-number v-model="scene.camera.position[1]" :controls="false" />
          <el-input-number v-model="scene.camera.position[2]" :controls="false" />
        </div>
        <label>看向目标（X / Y / Z）</label>
        <div class="scene3d-vec3">
          <el-input-number v-model="scene.camera.target[0]" :controls="false" />
          <el-input-number v-model="scene.camera.target[1]" :controls="false" />
          <el-input-number v-model="scene.camera.target[2]" :controls="false" />
        </div>

        <div class="scene3d-config-row">
          <span>视角书签</span>
          <el-button size="small" text @click="addBookmark">+ 添加</el-button>
        </div>
        <div v-for="(bookmark, index) in scene.bookmarks" :key="bookmark.id" class="scene3d-list-row">
          <el-input v-model="bookmark.label" size="small" placeholder="如 全景" />
          <el-button text size="small" type="danger" @click="removeBookmark(index)">删除</el-button>
        </div>
        <div class="scene3d-config-hint">书签会渲染为场景左上角的页签；点击后相机飞行动画。</div>
      </el-collapse-item>

      <el-collapse-item name="mapping" title="数据映射">
        <div class="scene3d-config-hint">POI 的 id 与 keyField 取值匹配，状态/数值驱动颜色、大小与标签。</div>
        <label>关联字段 keyField</label>
        <el-select v-model="scene.mapping.keyField" size="small" filterable allow-create clearable style="width: 100%">
          <el-option v-for="field in fields" :key="field.name" :label="`${field.label}（${field.name}）`" :value="field.name" />
        </el-select>
        <label>数值字段 valueField</label>
        <el-select v-model="scene.mapping.valueField" size="small" filterable allow-create clearable style="width: 100%">
          <el-option v-for="field in numericFields" :key="field.name" :label="`${field.label}（${field.name}）`" :value="field.name" />
        </el-select>
        <label>状态字段 statusField</label>
        <el-select v-model="scene.mapping.statusField" size="small" filterable allow-create clearable style="width: 100%">
          <el-option v-for="field in fields" :key="field.name" :label="`${field.label}（${field.name}）`" :value="field.name" />
        </el-select>
        <label>标签覆盖字段 labelField</label>
        <el-select v-model="scene.mapping.labelField" size="small" filterable allow-create clearable style="width: 100%">
          <el-option v-for="field in fields" :key="field.name" :label="`${field.label}（${field.name}）`" :value="field.name" />
        </el-select>
        <label>数值单位</label>
        <el-input v-model="scene.mapping.unit" size="small" placeholder="如 mg/L、%" maxlength="16" />

        <div class="scene3d-config-row">
          <span>数值阈值颜色</span>
          <el-button size="small" text @click="addThreshold">+ 添加</el-button>
        </div>
        <div v-for="(threshold, index) in scene.mapping.thresholds" :key="index" class="scene3d-threshold-row">
          <span>≤</span>
          <el-input-number v-model="threshold.upTo" :controls="false" size="small" />
          <el-color-picker v-model="threshold.color" size="small" />
          <el-button text size="small" type="danger" @click="removeThreshold(index)">删除</el-button>
        </div>
        <div class="scene3d-config-hint">状态色优先于阈值色；状态支持 normal / warning / alarm / offline 及中文。</div>
      </el-collapse-item>

      <el-collapse-item name="pois" title="三维标注点">
        <div class="scene3d-config-row">
          <span>标注点（{{ scene.pois.length }} / 50）</span>
          <div>
            <el-button size="small" :type="editMode ? 'primary' : 'default'" @click="emit('toggle-edit')">
              {{ editMode ? '点选中（点击场景添加）' : '点选添加' }}
            </el-button>
            <el-button size="small" @click="emit('add-poi')">+ 添加</el-button>
          </div>
        </div>
        <div v-for="(poi, index) in scene.pois" :key="poi.id" class="scene3d-poi-card">
          <div class="scene3d-poi-head">
            <el-input v-model="poi.label" size="small" placeholder="标注文案" maxlength="60" />
            <el-button text size="small" type="danger" @click="removePoi(index)">删除</el-button>
          </div>
          <div class="scene3d-poi-grid">
            <el-input v-model="poi.id" size="small" placeholder="id，如 site" maxlength="64" />
            <el-color-picker v-model="poi.color" size="small" />
            <el-input-number v-model="poi.size" :min="0.2" :max="5" :step="0.1" :controls="false" size="small" />
          </div>
          <div class="scene3d-vec3">
            <el-input-number v-model="poi.position[0]" :controls="false" size="small" />
            <el-input-number v-model="poi.position[1]" :controls="false" size="small" />
            <el-input-number v-model="poi.position[2]" :controls="false" size="small" />
          </div>
        </div>
        <div class="scene3d-config-hint">开启「点选添加」后，点击场景地面可在该位置新增标注点。</div>
      </el-collapse-item>

      <el-collapse-item name="options" title="显示选项">
        <el-checkbox v-model="scene.options.showLabels">显示标注</el-checkbox>
        <el-checkbox v-model="scene.options.showTabs">显示视角页签</el-checkbox>
        <el-checkbox v-model="scene.options.showLegend">显示状态图例</el-checkbox>
        <label>WebGL 不可用时的静态图</label>
        <el-input v-model="scene.options.fallbackImage" size="small" placeholder="https:// 或文件存储路径" clearable />
      </el-collapse-item>
    </el-collapse>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';

import type { DashboardField } from '@/shared/dashboard/field-defaults';
import { DEFAULT_SCENE3D_CAMERA } from '@/shared/dashboard/scene3d/defaults';
import type {
  DashboardWidget,
  Scene3DBookmark,
  Scene3DCamera,
  Scene3DMapping,
  Scene3DModel,
  Scene3DOptions,
  Scene3DPoi,
  Scene3DSpec,
} from '@/shared/dashboard/types';

const props = defineProps<{
  widget: DashboardWidget;
  fields?: DashboardField[];
  uploading?: boolean;
  editMode?: boolean;
}>();

const emit = defineEmits<{
  upload: [file: File];
  'toggle-edit': [];
  'add-poi': [];
}>();

interface NormalizedScene3D extends Required<Scene3DSpec> {
  model: Required<Scene3DModel>;
  camera: Scene3DCamera;
  bookmarks: Scene3DBookmark[];
  pois: Scene3DPoi[];
  mapping: Scene3DMapping;
  options: Required<Scene3DOptions>;
}

const openSections = ref<string[]>(['model', 'mapping', 'pois']);
const fileInput = ref<HTMLInputElement | null>(null);

const scene = computed<NormalizedScene3D>(() => props.widget.scene3d as NormalizedScene3D);

const numericFields = computed(() => (props.fields ?? []).filter(field => field.numeric));

function onFileChange(event: Event): void {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  if (file) {
    emit('upload', file);
  }
  input.value = '';
}

function addBookmark(): void {
  if (!scene.value.bookmarks) {
    scene.value.bookmarks = [];
  }
  if (scene.value.bookmarks.length >= 12) {
    return;
  }
  const index = scene.value.bookmarks.length + 1;
  scene.value.bookmarks.push({
    id: `bm_${Date.now()}_${index}`,
    label: `视角 ${index}`,
    position: [...DEFAULT_SCENE3D_CAMERA.position],
    target: [...DEFAULT_SCENE3D_CAMERA.target],
  });
}

function removeBookmark(index: number): void {
  scene.value.bookmarks?.splice(index, 1);
}

function addThreshold(): void {
  if (!scene.value.mapping.thresholds) {
    scene.value.mapping.thresholds = [];
  }
  if (scene.value.mapping.thresholds.length >= 10) {
    return;
  }
  scene.value.mapping.thresholds.push({ upTo: 0, color: '#2fa8ff' });
}

function removeThreshold(index: number): void {
  scene.value.mapping.thresholds?.splice(index, 1);
}

function removePoi(index: number): void {
  scene.value.pois?.splice(index, 1);
}
</script>

<style scoped>
.scene3d-config {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.scene3d-config-hint {
  color: var(--el-text-color-secondary);
  font-size: 11px;
  line-height: 1.5;
}

.scene3d-config :deep(.el-collapse-item__header) {
  font-size: 12px;
  font-weight: 600;
}

.scene3d-config :deep(.el-collapse-item__content) {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding-bottom: 10px;
}

.scene3d-config label {
  margin-top: 4px;
  color: var(--el-text-color-regular);
  font-size: 12px;
}

.scene3d-config-actions {
  display: flex;
  gap: 8px;
  align-items: center;
}

.scene3d-file-input {
  display: none;
}

.scene3d-vec3 {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 4px;
}

.scene3d-vec3 :deep(.el-input-number) {
  width: 100%;
}

.scene3d-config-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 4px;
  color: var(--el-text-color-regular);
  font-size: 12px;
}

.scene3d-list-row {
  display: flex;
  gap: 4px;
  align-items: center;
}

.scene3d-list-row :deep(.el-input) {
  flex: 1;
}

.scene3d-threshold-row {
  display: flex;
  gap: 6px;
  align-items: center;
}

.scene3d-threshold-row :deep(.el-input-number) {
  width: 80px;
}

.scene3d-poi-card {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px;
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
}

.scene3d-poi-head {
  display: flex;
  gap: 6px;
  align-items: center;
}

.scene3d-poi-head :deep(.el-input) {
  flex: 1;
}

.scene3d-poi-grid {
  display: grid;
  grid-template-columns: 1fr auto auto;
  gap: 6px;
  align-items: center;
}
</style>
