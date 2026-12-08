import axios from 'axios';

const baseApiUrl = 'api/asset-tags';

export interface AssetTagValue {
  id: string;
  tagId?: string;
  tagValue: string;
  description?: string;
  sortOrder?: number;
  assetCount: number;
}

export interface AssetTag {
  id: string;
  tagKey: string;
  tagName?: string;
  description?: string;
  sortOrder?: number;
  assetCount: number;
  values: AssetTagValue[];
}

export interface AssetTagSave {
  tagKey: string;
  tagName?: string;
  description?: string;
  sortOrder?: number;
}

export interface AssetTagValueSave {
  tagValue: string;
  description?: string;
  sortOrder?: number;
}

export interface AssetTagValueBatchSave {
  values: string[];
  description?: string;
}

export interface AssetTagAssignment {
  tagId: string;
  tagKey: string;
  tagName?: string;
  tagValueId: string;
  tagValue: string;
}

export interface AssetTagAsset {
  assetNodeId: string;
  assetType?: string;
  name?: string;
  qualifiedName?: string;
  dataSourceName?: string;
  schema?: string;
  table?: string;
  tagId: string;
  tagKey: string;
  tagName?: string;
  tagValues: string[];
}

export interface AssetTagAssetPage {
  content: AssetTagAsset[];
  totalElements: number;
  page: number;
  size: number;
}

export default class AssetTagService {
  list(): Promise<AssetTag[]> {
    return axios.get(baseApiUrl).then(res => res.data);
  }

  create(payload: AssetTagSave): Promise<AssetTag> {
    return axios.post(baseApiUrl, payload).then(res => res.data);
  }

  update(id: string, payload: AssetTagSave): Promise<AssetTag> {
    return axios.put(`${baseApiUrl}/${id}`, payload).then(res => res.data);
  }

  remove(id: string): Promise<void> {
    return axios.delete(`${baseApiUrl}/${id}`).then(res => res.data);
  }

  createValue(tagId: string, payload: AssetTagValueSave): Promise<AssetTagValue> {
    return axios.post(`${baseApiUrl}/${tagId}/values`, payload).then(res => res.data);
  }

  createValues(tagId: string, payload: AssetTagValueBatchSave): Promise<AssetTagValue[]> {
    return axios.post(`${baseApiUrl}/${tagId}/values/batch`, payload).then(res => res.data);
  }

  updateValue(tagId: string, valueId: string, payload: AssetTagValueSave): Promise<AssetTagValue> {
    return axios.put(`${baseApiUrl}/${tagId}/values/${valueId}`, payload).then(res => res.data);
  }

  removeValue(tagId: string, valueId: string): Promise<void> {
    return axios.delete(`${baseApiUrl}/${tagId}/values/${valueId}`).then(res => res.data);
  }

  assets(params: { tagId?: string; valueId?: string; page?: number; size?: number }): Promise<AssetTagAssetPage> {
    return axios.get(`${baseApiUrl}/assets`, { params }).then(res => res.data);
  }
}
