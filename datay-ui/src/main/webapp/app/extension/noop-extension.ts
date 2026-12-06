import type { DataYUiExtension } from './types';

/** 默认构建注入的空扩展；外部构建通过 Vite alias 覆盖此文件。 */
export const enterpriseExtension: DataYUiExtension = {
  id: 'datay.enterprise.noop',
  version: '1.3.0',
};
