import * as THREE from 'three';

export interface DemoScene {
  root: THREE.Group;
  structures: THREE.Group;
  ground: THREE.Mesh;
  glassBox: THREE.Group;
}

const BUILDING = 0x2a3b48;
const BUILDING_LIGHT = 0x334a59;
const ROOF = 0x3d5666;
const GLASS = 0x2fa8ff;
const GROUND = 0x1a272d;
const ROAD = 0x111a20;
const DIRT = 0x5a4633;

/**
 * 内置演示园区：不依赖任何外部模型，用于开箱即看、glTF 加载失败兜底和空数据演示。
 *
 * <p>坐标约定：Y 向上，地面 y=0；园区大致位于 x ∈ [-30, 30]、z ∈ [-22, 22]。
 */
export function createDemoScene(): DemoScene {
  const root = new THREE.Group();
  root.name = 'scene3d-demo';

  const ground = new THREE.Mesh(
    new THREE.PlaneGeometry(60, 46),
    new THREE.MeshStandardMaterial({ color: GROUND, roughness: 1, metalness: 0 }),
  );
  ground.rotation.x = -Math.PI / 2;
  ground.receiveShadow = true;
  ground.name = 'scene3d-ground';
  root.add(ground);

  const grid = new THREE.GridHelper(60, 60, 0x2b6f8f, 0x173644);
  grid.position.y = 0.02;
  const gridMaterial = grid.material as THREE.Material;
  gridMaterial.transparent = true;
  gridMaterial.opacity = 0.32;
  gridMaterial.depthWrite = false;
  root.add(grid);

  const structures = new THREE.Group();
  structures.name = 'scene3d-structures';
  root.add(structures);

  addRoads(structures);
  addSite(structures);
  addWorkshop(structures, -8, -4);
  addWarehouse(structures, 9, -8);
  addOffice(structures, 13, 4);
  addTanks(structures);
  addTrees(structures);
  addVehicles(structures);
  addPerimeter(structures);

  const glassBox = createGlassBox();
  root.add(glassBox);

  return { root, structures, ground, glassBox };
}

function addRoads(group: THREE.Group): void {
  const roadMaterial = new THREE.MeshStandardMaterial({ color: ROAD, roughness: 0.95, metalness: 0.05 });
  const horizontal = new THREE.Mesh(new THREE.PlaneGeometry(58, 5.2), roadMaterial);
  horizontal.rotation.x = -Math.PI / 2;
  horizontal.position.set(0, 0.035, 10.5);
  horizontal.receiveShadow = true;
  group.add(horizontal);

  const vertical = new THREE.Mesh(new THREE.PlaneGeometry(5.2, 44), roadMaterial);
  vertical.rotation.x = -Math.PI / 2;
  vertical.position.set(-19.5, 0.035, 0);
  vertical.receiveShadow = true;
  group.add(vertical);

  const markingMaterial = new THREE.MeshBasicMaterial({ color: 0xb9d7e6, transparent: true, opacity: 0.55 });
  for (let x = -26; x <= 26; x += 5) {
    const marking = new THREE.Mesh(new THREE.PlaneGeometry(2.4, 0.12), markingMaterial);
    marking.rotation.x = -Math.PI / 2;
    marking.position.set(x, 0.05, 10.5);
    group.add(marking);
  }
  for (let z = -18; z <= 18; z += 5) {
    const marking = new THREE.Mesh(new THREE.PlaneGeometry(0.12, 2.4), markingMaterial);
    marking.rotation.x = -Math.PI / 2;
    marking.position.set(-19.5, 0.05, z);
    group.add(marking);
  }
}

