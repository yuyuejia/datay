import axios from "axios";

import { type IDataModel } from "@/shared/model/data-model.model";
import type { IDimensionRole } from "@/shared/model/dimension-role.model";

const baseApiUrl = "api/data-models";

export default class DataModelService {
  find(id: string): Promise<IDataModel> {
    return new Promise<IDataModel>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${id}`)
        .then((res) => {
          resolve(res.data);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  retrieve(): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}`)
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  retrieveByDirectory(directoryId: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/by-directory`, { params: { directoryId } })
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  retrieveByType(modelType: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/by-type`, { params: { modelType } })
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  delete(id: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .delete(`${baseApiUrl}/${id}`)
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  create(entity: IDataModel): Promise<IDataModel> {
    return new Promise<IDataModel>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}`, entity)
        .then((res) => {
          resolve(res.data);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  update(entity: IDataModel): Promise<IDataModel> {
    return new Promise<IDataModel>((resolve, reject) => {
      axios
        .put(`${baseApiUrl}/${entity.id}`, entity)
        .then((res) => {
          resolve(res.data);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  getFields(modelId: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${modelId}/fields`)
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  saveFields(modelId: string, fields: any[]): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}/${modelId}/fields`, fields)
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  preview(modelId: string, limit: number): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${modelId}/preview`, { params: { limit } })
        .then((res) => {
          resolve(res.data);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  lineage(modelId: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${modelId}/lineage`)
        .then((res) => {
          resolve(res.data);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  getMaterializeFields(modelId: string, dataSourceId: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${modelId}/materialize-fields`, {
          params: { dataSourceId },
        })
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  getMaterializeOptions(modelId: string, dataSourceId: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/${modelId}/materialize-options`, {
          params: { dataSourceId },
        })
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  getSupportedPhysicalTypes(dataSourceId: string): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/materialize-types`, { params: { dataSourceId } })
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  getLogicalTypes(): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/logical-types`)
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  checkMaterialize(modelId: string, request: any): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}/${modelId}/materialize-check`, request)
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  generateMaterializeDDL(modelId: string, request: any): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}/${modelId}/materialize-ddl`, request)
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  materialize(modelId: string, request: any): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}/${modelId}/materialize`, request)
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  generateTimeData(modelId: string, request: any): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .post(`${baseApiUrl}/${modelId}/generate-time-data`, request)
        .then((res) => {
          resolve(res);
        })
        .catch((err) => {
          reject(err);
        });
    });
  }

  getDimensionRoles(modelId: string): Promise<IDimensionRole[]> {
    return axios
      .get(`${baseApiUrl}/${modelId}/dimension-roles`)
      .then((res) => res.data);
  }

  saveDimensionRoles(
    modelId: string,
    roles: IDimensionRole[],
  ): Promise<IDimensionRole[]> {
    return axios
      .put(`${baseApiUrl}/${modelId}/dimension-roles`, roles)
      .then((res) => res.data);
  }

  createDimensionRole(
    modelId: string,
    role: IDimensionRole,
  ): Promise<IDimensionRole> {
    return axios
      .post(`${baseApiUrl}/${modelId}/dimension-roles`, role)
      .then((res) => res.data);
  }

  batchCreateDimensionRoles(
    modelId: string,
    roles: IDimensionRole[],
  ): Promise<IDimensionRole[]> {
    return axios
      .post(`${baseApiUrl}/${modelId}/dimension-roles/batch`, roles)
      .then((res) => res.data);
  }
}
