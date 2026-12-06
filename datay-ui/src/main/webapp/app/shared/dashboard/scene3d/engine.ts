import * as THREE from 'three';
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js';
import { RoomEnvironment } from 'three/examples/jsm/environments/RoomEnvironment.js';

import { createDemoScene } from './demo-scene';
import type { DemoScene } from './demo-scene';
import type { Scene3DPoiState } from './data-mapping';
import type { Scene3DProjectedPoint } from './labels';
import { loadScene3DGltf } from './model.service';
import { normalizeScene3DSpec } from './defaults';
import type { Scene3DBookmark, Scene3DPoi, Scene3DSpec } from '../types';

export interface Scene3DEngineConfig {
  container: HTMLElement;
  spec?: Scene3DSpec;
  themeColor?: string;
  editable?: boolean;
  onSelect?: (poi: Scene3DPoi, state?: Scene3DPoiState) => void;
  onGroundPick?: (x: number, z: number) => void;
  onFrame?: (points: Scene3DProjectedPoint[]) => void;
  onReady?: () => void;
  onError?: (message: string) => void;
  onInteract?: () => void;
}

interface PoiMarker {
  poi: Scene3DPoi;
  group: THREE.Group;
  sphere: THREE.Mesh;
  ring: THREE.Mesh;
  beam: THREE.Mesh;
  baseScale: number;
}

interface CameraTween {
  startPosition: THREE.Vector3;
  endPosition: THREE.Vector3;
  startTarget: THREE.Vector3;
  endTarget: THREE.Vector3;
  startedAt: number;
  duration: number;
}

const THEME_COLOR = '#2fa8ff';
const LABEL_INTERVAL_MS = 33;
const POINTER_CLICK_TOLERANCE = 6;

/**
 * 3D 场景引擎：封装 Three.js 生命周期，Vue 层只负责标签/页签/图例与数据映射。
 *
 * <p>职责：渲染、相机、glTF/演示场景、POI 拾取与高亮、地面点选、标签锚点投影、资源释放。
 * 不负责数据查询与看板联动，避免 3D 能力与 BI 数据链路耦合。
 */
export class Scene3DEngine {
  private readonly container: HTMLElement;
  private readonly config: Scene3DEngineConfig;
  private readonly renderer: THREE.WebGLRenderer;
  private readonly scene = new THREE.Scene();
  private readonly camera: THREE.PerspectiveCamera;
  private readonly controls: OrbitControls;
  private readonly raycaster = new THREE.Raycaster();
  private readonly pointer = new THREE.Vector2();
  private readonly clock = new THREE.Clock();
  private readonly resizeObserver?: ResizeObserver;

  private spec: Scene3DSpec;
  private themeColor: string;
  private editable: boolean;
  private states: Record<string, Scene3DPoiState> = {};
  private demo: DemoScene;
  private modelGroup?: THREE.Group;
  private poiGroup = new THREE.Group();
  private poiMarkers = new Map<string, PoiMarker>();
  private poiMeshes: THREE.Object3D[] = [];
  private selectionRing: THREE.Mesh;
  private selectedId?: string;
  private hoveredId?: string;
  private cameraTween?: CameraTween;
  private lastLabelAt = 0;
  private disposed = false;
  private loadToken = 0;
  private environmentTexture?: THREE.Texture;

