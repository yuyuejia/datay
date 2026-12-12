import axios from 'axios';

import type { AssetTagAssignment } from '@/entities/asset-tag/asset-tag.service';
import type { DataMapAssetDetail } from '@/entities/data-map/data-map.service';
import type { IDataQualityTask } from '@/entities/data-quality-task/data-quality-task.service';

const baseApiUrl = 'api/asset-catalog';

export interface AssetCatalogTreeNode {
  key: string;
  nodeType: 'MODULE' | 'CATEGORY' | 'DIRECTORY' | 'UNCATEGORIZED' | 'ASSET';
  label: string;
  assetType?: string;
  assetNodeId?: string;
  id?: string;
  parentId?: string;
  icon?: string;
  description?: string;
  count: number;
  sortOrder: number;
  expandable: boolean;
  meta?: Record<string, any>;
  children?: AssetCatalogTreeNode[];
}

export interface AssetCatalogLineageNode {
  id: string;
  name: string;
  type: string;
}

export interface AssetCatalogDirectory {
  id: string;
  name: string;
  parentId?: string | null;
  sortOrder?: number;
  description?: string;
  createTime?: string;
  updateTime?: string;
}

export interface AssetCatalogMount {
  id: string;
  directoryId?: string | null;
  assetType: string;
  assetNodeId: string;
  assetRefId?: string;
  displayName?: string;
  sortOrder?: number;
  createTime?: string;
  updateTime?: string;
}

export interface AssetCatalogAttribute {
  id?: string;
  assetType?: string;
  assetNodeId?: string;
  owner?: string;
  steward?: string;
  description?: string;
  businessDefinition?: string;
  tags?: string;
  tagValueIds?: string[];
  tagAssignments?: AssetTagAssignment[];
  securityLevel?: string;
  lifecycleStatus?: string;
  customAttributes?: string;
  updateBy?: string;
  createTime?: string;
  updateTime?: string;
}

export interface AssetCatalogLocation {
  mountId: string;
  directoryId?: string | null;
  directoryName: string;
}

export interface AssetCatalogAssetDetail {
  detail: DataMapAssetDetail;
  attributes: AssetCatalogAttribute;
  locations: AssetCatalogLocation[];
}

export interface AssetCatalogMeta {
  modules: Array<{
    id: string;
    label: string;
    categories: Array<{ key: string; label: string; assetTypes: string[] }>;
  }>;
  assetTypes: Record<string, string>;
  securityLevels: Array<{ value: string; label: string }>;
  lifecycleStatuses: Array<{ value: string; label: string }>;
}

export interface AssetCatalogMountRequest {
  assetType: string;
  assetNodeId: string;
}

export interface AssetCatalogUserOption {
  login: string;
  firstName?: string;
  lastName?: string;
  displayName?: string;
}

export default class AssetCatalogService {
  meta(): Promise<AssetCatalogMeta> {
    return axios.get(`${baseApiUrl}/meta`).then(res => res.data);
  }

  userOptions(): Promise<AssetCatalogUserOption[]> {
    return axios.get(`${baseApiUrl}/user-options`).then(res => res.data);
  }

  technicalChildren(nodeKey: string, keyword?: string, limit?: number): Promise<AssetCatalogTreeNode[]> {
    return axios.get(`${baseApiUrl}/technical/children`, { params: { nodeKey, keyword, limit } }).then(res => res.data);
  }

  detail(nodeId: string): Promise<AssetCatalogAssetDetail> {
    return axios.get(`${baseApiUrl}/assets/${encodeURIComponent(nodeId)}`).then(res => res.data);
  }

  quality(nodeId: string): Promise<IDataQualityTask[]> {
    return axios.get(`${baseApiUrl}/assets/${encodeURIComponent(nodeId)}/quality`).then(res => res.data);
  }

  attributes(nodeId: string): Promise<AssetCatalogAttribute> {
    return axios.get(`${baseApiUrl}/assets/${encodeURIComponent(nodeId)}/attributes`).then(res => res.data);
  }

  saveAttributes(nodeId: string, payload: AssetCatalogAttribute): Promise<AssetCatalogAttribute> {
    return axios.put(`${baseApiUrl}/assets/${encodeURIComponent(nodeId)}/attributes`, payload).then(res => res.data);
  }

  businessTree(): Promise<AssetCatalogTreeNode[]> {
    return axios.get(`${baseApiUrl}/business/tree`).then(res => res.data);
  }

  directories(): Promise<AssetCatalogDirectory[]> {
    return axios.get(`${baseApiUrl}/business/directories`).then(res => res.data);
  }

  createDirectory(payload: Partial<AssetCatalogDirectory>): Promise<AssetCatalogDirectory> {
    return axios.post(`${baseApiUrl}/business/directories`, payload).then(res => res.data);
  }

  updateDirectory(id: string, payload: Partial<AssetCatalogDirectory>): Promise<AssetCatalogDirectory> {
    return axios.put(`${baseApiUrl}/business/directories/${id}`, payload).then(res => res.data);
  }

  moveDirectory(id: string, parentId?: string | null, sortOrder?: number): Promise<AssetCatalogDirectory> {
    return axios.put(`${baseApiUrl}/business/directories/${id}/move`, null, { params: { parentId, sortOrder } }).then(res => res.data);
  }

  deleteDirectory(id: string): Promise<void> {
    return axios.delete(`${baseApiUrl}/business/directories/${id}`).then(res => res.data);
  }

  mounts(directoryId?: string | null): Promise<AssetCatalogMount[]> {
    return axios.get(`${baseApiUrl}/business/mounts`, { params: { directoryId } }).then(res => res.data);
  }

  mount(directoryId: string | null | undefined, requests: AssetCatalogMountRequest[]): Promise<AssetCatalogMount[]> {
    return axios.post(`${baseApiUrl}/business/mounts`, requests, { params: { directoryId } }).then(res => res.data);
  }

  moveMount(mountId: string, directoryId?: string | null, sortOrder?: number): Promise<AssetCatalogMount> {
    return axios.put(`${baseApiUrl}/business/mounts/${mountId}/move`, null, { params: { directoryId, sortOrder } }).then(res => res.data);
  }

  unmount(mountId: string): Promise<void> {
    return axios.delete(`${baseApiUrl}/business/mounts/${mountId}`).then(res => res.data);
  }
}
