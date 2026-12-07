import { computed, createApp, h, provide } from 'vue';
import { createPinia, storeToRefs } from 'pinia';
import ElementPlus from 'element-plus';
import zhCn from 'element-plus/es/locale/lang/zh-cn';
import 'element-plus/dist/index.css';
import '../content/scss/theme.scss';

import App from './app.vue';
import router from './router';
import { useStore } from '@/store';
import { setupAxiosInterceptors } from '@/shared/config/axios-interceptor';
import { isEmbedMode } from '@/shared/config/embed';
import { consumeUrlToken } from '@/shared/auth/url-token';

import { initFortAwesome } from '@/shared/config/config';
import AppModal from '@/shared/ui/AppModal.vue';
import JhiItemCountComponent from '@/shared/jhi-item-count.vue';
import JhiSortIndicatorComponent from '@/shared/sort/jhi-sort-indicator.vue';
import { useLoginModal } from '@/account/login-modal';
import AccountService from '@/account/account.service';
import { communityExtension } from './community-extension';
import { registerDbTypes, loadDbTypesFromServer } from '@/entities/data-source/db-types';
import { installExtensionRoutes, registerUiExtensions } from './extension/registry';
import type { DataYUiExtension } from './extension/types';

import '../content/scss/global.scss';
import '../content/scss/vendor.scss';
import '@/shared/dashboard/dashboard-theme.scss';

export interface CreateDataYAppOptions {
  /** 外部/第三方扩展包；内置扩展会自动加入。 */
  extensions?: DataYUiExtension[];
}

/**
 * 创建 DataY 前端应用，但不自动 mount。
 *
 * <p>默认入口只传内置扩展；外部入口通过 `@enterprise-extension` 别名注入外部扩展，
 * 由 Vite 在构建期完成组合。</p>
 */
export function createDataYApp(options: CreateDataYAppOptions = {}) {
  // 尽早消费 URL 中的 JWT：在路由守卫读取登录态之前完成存储，并立即从地址栏清除。
  consumeUrlToken();

  const extensions = [communityExtension, ...(options.extensions ?? [])].filter(Boolean);
  registerUiExtensions(extensions);
  registerDbTypes(extensions.flatMap(extension => extension.dataSourceTypes ?? []));
  installExtensionRoutes(router, extensions);

  const pinia = createPinia();

  // jhipster-needle-add-entity-service-to-main-import - JHipster will import entities services here

  const app = createApp({
    setup() {
      const { showLogin } = useLoginModal();
      const store = useStore();
      const accountService = new AccountService(store);
      provide(
        'currentLanguage',
        computed(() => store.account?.langKey ?? navigator.language ?? 'zh-cn'),
      );

      router.beforeResolve(async (to, from, next) => {
        if (!store.authenticated) {
          await accountService.update();
        }
        if (store.authenticated) {
          // 登录后合并后端 Provider 声明的数据源类型，新增数据源无需再改前端静态表。
          await loadDbTypesFromServer();
        }
        if (to.name === 'Login' && store.authenticated) {
          next({ path: '/' });
          return;
        }
        if (!store.authenticated && !to.meta.public) {
          if (isEmbedMode()) {
            // 嵌入模式下不把 iframe 跳到登录页，通知父应用重新获取 token。
            window.parent?.postMessage({ type: 'datay:auth-required' }, '*');
            next(false);
            return;
          }
          if (to.path !== '/login') {
            sessionStorage.setItem('jhi-redirect-url', to.fullPath);
          }
          next({ path: '/login' });
          return;
        }
        if (to.meta?.authorities && to.meta.authorities.length > 0) {
          const value = await accountService.hasAnyAuthorityAndCheckAuth(to.meta.authorities);
          if (!value) {
            next({ path: '/forbidden' });
            return;
          }
        }
        next();
      });

      setupAxiosInterceptors(
        error => {
          const url = error.response?.config?.url;
          const status = error.status || error.response.status;
          if (status === 401) {
            // Store logged out state.
            store.logout();
            if (isEmbedMode()) {
              // 嵌入场景下不弹登录框、不跳登录页，由父应用重新获取 token 后刷新 iframe。
              window.parent?.postMessage({ type: 'datay:auth-required' }, '*');
              return Promise.reject(error);
            }
            if (!url.endsWith('api/account') && !url.endsWith('api/authenticate')) {
              if (router.currentRoute.value.path !== '/login') {
                sessionStorage.setItem('jhi-redirect-url', router.currentRoute.value.fullPath);
              }
              // Ask for a new authentication
              showLogin();
              return;
            }
          }
          return Promise.reject(error);
        },
        error => {
          return Promise.reject(error);
        },
      );

      const { authenticated } = storeToRefs(store);
      provide('authenticated', authenticated);
      provide(
        'currentUsername',
        computed(() => store.account?.login),
      );

      provide('accountService', accountService);
      // jhipster-needle-add-entity-service-to-main - JHipster will import entities services here
    },
    render: () => h(App),
  });

  initFortAwesome(app);

  app
    .component('JhiItemCount', JhiItemCountComponent)
    .component('jhi-sort-indicator', JhiSortIndicatorComponent)
    .component('AppModal', AppModal)
    .use(router)
    .use(pinia)
    .use(ElementPlus, { locale: zhCn });

  return app;
}
