import axios from 'axios';
import type { GLTF } from 'three/examples/jsm/loaders/GLTFLoader.js';
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js';

import FileManagementService from '@/entities/file-management/file-management.service';

export interface Scene3DModelUpload {
  path: string;
  name: string;
  size: number;
  contentType?: string;
}

/**
 * 3D 模型资产：复用文件存储，模型文件放在 dashboard-models 目录。
 *
 * <p>MVP 只接收单文件 glb/gltf；贴图需内嵌在 glb 中，避免额外资源路径鉴权问题。
 */
export default class Scene3DModelService {
  private files = new FileManagementService();

  async upload(file: File): Promise<Scene3DModelUpload> {
    if (!/\.(glb|gltf)$/i.test(file.name)) {
      throw new Error('仅支持 .glb / .gltf 模型文件');
    }
    if (file.size > 50 * 1024 * 1024) {
      throw new Error('模型文件不能超过 50MB');
    }
    const result = await this.files.upload(file, 'dashboard-models');
    return {
      path: result.path,
      name: result.name,
      size: result.size,
      contentType: result.contentType,
    };
  }
}

/** 加载 glTF/GLB：http(s) 直接走 loader，文件存储路径通过带 JWT 的接口取二进制后 parse。 */
export async function loadScene3DGltf(url: string): Promise<GLTF> {
  const loader = new GLTFLoader();
  const trimmed = url.trim();
  if (!trimmed) {
    throw new Error('模型地址为空');
  }
  if (/^https?:\/\//i.test(trimmed)) {
    return loader.loadAsync(trimmed);
  }
  // 同源静态资源（如 /models/site.glb）直接交给 GLTFLoader；文件存储路径走带 JWT 的接口。
  if (trimmed.startsWith('/') && !trimmed.startsWith('/api/')) {
    return loader.loadAsync(trimmed);
  }
  const directApi = trimmed.startsWith('api/') || trimmed.startsWith('/api/');
  const response = await axios.get<ArrayBuffer>(directApi ? trimmed : 'api/files/view', {
    responseType: 'arraybuffer',
    ...(directApi ? {} : { params: { path: trimmed } }),
  });
  return new Promise<GLTF>((resolve, reject) => {
    loader.parse(response.data, '', resolve, reject);
  });
}
