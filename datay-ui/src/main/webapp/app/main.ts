import { createDataYApp } from './create-app';
import { enterpriseExtension } from '@enterprise-extension';

createDataYApp({ extensions: [enterpriseExtension] }).mount('#app');
