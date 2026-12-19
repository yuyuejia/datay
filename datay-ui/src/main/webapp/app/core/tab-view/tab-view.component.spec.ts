import { flushPromises, mount } from '@vue/test-utils';
import { defineComponent, h } from 'vue';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { beforeEach, describe, expect, it } from 'vitest';

import { useAccountStore } from '@/shared/config/store/account-store';
import { useTabStore } from '@/shared/config/store/tab-store';
import TabView from './tab-view.vue';

const createCreatePage = () => {
  const mounts = { value: 0 };
  const component = defineComponent({
    name: 'DataModelUpdate',
    setup() {
      mounts.value++;
      return () => h('div', `create-${mounts.value}`);
    },
  });
  return { mounts, component };
};

const createListPage = (name: string, mounts: { value: number }) =>
  defineComponent({
    name,
    setup() {
      mounts.value++;
      return () => h('div', name);
    },
  });

describe('TabView keep-alive cache lifecycle', () => {
  let pinia: ReturnType<typeof createPinia>;

  beforeEach(() => {
    pinia = createPinia();
    setActivePinia(pinia);
    useAccountStore().authenticated = true;
  });

  it('evicts cached create page when returning to the list route', async () => {
    const createPage = createCreatePage();
    const dataModelListMounts = { value: 0 };
    const dataSourceListMounts = { value: 0 };

    const EntitiesHost = defineComponent({
      name: 'Entities',
      components: {},
      setup() {
        const tabStore = useTabStore();
        return {
          cachedViews: () => tabStore.cachedViews,
        };
      },
      template: `
        <router-view v-slot="{ Component }">
          <keep-alive :include="cachedViews()">
            <component v-if="!$route.meta.listPage" :is="Component" :key="$route.fullPath" />
          </keep-alive>
          <component v-if="$route.meta.listPage" :is="Component" :key="$route.fullPath" />
        </router-view>
      `,
    });

    const RootHost = defineComponent({
      name: 'RootHost',
      components: { TabView },
      template: '<div><tab-view /><router-view /></div>',
    });

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        {
          path: '/',
          name: 'Entities',
          component: EntitiesHost,
          children: [
            {
              path: 'data-model',
              name: 'DataModel',
              component: createListPage('DataModel', dataModelListMounts),
              meta: { listPage: true },
            },
            {
              path: 'data-model/new',
              name: 'DataModelCreate',
              component: createPage.component,
            },
            {
              path: 'data-source',
              name: 'DataSource',
              component: createListPage('DataSource', dataSourceListMounts),
              meta: { listPage: true },
            },
          ],
        },
      ],
    });

    router.push('/data-model');
    await router.isReady();

    const wrapper = mount(RootHost, {
      global: {
        plugins: [pinia, router],
        stubs: {
          'font-awesome-icon': true,
        },
      },
    });
    await flushPromises();
    expect(dataModelListMounts.value).toBe(1);

    await router.push('/data-model/new?directoryId=d1');
    await flushPromises();
    expect(createPage.mounts.value).toBe(1);
    expect(useTabStore().cachedViews).toContain('DataModelUpdate');

    // 切换到其他菜单页签再回来时保留新建页状态。
    await router.push('/data-source');
    await flushPromises();
    await router.push('/data-model/new?directoryId=d1');
    await flushPromises();
    expect(createPage.mounts.value).toBe(1);

    // 回到列表后释放嵌套页面缓存，再次新建应重新挂载。
    await router.push('/data-model');
    await flushPromises();
    expect(dataModelListMounts.value).toBe(2);
    expect(useTabStore().tabs.find(tab => tab.name === 'DataModel')?.cachedComponents).toEqual([]);

    await router.push('/data-model/new?directoryId=d1');
    await flushPromises();
    expect(createPage.mounts.value).toBe(2);

    wrapper.unmount();
  });
});
