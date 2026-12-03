import axios from 'axios';

import buildPaginationQueryOpts from '@/shared/sort/sorts';

import { type IDataApi, type IDataApiCallStats, type IDataApiDebugResult } from '@/shared/model/data-api.model';

const baseApiUrl = 'api/data-apis';

export type DataApiDocumentFormat = 'markdown' | 'openapi';

export interface IDataApiDocumentFile {
  blob: Blob;
  filename: string;
}

/** 从响应头解析服务端返回的附件名，兼容 filename 与 RFC 5987 的 filename*。 */
export function resolveDocumentFileName(disposition: string | undefined, fallback: string): string {
  if (!disposition) {
    return fallback;
  }
  const encoded = /filename\*=UTF-8''([^;]+)/i.exec(disposition);
  if (encoded?.[1]) {
    try {
      return decodeURIComponent(encoded[1].trim());
    } catch {
      return encoded[1].trim();
    }
  }
  const plain = /filename="?([^";]+)"?/i.exec(disposition);
  return plain?.[1]?.trim() || fallback;
}

export default class DataApiService {
  find(id: string): Promise<IDataApi> {
    return new Promise<IDataApi>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${id}`)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  findByDataset(datasetId: string): Promise<IDataApi | null> {
    return axios
      .get(`${baseApiUrl}/by-dataset/${encodeURIComponent(datasetId)}`)
      .then(res => res.data as IDataApi)
      .catch(err => {
        if (err?.response?.status === 404) {
          return null;
        }
        throw err;
      });
  }

  retrieve(paginationQuery?: any): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}?${buildPaginationQueryOpts(paginationQuery)}`)
        .then(res => {
          resolve(res);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  delete(id: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .delete(`${baseApiUrl}/${id}`)
        .then(res => {
          resolve(res);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  create(entity: IDataApi): Promise<IDataApi> {
    return new Promise<IDataApi>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}`, entity)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  update(entity: IDataApi): Promise<IDataApi> {
    return new Promise<IDataApi>((resolve, reject) => {
      axios
        .put(`${baseApiUrl}/${entity.id}`, entity)
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  debug(entity: IDataApi, params: Record<string, any>): Promise<IDataApiDebugResult> {
    return axios.post(`${baseApiUrl}/debug`, { dataApi: entity, params }).then(res => res.data);
  }

  exportDocument(id: string, format: DataApiDocumentFormat): Promise<IDataApiDocumentFile> {
    const fallback = `${id}-${format === 'openapi' ? 'openapi.json' : 'api.md'}`;
    return axios.get(`${baseApiUrl}/${id}/document`, { params: { format }, responseType: 'blob' }).then(res => ({
      blob: res.data,
      filename: resolveDocumentFileName(res.headers?.['content-disposition'], fallback),
    }));
  }

  moveToDirectory(id: string, directoryId: string | null): Promise<IDataApi> {
    return new Promise<IDataApi>((resolve, reject) => {
      axios
        .patch(`${baseApiUrl}/${id}/directory`, { directoryId })
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  retrieveCallLogs(apiId: string, paginationQuery?: any): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${apiId}/call-logs?${buildPaginationQueryOpts(paginationQuery)}`)
        .then(res => {
          resolve(res);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  retrieveCallStats(apiId: string, startDate?: string, endDate?: string): Promise<IDataApiCallStats> {
    return new Promise<IDataApiCallStats>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${apiId}/call-stats`, { params: { startDate, endDate } })
        .then(res => {
          resolve(res.data);
        })
        .catch(err => {
          reject(err);
        });
    });
  }

  clearCallLogs(apiId: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .delete(`${baseApiUrl}/${apiId}/call-logs`)
        .then(res => {
          resolve(res);
        })
        .catch(err => {
          reject(err);
        });
    });
  }
}