  constructor(config: Scene3DEngineConfig) {
    this.container = config.container;
    this.config = config;
    this.spec = normalizeScene3DSpec(config.spec);
    this.themeColor = config.themeColor || THEME_COLOR;
    this.editable = config.editable === true;

    this.renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true, powerPreference: 'high-performance' });
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
    this.renderer.setSize(this.width, this.height, false);
    this.renderer.outputColorSpace = THREE.SRGBColorSpace;
    this.renderer.toneMapping = THREE.ACESFilmicToneMapping;
    this.renderer.toneMappingExposure = 1.08;
    this.renderer.shadowMap.enabled = true;
    this.renderer.shadowMap.type = THREE.PCFSoftShadowMap;
    this.renderer.setClearColor(0x000000, 0);
    const canvas = this.renderer.domElement;
    canvas.className = 'scene3d-canvas';
    canvas.style.width = '100%';
    canvas.style.height = '100%';
    canvas.style.display = 'block';
    canvas.style.touchAction = 'none';
    this.container.appendChild(canvas);

    this.scene.fog = new THREE.FogExp2(0x07111c, 0.0075);
    this.camera = new THREE.PerspectiveCamera(this.spec.camera?.fov ?? 42, this.width / Math.max(1, this.height), 0.1, 2000);
    this.camera.position.fromArray(this.spec.camera?.position ?? [28, 22, 30]);
    this.camera.lookAt(new THREE.Vector3().fromArray(this.spec.camera?.target ?? [0, 2, 0]));

    this.controls = new OrbitControls(this.camera, canvas);
    this.controls.enableDamping = true;
    this.controls.dampingFactor = 0.07;
    this.controls.enablePan = false;
    this.controls.minPolarAngle = 0.18;
    this.controls.maxPolarAngle = Math.PI / 2.05;
    this.controls.autoRotateSpeed = 0.35;
    this.applyCameraSpec();
    this.controls.addEventListener('start', this.onControlsStart);

    this.addLights();
    this.addEnvironment();
    this.demo = createDemoScene();
    this.scene.add(this.demo.root);
    this.demo.glassBox.visible = this.spec.options?.showGlassBox !== false;
    this.poiGroup.name = 'scene3d-pois';
    this.scene.add(this.poiGroup);
    this.selectionRing = this.createSelectionRing();
    this.rebuildPois();
    this.applyOptionState();
    this.bindEvents();

    if (typeof ResizeObserver !== 'undefined') {
      this.resizeObserver = new ResizeObserver(() => this.resize());
      this.resizeObserver.observe(this.container);
    }
    this.resize();
    this.renderer.setAnimationLoop(this.animate);
    this.config.onReady?.();
    if (this.spec.source === 'gltf') {
      void this.loadModel();
    }
  }

  get width(): number {
    return Math.max(1, this.container.clientWidth || 1);
  }

  get height(): number {
    return Math.max(1, this.container.clientHeight || 1);
  }

  getSpec(): Scene3DSpec {
    return this.spec;
  }

  setStates(states: Record<string, Scene3DPoiState>): void {
    this.states = states;
    this.poiMarkers.forEach(marker => this.applyMarkerVisual(marker));
    this.applySelectionRing();
    this.emitLabels(performance.now(), true);
  }

  setSelected(id?: string | null): void {
    this.selectedId = id || undefined;
    this.poiMarkers.forEach(marker => this.applyMarkerVisual(marker));
    this.applySelectionRing();
  }

  selectPoi(id: string): void {
    const marker = this.poiMarkers.get(id);
    if (!marker) {
      return;
    }
    this.selectedId = id;
    this.poiMarkers.forEach(item => this.applyMarkerVisual(item));
    this.applySelectionRing();
    this.config.onSelect?.(marker.poi, this.states[id]);
  }

  setEditable(editable: boolean): void {
    this.editable = editable;
    this.renderer.domElement.style.cursor = editable ? 'crosshair' : 'grab';
  }

  setThemeColor(color: string): void {
    if (!color || color === this.themeColor) {
      return;
    }
    this.themeColor = color;
    this.poiMarkers.forEach(marker => {
      if (!marker.poi.color) {
        this.applyMarkerVisual(marker);
      }
    });
  }

  flyToBookmark(bookmark: Scene3DBookmark, duration = 900): void {
    this.flyTo(bookmark.position, bookmark.target, duration);
  }

  flyTo(position: [number, number, number], target: [number, number, number], duration = 900): void {
    if (this.disposed) {
      return;
    }
    this.cameraTween = {
      startPosition: this.camera.position.clone(),
      endPosition: new THREE.Vector3().fromArray(position),
      startTarget: this.controls.target.clone(),
      endTarget: new THREE.Vector3().fromArray(target),
      startedAt: performance.now(),
      duration: Math.max(120, duration),
    };
  }

  getView(): { position: [number, number, number]; target: [number, number, number] } {
    return {
      position: [this.camera.position.x, this.camera.position.y, this.camera.position.z],
      target: [this.controls.target.x, this.controls.target.y, this.controls.target.z],
    };
  }

  updateSpec(next?: Scene3DSpec): void {
    const previous = this.spec;
    this.spec = normalizeScene3DSpec(next);
    const sourceChanged = previous.source !== this.spec.source || previous.url !== this.spec.url;
    const modelTransformChanged = JSON.stringify(previous.model) !== JSON.stringify(this.spec.model);
    const poisChanged = JSON.stringify(previous.pois) !== JSON.stringify(this.spec.pois);
    const cameraChanged = JSON.stringify(previous.camera) !== JSON.stringify(this.spec.camera);
    if (poisChanged) {
      this.rebuildPois();
    }
    if (cameraChanged) {
      this.applyCameraSpec();
    }
    this.demo.glassBox.visible = this.spec.source !== 'gltf' && this.spec.options?.showGlassBox !== false;
    this.applyOptionState();
    if (sourceChanged) {
      void this.loadModel();
    } else if (modelTransformChanged && this.modelGroup) {
      this.applyModelTransform(this.modelGroup);
    }
  }

  resize(): void {
    if (this.disposed) {
      return;
    }
    const width = this.width;
    const height = this.height;
    this.camera.aspect = width / height;
    this.camera.updateProjectionMatrix();
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
    this.renderer.setSize(width, height, false);
    this.emitLabels(performance.now(), true);
  }

  dispose(): void {
    if (this.disposed) {
      return;
    }
    this.disposed = true;
    this.renderer.setAnimationLoop(null);
    this.resizeObserver?.disconnect();
    this.unbindEvents();
    this.controls.removeEventListener('start', this.onControlsStart);
    this.controls.dispose();
    disposeObject(this.scene);
    this.environmentTexture?.dispose();
    this.scene.clear();
    this.renderer.dispose();
    this.renderer.domElement.remove();
    this.poiMarkers.clear();
    this.poiMeshes = [];
  }

  // ------------------------------------------------------------------ scene

  private addLights(): void {
    const hemisphere = new THREE.HemisphereLight(0x9fd8ff, 0x0a1418, 1.2);
    this.scene.add(hemisphere);

    const key = new THREE.DirectionalLight(0xffffff, 2.6);
    key.position.set(24, 34, 20);
    key.castShadow = true;
    key.shadow.mapSize.set(2048, 2048);
    key.shadow.camera.near = 1;
    key.shadow.camera.far = 120;
    key.shadow.camera.left = -38;
    key.shadow.camera.right = 38;
    key.shadow.camera.top = 32;
    key.shadow.camera.bottom = -32;
    key.shadow.bias = -0.0004;
    key.shadow.normalBias = 0.03;
    this.scene.add(key);

    const fill = new THREE.DirectionalLight(0x4fa3d1, 0.85);
    fill.position.set(-22, 18, -20);
    this.scene.add(fill);
  }

  private addEnvironment(): void {
    try {
      const pmrem = new THREE.PMREMGenerator(this.renderer);
      const env = pmrem.fromScene(new RoomEnvironment(), 0.04);
      this.scene.environment = env.texture;
      this.environmentTexture = env.texture;
      this.scene.environmentIntensity = 0.42;
      pmrem.dispose();
    } catch {
      // 环境贴图失败不影响基础光照。
    }
  }

  private applyCameraSpec(): void {
    const camera = this.spec.camera;
    if (!camera) {
      return;
    }
    this.camera.fov = camera.fov;
    this.camera.updateProjectionMatrix();
    this.camera.position.fromArray(camera.position);
    this.controls.target.fromArray(camera.target);
    this.controls.minDistance = camera.minDistance ?? 8;
    this.controls.maxDistance = camera.maxDistance ?? 90;
    this.camera.lookAt(this.controls.target);
    this.controls.update();
  }

  private applyOptionState(): void {
    this.controls.autoRotate = this.spec.options?.autoRotate === true;
    this.controls.enablePan = false;
    this.renderer.domElement.style.cursor = this.editable ? 'crosshair' : 'grab';
  }

  // -------------------------------------------------------------------- poi

  private rebuildPois(): void {
    disposeObject(this.poiGroup);
    this.poiGroup.clear();
    this.poiMarkers.clear();
    this.poiMeshes = [];
    for (const poi of this.spec.pois ?? []) {
      const marker = this.createPoiMarker(poi);
      this.poiGroup.add(marker.group);
      this.poiMarkers.set(poi.id, marker);
      this.poiMeshes.push(marker.sphere, marker.ring);
    }
    this.applySelectionRing();
    this.emitLabels(performance.now(), true);
  }

  private createPoiMarker(poi: Scene3DPoi): PoiMarker {
    const group = new THREE.Group();
    group.position.fromArray(poi.position);
    group.userData.poiId = poi.id;

    const baseColor = poi.color || this.themeColor;
    const material = new THREE.MeshBasicMaterial({ color: new THREE.Color(baseColor), transparent: true, opacity: 0.95 });
    const sphere = new THREE.Mesh(new THREE.SphereGeometry(0.34, 18, 18), material);
    sphere.userData.poiId = poi.id;
    sphere.castShadow = false;
    group.add(sphere);

    const ringMaterial = new THREE.MeshBasicMaterial({ color: new THREE.Color(baseColor), transparent: true, opacity: 0.8 });
    const ring = new THREE.Mesh(new THREE.TorusGeometry(0.58, 0.035, 8, 40), ringMaterial);
    ring.userData.poiId = poi.id;
    group.add(ring);

    const beamMaterial = new THREE.MeshBasicMaterial({ color: new THREE.Color(baseColor), transparent: true, opacity: 0.28 });
    const beam = new THREE.Mesh(new THREE.CylinderGeometry(0.015, 0.015, Math.max(0.2, poi.position[1]), 6), beamMaterial);
    beam.position.y = -Math.max(0.1, poi.position[1]) / 2;
    group.add(beam);

    const baseScale = poi.size ?? 1;
    const marker: PoiMarker = { poi, group, sphere, ring, beam, baseScale };
    this.applyMarkerVisual(marker);
    return marker;
  }

  private applyMarkerVisual(marker: PoiMarker): void {
    const state = this.states[marker.poi.id];
    const color = state?.color || marker.poi.color || this.themeColor;
    const scale =
      marker.baseScale *
      (state?.scale ?? 1) *
      (this.selectedId === marker.poi.id ? 1.35 : 1) *
      (this.hoveredId === marker.poi.id ? 1.15 : 1);
    marker.sphere.scale.setScalar(scale);
    marker.ring.scale.setScalar(scale);
    (marker.sphere.material as THREE.MeshBasicMaterial).color.set(color);
    (marker.ring.material as THREE.MeshBasicMaterial).color.set(color);
    (marker.beam.material as THREE.MeshBasicMaterial).color.set(color);
  }

  private createSelectionRing(): THREE.Mesh {
    const mesh = new THREE.Mesh(
      new THREE.TorusGeometry(0.95, 0.045, 8, 48),
      new THREE.MeshBasicMaterial({ color: 0xffffff, transparent: true, opacity: 0.9, depthWrite: false }),
    );
    mesh.visible = false;
    mesh.renderOrder = 5;
    this.scene.add(mesh);
    return mesh;
  }

  private applySelectionRing(): void {
    const marker = this.selectedId ? this.poiMarkers.get(this.selectedId) : undefined;
    if (!marker) {
      this.selectionRing.visible = false;
      return;
    }
    this.selectionRing.visible = true;
    this.selectionRing.position.copy(marker.group.position);
    (this.selectionRing.material as THREE.MeshBasicMaterial).color.set(
      this.states[marker.poi.id]?.color || marker.poi.color || this.themeColor,
    );
  }

  // ----------------------------------------------------------------- layout

  private emitLabels(now: number, force = false): void {
    if (!force && now - this.lastLabelAt < LABEL_INTERVAL_MS) {
      return;
    }
    this.lastLabelAt = now;
    if (!this.config.onFrame) {
      return;
    }
    const width = this.width;
    const height = this.height;
    const forward = this.camera.getWorldDirection(new THREE.Vector3());
    const points: Scene3DProjectedPoint[] = [];
    for (const poi of this.spec.pois ?? []) {
      const world = new THREE.Vector3().fromArray(poi.position);
      const projected = world.clone().project(this.camera);
      const toPoint = world.clone().sub(this.camera.position);
      const inFront = toPoint.dot(forward) > 0;
      const x = (projected.x * 0.5 + 0.5) * width;
      const y = (-projected.y * 0.5 + 0.5) * height;
      const visible = inFront && projected.z >= -1 && projected.z <= 1 && x > -240 && x < width + 240 && y > -240 && y < height + 240;
      points.push({ id: poi.id, x, y, visible, offset: poi.offset });
    }
    this.config.onFrame(points);
  }

  // ------------------------------------------------------------------- loop

  private animate = (): void => {
    if (this.disposed) {
      return;
    }
    const now = performance.now();
    this.controls.update();
    if (this.cameraTween) {
      this.stepCameraTween(now);
    }
    if (this.selectionRing.visible) {
      const pulse = 1 + Math.sin(now / 260) * 0.12;
      this.selectionRing.scale.setScalar(pulse);
      this.selectionRing.quaternion.copy(this.camera.quaternion);
    }
    this.emitLabels(now);
    this.renderer.render(this.scene, this.camera);
  };

  private stepCameraTween(now: number): void {
    const tween = this.cameraTween;
    if (!tween) {
      return;
    }
    const t = Math.min(1, (now - tween.startedAt) / tween.duration);
    const eased = t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
    this.camera.position.lerpVectors(tween.startPosition, tween.endPosition, eased);
    this.controls.target.lerpVectors(tween.startTarget, tween.endTarget, eased);
    this.camera.lookAt(this.controls.target);
    if (t >= 1) {
      this.cameraTween = undefined;
    }
  }

  // ---------------------------------------------------------------- pointer

  private bindEvents(): void {
    const canvas = this.renderer.domElement;
    canvas.addEventListener('pointerdown', this.onPointerDown);
    canvas.addEventListener('pointerup', this.onPointerUp);
    canvas.addEventListener('pointermove', this.onPointerMove);
    canvas.addEventListener('pointerleave', this.onPointerLeave);
  }

  private unbindEvents(): void {
    const canvas = this.renderer.domElement;
    canvas.removeEventListener('pointerdown', this.onPointerDown);
    canvas.removeEventListener('pointerup', this.onPointerUp);
    canvas.removeEventListener('pointermove', this.onPointerMove);
    canvas.removeEventListener('pointerleave', this.onPointerLeave);
  }

  private onControlsStart = (): void => {
    this.cameraTween = undefined;
    this.config.onInteract?.();
  };

  private pointerDownAt?: { x: number; y: number };

  private onPointerDown = (event: PointerEvent): void => {
    this.pointerDownAt = { x: event.clientX, y: event.clientY };
    this.cameraTween = undefined;
  };

  private onPointerUp = (event: PointerEvent): void => {
    const start = this.pointerDownAt;
    this.pointerDownAt = undefined;
    if (!start || Math.hypot(event.clientX - start.x, event.clientY - start.y) > POINTER_CLICK_TOLERANCE) {
      return;
    }
    const hit = this.pick(event);
    if (hit?.poiId) {
      this.selectPoi(hit.poiId);
      return;
    }
    if (this.editable && hit?.ground) {
      this.config.onGroundPick?.(hit.ground.x, hit.ground.z);
    }
  };

  private onPointerMove = (event: PointerEvent): void => {
    const hit = this.pick(event);
    const nextHovered = hit?.poiId;
    if (nextHovered !== this.hoveredId) {
      this.hoveredId = nextHovered;
      this.poiMarkers.forEach(marker => this.applyMarkerVisual(marker));
      this.renderer.domElement.style.cursor = nextHovered ? 'pointer' : this.editable ? 'crosshair' : 'grab';
    }
  };

  private onPointerLeave = (): void => {
    this.pointerDownAt = undefined;
    if (this.hoveredId) {
      this.hoveredId = undefined;
      this.poiMarkers.forEach(marker => this.applyMarkerVisual(marker));
      this.renderer.domElement.style.cursor = this.editable ? 'crosshair' : 'grab';
    }
  };

  private pick(event: PointerEvent): { poiId?: string; ground?: THREE.Vector3 } | undefined {
    const rect = this.renderer.domElement.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) {
      return undefined;
    }
    this.pointer.x = ((event.clientX - rect.left) / rect.width) * 2 - 1;
    this.pointer.y = -((event.clientY - rect.top) / rect.height) * 2 + 1;
    this.raycaster.setFromCamera(this.pointer, this.camera);

    const poiHits = this.raycaster.intersectObjects(this.poiMeshes, false);
    const poiId = poiHits[0]?.object.userData?.poiId;
    if (typeof poiId === 'string' && poiId) {
      return { poiId };
    }
    if (this.editable) {
      const groundHits = this.raycaster.intersectObject(this.demo.ground, false);
      const point = groundHits[0]?.point;
      if (point) {
        return { ground: point };
      }
    }
    return undefined;
  }

  // ------------------------------------------------------------------ model

  private async loadModel(): Promise<void> {
    const token = ++this.loadToken;
    if (this.spec.source !== 'gltf' || !this.spec.url) {
      this.clearModel();
      this.demo.structures.visible = true;
      this.demo.glassBox.visible = this.spec.options?.showGlassBox !== false;
      return;
    }
    this.config.onReady?.();
    try {
      const gltf = await loadScene3DGltf(this.spec.url);
      if (this.disposed || token !== this.loadToken) {
        disposeObject(gltf.scene);
        return;
      }
      this.clearModel();
      const model = gltf.scene;
      this.applyModelTransform(model);
      model.traverse(object => {
        const mesh = object as THREE.Mesh;
        if (mesh.isMesh) {
          mesh.castShadow = true;
          mesh.receiveShadow = true;
          const materials = Array.isArray(mesh.material) ? mesh.material : [mesh.material];
          materials.forEach(material => {
            if (material instanceof THREE.MeshStandardMaterial) {
              material.envMapIntensity = 0.75;
            }
          });
        }
      });
      this.modelGroup = model;
      this.scene.add(model);
      this.demo.structures.visible = false;
      this.demo.glassBox.visible = false;

      const box = new THREE.Box3().setFromObject(model);
      if (this.spec.options?.autoFit !== false && !box.isEmpty()) {
        this.fitCameraToBox(box);
      }
      this.config.onReady?.();
    } catch (error) {
      if (this.disposed || token !== this.loadToken) {
        return;
      }
      this.demo.structures.visible = true;
      this.demo.glassBox.visible = this.spec.options?.showGlassBox !== false;
      const message = error instanceof Error ? error.message : '模型加载失败';
      this.config.onError?.(`模型加载失败，已回退演示场景：${message}`);
    }
  }

  private applyModelTransform(model: THREE.Object3D): void {
    const modelSpec = this.spec.model ?? {};
    model.scale.setScalar(modelSpec.scale ?? 1);
    model.position.fromArray(modelSpec.position ?? [0, 0, 0]);
    const rotation = modelSpec.rotation ?? [0, 0, 0];
    model.rotation.set(THREE.MathUtils.degToRad(rotation[0]), THREE.MathUtils.degToRad(rotation[1]), THREE.MathUtils.degToRad(rotation[2]));
  }

  private clearModel(): void {
    if (!this.modelGroup) {
      return;
    }
    this.scene.remove(this.modelGroup);
    disposeObject(this.modelGroup);
    this.modelGroup = undefined;
  }

  private fitCameraToBox(box: THREE.Box3): void {
    const size = box.getSize(new THREE.Vector3());
    const center = box.getCenter(new THREE.Vector3());
    const maxDim = Math.max(size.x, size.y, size.z, 1);
    const distance = (maxDim / (2 * Math.tan(THREE.MathUtils.degToRad(this.camera.fov) / 2))) * 1.35;
    const direction = this.camera.position.clone().sub(this.controls.target);
    if (direction.lengthSq() < 0.001) {
      direction.set(1, 0.85, 1);
    }
    direction.normalize();
    this.camera.position.copy(center).add(direction.multiplyScalar(Math.max(4, distance)));
    this.controls.target.copy(center);
    this.camera.lookAt(center);
    this.controls.update();
    this.emitLabels(performance.now(), true);
  }
}

function disposeObject(root: THREE.Object3D): void {
  root.traverse(object => {
    const mesh = object as THREE.Mesh;
    if (mesh.geometry) {
      mesh.geometry.dispose();
    }
    const material = mesh.material as THREE.Material | THREE.Material[] | undefined;
    if (Array.isArray(material)) {
      material.forEach(disposeMaterial);
    } else if (material) {
      disposeMaterial(material);
    }
  });
}

function disposeMaterial(material: THREE.Material): void {
  Object.values(material).forEach(value => {
    if (value instanceof THREE.Texture) {
      value.dispose();
    }
  });
  material.dispose();
}
