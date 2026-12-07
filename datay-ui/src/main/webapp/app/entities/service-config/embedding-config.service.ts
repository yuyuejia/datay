import axios from 'axios';

const baseApiUrl = 'api/ai/embedding/config';

export interface IEmbeddingConfig {
  enabled: boolean;
  baseUrl: string;
  apiKey: string;
  model: string;
  dimensions: number;
  timeoutSeconds: number;
  batchSize: number;
  retryCount: number;
  retryIntervalMillis: number;
}

export interface IEmbeddingTestResult {
  success?: boolean;
  dimensions?: number;
  model?: string;
  error?: string;
}

export default class EmbeddingConfigService {
  getConfig(): Promise<IEmbeddingConfig> {
    return new Promise<IEmbeddingConfig>((resolve, reject) => {
      axios
        .get(baseApiUrl)
        .then(res => resolve(res.data))
        .catch(err => reject(err));
    });
  }

  updateConfig(config: IEmbeddingConfig): Promise<any> {
    return new Promise<any>((resolve, reject) => {
      axios
        .post(baseApiUrl, config)
        .then(res => resolve(res.data))
        .catch(err => reject(err));
    });
  }

  testConfig(): Promise<IEmbeddingTestResult> {
    return new Promise<IEmbeddingTestResult>((resolve, reject) => {
      axios
        .get(`${baseApiUrl}/test`)
        .then(res => resolve(res.data))
        .catch(err => reject(err));
    });
  }
}
