import {
  type Ref,
  computed,
  defineComponent,
  inject,
  nextTick,
  ref,
  watch,
  onMounted,
  onBeforeUnmount,
} from "vue";

import { useRouter } from "vue-router";
import { useLoginModal } from "@/account/login-modal";
import type AccountService from "@/account/account.service";
import EntitiesMenu from "@/entities/entities-menu.vue";
import NotificationBell from "@/core/notification/notification-bell.vue";
import GlobalSearch from "@/core/jhi-navbar/GlobalSearch.vue";
import axios from "axios";
import { listExtensionAccountMenuItems, listExtensionMenus } from "@/extension/registry";
import type { MenuContribution, MenuItemContribution } from "@/extension/types";

import { useStore } from "@/store";
import TenantSwitchService from "@/account/tenant-switch.service";

interface NavDrawerChild {
  label: string;
  route: string;
}

interface NavDrawerEntry {
  label: string;
  route?: string;
  children?: NavDrawerChild[];
}

export default defineComponent({
  name: "JhiNavbar",
  components: {
    "entities-menu": EntitiesMenu,
    "notification-bell": NotificationBell,
    "global-search": GlobalSearch,
  },
  setup() {
    const { showLogin } = useLoginModal();
    const accountService = inject<AccountService>("accountService");
    const currentLanguage = inject(
      "currentLanguage",
      () => computed(() => navigator.language ?? "zh-cn"),
      true,
    );

    const router = useRouter();
    const store = useStore();
    const tenantSwitchService = new TenantSwitchService();

    const version = `v${APP_VERSION}`;
    const logoUrl = "/content/images/logo.svg";
    const hasAnyAuthorityValues: Ref<any> = ref({});

    const openAPIEnabled = computed(
      () => store.activeProfiles.indexOf("api-docs") > -1,
    );
    const inProduction = computed(
      () => store.activeProfiles.indexOf("prod") > -1,
    );
    const authenticated = computed(() => store.authenticated);
    const isAdmin = computed(() => (store.account?.authorities ?? []).includes('ROLE_ADMIN'));

    const extensionFeatures: Ref<Record<string, boolean>> = ref({});
    const isExtensionVisible = (item: MenuItemContribution) =>
      !item.feature || extensionFeatures.value[item.feature] !== false;
    const extensionAccountMenuItems = computed(() => listExtensionAccountMenuItems());
    const extensionMenus = computed<MenuContribution[]>(() =>
      listExtensionMenus()
        .filter(isExtensionVisible)
        .map(menu => ({
          ...menu,
          children: menu.children?.filter(isExtensionVisible),
        }))
        .filter(menu => !menu.children || menu.children.length > 0),
    );
    const isExtensionActive = (menu: MenuContribution) => {
      const paths = [menu.route, ...(menu.children ?? []).map(child => child.route)].filter(
        Boolean,
      ) as string[];
      const currentPath = router.currentRoute.value.path;
      return paths.some(
        path => currentPath === path || currentPath.startsWith(`${path}/`),
      );
    };
    const loadExtensionFeatures = async () => {
      if (!authenticated.value) {
        extensionFeatures.value = {};
        return;
      }
      try {
        const response = await axios.get("/api/features");
        extensionFeatures.value = response.data?.features ?? {};
      } catch {
        extensionFeatures.value = {};
      }
    };
    watch(authenticated, loadExtensionFeatures);
    onMounted(loadExtensionFeatures);
    const accountLabel = computed(() =>
      authenticated.value ? (store.account?.login ?? "账号") : "账号",
    );
    const accountInitial = computed(() => {
      const label = store.account?.login || "账号";
      return label.slice(0, 1).toUpperCase();
    });

    const availableTenants: Ref<any[]> = ref([]);
    const currentTenantId: Ref<number | null> = ref(null);
    const currentTenantDisplay = computed(() => {
      const found = availableTenants.value.find(
        (t) => t.id === currentTenantId.value,
      );
      if (found) return found.name;
      if (availableTenants.value.length > 0)
        return availableTenants.value[0].name;
      return "租户";
    });

    const loadTenants = async () => {
      if (!authenticated.value) return;
      try {
        const res = await tenantSwitchService.getMyTenants();
        availableTenants.value = res.data || [];
        store.setAvailableTenants(availableTenants.value);

        const token =
          localStorage.getItem("jhi-authenticationToken") ||
          sessionStorage.getItem("jhi-authenticationToken");
        let jwtTenantId: number | null = null;
        if (token) {
          try {
            const payload = JSON.parse(atob(token.split(".")[1]));
            jwtTenantId = payload.tenantId ?? null;
          } catch {
            // ignore
          }
        }
        currentTenantId.value =
          jwtTenantId ?? availableTenants.value[0]?.id ?? null;
      } catch {
        availableTenants.value = [];
        store.setAvailableTenants([]);
      }
    };

    watch(
      authenticated,
      (val) => {
        if (val) {
          loadTenants();
        } else {
          availableTenants.value = [];
          currentTenantId.value = null;
        }
      },
      { immediate: true },
    );

    onMounted(() => {
      if (authenticated.value) {
        loadTenants();
      }
    });

    const subIsActive = (input: string | string[]) => {
      const paths = Array.isArray(input) ? input : [input];
      const currentPath = router.currentRoute.value.path;
      return paths.some((path) => {
        // 按路径段匹配，避免 /metric 误命中 /metric-ai 这类同前缀路由。
        return currentPath === path || currentPath.startsWith(`${path}/`);
      });
    };

    const goToMenu = (path: string) => {
      if (typeof path === 'string' && path) {
        router.push(path);
      }
    };

    // 左上角常驻菜单：两栏平铺，左栏一级菜单，右栏二级菜单。
    const navDrawerVisible = ref(false);
    const activeDrawerGroup = ref('');
    const pulseDrawerGroup = ref('');
    const rightPaneRef = ref<HTMLElement | null>(null);
    let pulseTimer: ReturnType<typeof setTimeout> | null = null;

    const drawerNavEntries = computed<NavDrawerEntry[]>(() => {
      if (!authenticated.value) {
        return [];
      }
      const entries: NavDrawerEntry[] = [
        {
          label: '数据源',
          children: [
            { label: '数据源管理', route: '/data-source' },
            { label: '文件管理', route: '/file-management' },
          ],
        },
        {
          label: '数据集成',
          children: [
            { label: '批量任务', route: '/etl-task' },
            { label: '实时任务', route: '/etl-task-realtime' },
            { label: '数据迁移', route: '/data-sync' },
            { label: '数据比对', route: '/data-compare' },
          ],
        },
        {
          label: '数据模型',
          children: [
            { label: '维度建模', route: '/data-model' },
            { label: '指标管理', route: '/metric' },
            { label: '分析数据集', route: '/analysis-dataset' },
          ],
        },
        {
          label: '数据开发',
          children: [
            { label: 'SQL 任务', route: '/sql-job' },
            { label: '任务编排', route: '/dag-job' },
            { label: 'Shell 任务', route: '/shell-job' },
          ],
        },
        {
          label: '任务运维',
          children: [
            { label: '任务实例', route: '/job-instance' },
            { label: '告警中心', route: '/alert-center' },
            ...(isAdmin.value ? [{ label: '集群管理', route: '/cluster' }] : []),
          ],
        },
        {
          label: '数据资产',
          children: [
            { label: '数据地图', route: '/data-map' },
            { label: '资产目录', route: '/asset-catalog' },
            { label: '资产标签', route: '/asset-tags' },
          ],
        },
        {
          label: '数据质量',
          children: [
            { label: '质量规则', route: '/data-quality/rule' },
            { label: '质量检核', route: '/data-quality/task' },
            { label: '质量报告', route: '/data-quality/report' },
            { label: '质量工单', route: '/data-quality/work-order' },
          ],
        },
        {
          label: '数据应用',
          children: [
            { label: '智能问数', route: '/metric-ai' },
            { label: 'API 服务', route: '/data-api' },
            { label: '分析看板', route: '/analysis-dashboard' },
            { label: '应用市场', route: '/app-package' },
          ],
        },
      ];

      for (const menu of extensionMenus.value) {
        if (menu.children && menu.children.length > 0) {
          const children = menu.children
            .filter(child => !!child.route)
            .map(child => ({ label: child.label, route: child.route as string }));
          if (children.length > 0) {
            entries.push({ label: menu.label, children });
          }
        } else if (menu.route) {
          entries.push({ label: menu.label, route: menu.route });
        }
      }

      if (availableTenants.value.length > 1) {
        entries.unshift({
          label: '切换租户',
          children: availableTenants.value.map((tenant: any) => ({
            label: `${tenant.name} (${tenant.code})`,
            route: `tenant:${tenant.id}`,
          })),
        });
      }

      return entries;
    });

    const drawerGroups = computed(() =>
      drawerNavEntries.value.filter(entry => entry.children && entry.children.length > 0),
    );

    const handleDrawerSelect = (index: string) => {
      navDrawerVisible.value = false;
      if (!index) {
        return;
      }
      if (index.startsWith('tenant:')) {
        const id = Number(index.slice('tenant:'.length));
        const tenant = availableTenants.value.find((item: any) => item.id === id);
        if (tenant) {
          switchTenant(tenant);
        }
        return;
      }
      router.push(index);
    };

    const scrollDrawerGroupIntoView = (label: string) => {
      const groupIndex = drawerGroups.value.findIndex(group => group.label === label);
      if (groupIndex < 0) {
        return;
      }
      nextTick(() => {
        const container = rightPaneRef.value;
        if (!container) {
          return;
        }
        const section = container.querySelector<HTMLElement>(`[data-group-index="${groupIndex}"]`);
        if (section && typeof container.scrollTo === 'function') {
          container.scrollTo({ top: section.offsetTop, behavior: 'smooth' });
        }
      });
    };

    // 高分辨率下右栏无需滚动，点击一级菜单时用短暂脉冲提示对应的二级分组。
    const pulseDrawerSection = (label: string) => {
      if (pulseTimer) {
        clearTimeout(pulseTimer);
        pulseTimer = null;
      }
      pulseDrawerGroup.value = '';
      nextTick(() => {
        pulseDrawerGroup.value = label;
        pulseTimer = setTimeout(() => {
          pulseDrawerGroup.value = '';
          pulseTimer = null;
        }, 650);
      });
    };

    const resolveDrawerGroupByRoute = () => {
      const currentPath = router.currentRoute.value.path;
      const matched = drawerGroups.value.find(group =>
        (group.children ?? []).some(child => {
          return currentPath === child.route || currentPath.startsWith(`${child.route}/`);
        }),
      );
      return matched?.label ?? drawerGroups.value[0]?.label ?? '';
    };

    const selectDrawerGroup = (entry: NavDrawerEntry) => {
      if (!entry.children || entry.children.length === 0) {
        if (entry.route) {
          handleDrawerSelect(entry.route);
        }
        return;
      }
      activeDrawerGroup.value = entry.label;
      pulseDrawerSection(entry.label);
      scrollDrawerGroupIntoView(entry.label);
    };

    watch(navDrawerVisible, visible => {
      if (visible) {
        const label = resolveDrawerGroupByRoute();
        activeDrawerGroup.value = label;
        scrollDrawerGroupIntoView(label);
      }
    });

    watch(drawerGroups, groups => {
      if (navDrawerVisible.value && !groups.some(group => group.label === activeDrawerGroup.value)) {
        activeDrawerGroup.value = groups[0]?.label ?? '';
      }
    });

    onBeforeUnmount(() => {
      if (pulseTimer) {
        clearTimeout(pulseTimer);
        pulseTimer = null;
      }
    });

    const isRememberMe = () =>
      !!localStorage.getItem("jhi-authenticationToken");

    const switchTenant = async (tenant: any) => {
      if (tenant.id === currentTenantId.value) return;
      try {
        const res = await tenantSwitchService.switchTenant(tenant.id);
        const jwt = res.headers.authorization?.slice(7);
        if (jwt) {
          const remember = isRememberMe();
          if (remember) {
            localStorage.setItem("jhi-authenticationToken", jwt);
            sessionStorage.removeItem("jhi-authenticationToken");
          } else {
            sessionStorage.setItem("jhi-authenticationToken", jwt);
            localStorage.removeItem("jhi-authenticationToken");
          }
          TenantSwitchService.cacheTenant(
            { id: tenant.id, code: tenant.code, name: tenant.name },
            remember,
          );
          currentTenantId.value = tenant.id;
          await accountService.retrieveAccount();
          store.incrementTenantVersion();
          router.replace({
            path: router.currentRoute.value.fullPath,
            force: true,
          });
        }
      } catch (err) {
        console.error("Failed to switch tenant", err);
      }
    };

    const logout = async () => {
      localStorage.removeItem("jhi-authenticationToken");
      sessionStorage.removeItem("jhi-authenticationToken");
      TenantSwitchService.clearCache();
      store.logout();
      router.push("/login");
    };

    const loginFromDrawer = () => {
      navDrawerVisible.value = false;
      showLogin();
    };

    return {
      logout,
      subIsActive,
      goToMenu,
      navDrawerVisible,
      activeDrawerGroup,
      pulseDrawerGroup,
      drawerNavEntries,
      drawerGroups,
      rightPaneRef,
      selectDrawerGroup,
      handleDrawerSelect,
      loginFromDrawer,
      accountService,
      showLogin,
      version,
      logoUrl,
      currentLanguage,
      hasAnyAuthorityValues,
      openAPIEnabled,
      inProduction,
      authenticated,
      extensionMenus,
      extensionAccountMenuItems,
      isExtensionVisible,
      isExtensionActive,
      accountLabel,
      accountInitial,
      availableTenants,
      currentTenantId,
      currentTenantDisplay,
      switchTenant,
    };
  },
  methods: {
    hasAnyAuthority(authorities: any): boolean {
      this.accountService
        .hasAnyAuthorityAndCheckAuth(authorities)
        .then((value) => {
          if (this.hasAnyAuthorityValues[authorities] !== value) {
            this.hasAnyAuthorityValues = {
              ...this.hasAnyAuthorityValues,
              [authorities]: value,
            };
          }
        });
      return this.hasAnyAuthorityValues[authorities] ?? false;
    },
  },
});