function addSite(group: THREE.Group): void {
  const site = new THREE.Mesh(new THREE.PlaneGeometry(18, 11), new THREE.MeshStandardMaterial({ color: DIRT, roughness: 1, metalness: 0 }));
  site.rotation.x = -Math.PI / 2;
  site.position.set(0, 0.045, 1.5);
  site.receiveShadow = true;
  group.add(site);

  const warmLight = new THREE.PointLight(0xffa94d, 9, 18, 2);
  warmLight.position.set(2, 4.2, 4);
  group.add(warmLight);

  const pitMaterial = new THREE.MeshStandardMaterial({ color: 0x34271d, roughness: 1 });
  const rimMaterial = new THREE.MeshStandardMaterial({ color: 0x7b6344, roughness: 0.95 });
  for (const [x, z, w, d] of [
    [-3.5, 1.5, 4.4, 3.2],
    [2.4, 0.8, 3.6, 2.6],
    [1.4, 4.8, 4.8, 2.2],
  ] as const) {
    const pit = new THREE.Mesh(new THREE.BoxGeometry(w, 1.1, d), pitMaterial);
    pit.position.set(x, -0.45, z);
    pit.receiveShadow = true;
    pit.castShadow = true;
    group.add(pit);

    const rim = new THREE.Mesh(new THREE.BoxGeometry(w + 0.5, 0.18, d + 0.5), rimMaterial);
    rim.position.set(x, 0.12, z);
    rim.receiveShadow = true;
    group.add(rim);
  }

  // 场地边界：细虚线，增强“红线范围”的语义。
  const points = [
    new THREE.Vector3(-9.4, 0.12, -4.2),
    new THREE.Vector3(9.4, 0.12, -4.2),
    new THREE.Vector3(9.4, 0.12, 7.2),
    new THREE.Vector3(-9.4, 0.12, 7.2),
    new THREE.Vector3(-9.4, 0.12, -4.2),
  ];
  const geometry = new THREE.BufferGeometry().setFromPoints(points);
  const material = new THREE.LineDashedMaterial({ color: 0x5fe0ff, dashSize: 0.7, gapSize: 0.45, transparent: true, opacity: 0.75 });
  const line = new THREE.Line(geometry, material);
  line.computeLineDistances();
  group.add(line);
}

function addWorkshop(group: THREE.Group, x: number, z: number): void {
  const base = new THREE.Mesh(
    new THREE.BoxGeometry(13, 4.2, 7.4),
    new THREE.MeshStandardMaterial({ color: BUILDING, roughness: 0.72, metalness: 0.12 }),
  );
  base.position.set(x, 2.1, z);
  base.castShadow = true;
  base.receiveShadow = true;
  group.add(base);

  const roof = new THREE.Mesh(
    new THREE.BoxGeometry(13.5, 0.45, 7.9),
    new THREE.MeshStandardMaterial({ color: ROOF, roughness: 0.65, metalness: 0.2 }),
  );
  roof.position.set(x, 4.42, z);
  roof.castShadow = true;
  group.add(roof);

  const windowMaterial = new THREE.MeshStandardMaterial({
    color: GLASS,
    emissive: new THREE.Color(GLASS),
    emissiveIntensity: 1.1,
    roughness: 0.3,
    metalness: 0.1,
  });
  for (let index = 0; index < 4; index += 1) {
    const window = new THREE.Mesh(new THREE.BoxGeometry(1.7, 1.1, 0.08), windowMaterial);
    window.position.set(x - 4.2 + index * 2.8, 2.5, z + 3.73);
    group.add(window);
  }

  const door = new THREE.Mesh(new THREE.BoxGeometry(2.2, 2.6, 0.1), new THREE.MeshStandardMaterial({ color: 0x1a252d, roughness: 0.8 }));
  door.position.set(x + 4.6, 1.3, z + 3.74);
  group.add(door);
}

function addWarehouse(group: THREE.Group, x: number, z: number): void {
  const base = new THREE.Mesh(
    new THREE.BoxGeometry(9.5, 3.6, 6.2),
    new THREE.MeshStandardMaterial({ color: BUILDING_LIGHT, roughness: 0.8, metalness: 0.08 }),
  );
  base.position.set(x, 1.8, z);
  base.castShadow = true;
  base.receiveShadow = true;
  group.add(base);

  const roof = new THREE.Mesh(
    new THREE.BoxGeometry(9.9, 0.4, 6.6),
    new THREE.MeshStandardMaterial({ color: 0x2b667a, roughness: 0.55, metalness: 0.25 }),
  );
  roof.position.set(x, 3.8, z);
  roof.castShadow = true;
  group.add(roof);

  const stripe = new THREE.Mesh(
    new THREE.BoxGeometry(9.6, 0.18, 0.18),
    new THREE.MeshBasicMaterial({ color: 0x5fe0ff, transparent: true, opacity: 0.85 }),
  );
  stripe.position.set(x, 3.55, z + 3.1);
  group.add(stripe);
}

