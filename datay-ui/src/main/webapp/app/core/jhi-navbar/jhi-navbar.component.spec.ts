import { vitest } from 'vitest';
import { computed, nextTick } from 'vue';
import { shallowMount } from '@vue/test-utils';
import { type Router } from 'vue-router';
import { createTestingPinia } from '@pinia/testing';

import JhiNavbar from './jhi-navbar.vue';
import { useStore } from '@/store';
import { createRouter } from '@/router';
import { useLoginModal } from '@/account/login-modal';

type JhiNavbarComponentType = InstanceType<typeof JhiNavbar>;

const pinia = createTestingPinia({ stubActions: false });
const store = useStore();

describe('JhiNavbar', () => {
  let jhiNavbar: JhiNavbarComponentType;
  let login: ReturnType<typeof useLoginModal>;
  const accountService = { hasAnyAuthorityAndCheckAuth: vitest.fn().mockImplementation(() => Promise.resolve(true)) };
  let router: Router;

  beforeEach(() => {
    router = createRouter();
    const wrapper = shallowMount(JhiNavbar, {
      global: {
        plugins: [pinia, router],
        stubs: {
          'font-awesome-icon': true,
          'b-navbar': true,
          'b-navbar-nav': true,
          'b-dropdown-item': true,
          'b-collapse': true,
          'b-nav-item': true,
          'b-nav-item-dropdown': true,
          'b-navbar-toggle': true,
          'b-navbar-brand': true,
        },
        provide: {
          currentLanguage: computed(() => 'foo'),
          accountService,
        },
      },
    });
    jhiNavbar = wrapper.vm;
    login = useLoginModal();
  });

  it('should not have user data set', () => {
    expect(jhiNavbar.authenticated).toBeFalsy();
    expect(jhiNavbar.openAPIEnabled).toBeFalsy();
    expect(jhiNavbar.inProduction).toBeFalsy();
  });

  it('should have user data set after authentication', () => {
    store.setAuthentication({ login: 'test' });

    expect(jhiNavbar.authenticated).toBeTruthy();
  });

  it('should have profile info set after info retrieved', () => {
    store.setActiveProfiles(['prod', 'api-docs']);

    expect(jhiNavbar.openAPIEnabled).toBeTruthy();
    expect(jhiNavbar.inProduction).toBeTruthy();
  });

  it('should use login service', () => {
    jhiNavbar.showLogin();

    expect(login.showLogin).toHaveBeenCalled();
  });

  it('should use account service', () => {
    jhiNavbar.hasAnyAuthority('auth');

    expect(accountService.hasAnyAuthorityAndCheckAuth).toHaveBeenCalled();
  });

  it('logout should clear credentials', async () => {
    store.setAuthentication({ login: 'test' });
    const pushSpy = vitest.spyOn(router, 'push').mockResolvedValue(undefined);

    await jhiNavbar.logout();

    expect(jhiNavbar.authenticated).toBeFalsy();
    expect(pushSpy).toHaveBeenCalledWith('/login');
  });

  it('should determine active route', async () => {
    await router.push('/toto');

    expect(jhiNavbar.subIsActive('/titi')).toBeFalsy();
    expect(jhiNavbar.subIsActive('/toto')).toBeTruthy();
    expect(jhiNavbar.subIsActive(['/toto', 'toto'])).toBeTruthy();
  });

  it('should toggle the navigation drawer', () => {
    expect(jhiNavbar.navDrawerVisible).toBeFalsy();
    jhiNavbar.navDrawerVisible = true;
    expect(jhiNavbar.navDrawerVisible).toBeTruthy();
  });

  it('should build two-level drawer entries after authentication', () => {
    store.setAuthentication({ login: 'test' });

    expect(jhiNavbar.drawerNavEntries.length).toBeGreaterThan(0);
    expect(jhiNavbar.drawerGroups.every(group => (group.children?.length ?? 0) > 0)).toBeTruthy();
  });

  it('should switch active drawer group and trigger pulse feedback', async () => {
    store.setAuthentication({ login: 'test' });
    const group = jhiNavbar.drawerGroups[1];

    jhiNavbar.selectDrawerGroup(group);
    await nextTick();

    expect(jhiNavbar.activeDrawerGroup).toBe(group.label);
    expect(jhiNavbar.pulseDrawerGroup).toBe(group.label);
  });

  it('should select the drawer group matching the current route when opening', async () => {
    store.setAuthentication({ login: 'test' });
    await router.push('/metric');

    jhiNavbar.navDrawerVisible = true;
    await nextTick();

    expect(jhiNavbar.activeDrawerGroup).toBe('数据模型');
  });
});