function addOffice(group: THREE.Group, x: number, z: number): void {
  const tower = new THREE.Mesh(
    new THREE.BoxGeometry(5.2, 6.4, 5.2),
    new THREE.MeshStandardMaterial({ color: 0x24323c, roughness: 0.55, metalness: 0.2 }),
  );
  tower.position.set(x, 3.2, z);
  tower.castShadow = true;
  tower.receiveShadow = true;
  group.add(tower);

  const bandMaterial = new THREE.MeshStandardMaterial({
    color: 0x4fd4ff,
    emissive: new THREE.Color(0x1f86b8),
    emissiveIntensity: 1.4,
    roughness: 0.2,
    metalness: 0.3,
  });
  for (let index = 0; index < 3; index += 1) {
    const band = new THREE.Mesh(new THREE.BoxGeometry(5.25, 0.32, 5.25), bandMaterial);
    band.position.set(x, 1.6 + index * 1.8, z);
    group.add(band);
  }
}

function addTanks(group: THREE.Group): void {
  const tankMaterial = new THREE.MeshStandardMaterial({ color: 0x9fb6c2, roughness: 0.35, metalness: 0.55 });
  const positions: Array<[number, number]> = [
    [-14.5, -5.5],
    [-11.6, -7.4],
    [-17.2, -7.4],
  ];
  for (const [x, z] of positions) {
    const tank = new THREE.Mesh(new THREE.CylinderGeometry(1.55, 1.55, 5.2, 24), tankMaterial);
    tank.position.set(x, 2.6, z);
    tank.castShadow = true;
    tank.receiveShadow = true;
    group.add(tank);

    const cap = new THREE.Mesh(new THREE.SphereGeometry(1.55, 24, 12, 0, Math.PI * 2, 0, Math.PI / 2), tankMaterial);
    cap.position.set(x, 5.2, z);
    cap.castShadow = true;
    group.add(cap);

    const band = new THREE.Mesh(
      new THREE.TorusGeometry(1.56, 0.04, 6, 32),
      new THREE.MeshBasicMaterial({ color: 0x5fe0ff, transparent: true, opacity: 0.75 }),
    );
    band.rotation.x = Math.PI / 2;
    band.position.set(x, 4.2, z);
    group.add(band);
  }

  const pipeMaterial = new THREE.MeshStandardMaterial({ color: 0x6f8794, roughness: 0.5, metalness: 0.4 });
  const pipe = new THREE.Mesh(new THREE.CylinderGeometry(0.12, 0.12, 9, 8), pipeMaterial);
  pipe.rotation.z = Math.PI / 2;
  pipe.position.set(-14.4, 4.8, -5.5);
  group.add(pipe);
}

function addTrees(group: THREE.Group): void {
  const trunkMaterial = new THREE.MeshStandardMaterial({ color: 0x5a3d25, roughness: 1 });
  const leafMaterials = [
    new THREE.MeshStandardMaterial({ color: 0x1f6b4a, roughness: 0.95 }),
    new THREE.MeshStandardMaterial({ color: 0x2a7d57, roughness: 0.95 }),
    new THREE.MeshStandardMaterial({ color: 0x18583c, roughness: 0.95 }),
  ];
  const positions: Array<[number, number]> = [
    [-27, -18],
    [-23, -18],
    [-19, -18],
    [-15, -18],
    [-11, -18],
    [-7, -18],
    [-3, -18],
    [1, -18],
    [5, -18],
    [9, -18],
    [13, -18],
    [17, -18],
    [21, -18],
    [25, -18],
    [-27, 18],
    [-23, 18],
    [-11, 17],
    [-7, 17],
    [0, 18],
    [7, 18],
    [14, 18],
    [21, 18],
    [26, 18],
    [-27, 8],
    [-27, 3],
    [-27, -4],
    [-27, -10],
    [27, 8],
    [27, 2],
    [27, -5],
  ];
  positions.forEach(([x, z], index) => {
    const height = 1.4 + (index % 4) * 0.18;
    const trunk = new THREE.Mesh(new THREE.CylinderGeometry(0.12, 0.16, height, 6), trunkMaterial);
    trunk.position.set(x, height / 2, z);
    trunk.castShadow = true;
    group.add(trunk);

    const crown = new THREE.Mesh(new THREE.IcosahedronGeometry(0.9 + (index % 3) * 0.12, 0), leafMaterials[index % leafMaterials.length]);
    crown.position.set(x, height + 0.55, z);
    crown.castShadow = true;
    group.add(crown);
  });
}

function addVehicles(group: THREE.Group): void {
  const bodyMaterials = [0xd8e2e8, 0xf0b429, 0x4fa3d1, 0xc8d4dc];
  const positions: Array<[number, number, number]> = [
    [-12, 10.2, 0],
    [-4, 10.2, 0],
    [6, 10.2, 0],
    [16, 10.2, 0],
    [0.5, 3.5, Math.PI / 2],
  ];
  positions.forEach(([x, z, rotation], index) => {
    const body = new THREE.Mesh(
      new THREE.BoxGeometry(2.1, 0.65, 1.05),
      new THREE.MeshStandardMaterial({ color: bodyMaterials[index % bodyMaterials.length], roughness: 0.5, metalness: 0.3 }),
    );
    body.position.set(x, 0.55, z);
    body.rotation.y = rotation;
    body.castShadow = true;
    group.add(body);

    const cabin = new THREE.Mesh(
      new THREE.BoxGeometry(1.05, 0.55, 0.95),
      new THREE.MeshStandardMaterial({ color: 0x26333c, roughness: 0.4, metalness: 0.2 }),
    );
    cabin.position.set(x - 0.1, 1.05, z);
    cabin.rotation.y = rotation;
    cabin.castShadow = true;
    group.add(cabin);
  });
}

function addPerimeter(group: THREE.Group): void {
  const material = new THREE.LineBasicMaterial({ color: 0x2b7fa3, transparent: true, opacity: 0.6 });
  const points = [
    new THREE.Vector3(-29, 0.06, -22),
    new THREE.Vector3(29, 0.06, -22),
    new THREE.Vector3(29, 0.06, 22),
    new THREE.Vector3(-29, 0.06, 22),
    new THREE.Vector3(-29, 0.06, -22),
  ];
  const line = new THREE.Line(new THREE.BufferGeometry().setFromPoints(points), material);
  group.add(line);
}

function createGlassBox(): THREE.Group {
  const group = new THREE.Group();
  group.name = 'scene3d-glass-box';
  const geometry = new THREE.BoxGeometry(18, 7, 11);
  const fill = new THREE.Mesh(
    geometry,
    new THREE.MeshPhysicalMaterial({
      color: 0x2fa8ff,
      transparent: true,
      opacity: 0.14,
      roughness: 0.1,
      metalness: 0,
      side: THREE.DoubleSide,
      depthWrite: false,
    }),
  );
  fill.position.set(0, 3.5, 1.5);
  group.add(fill);

  const edges = new THREE.LineSegments(
    new THREE.EdgesGeometry(geometry),
    new THREE.LineBasicMaterial({ color: 0x7fe9ff, transparent: true, opacity: 1 }),
  );
  edges.position.copy(fill.position);
  group.add(edges);

  const topFrame = new THREE.Mesh(
    new THREE.PlaneGeometry(18.2, 11.2),
    new THREE.MeshBasicMaterial({ color: 0x2fa8ff, transparent: true, opacity: 0.1, side: THREE.DoubleSide }),
  );
  topFrame.rotation.x = -Math.PI / 2;
  topFrame.position.set(0, 7.01, 1.5);
  group.add(topFrame);

  // 四根发光角柱：让半透明玻璃罩在暗色场景里有清晰轮廓。
  const postMaterial = new THREE.MeshBasicMaterial({ color: 0x7fe9ff, transparent: true, opacity: 0.9 });
  for (const x of [-9, 9]) {
    for (const z of [-4, 7]) {
      const post = new THREE.Mesh(new THREE.CylinderGeometry(0.035, 0.035, 7, 6), postMaterial);
      post.position.set(x, 3.5, z);
      group.add(post);
    }
  }

  return group;
}
