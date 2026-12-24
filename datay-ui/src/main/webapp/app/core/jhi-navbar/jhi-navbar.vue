<template>
  <nav data-cy="navbar" class="navbar navbar-expand-md navbar-dark jh-navbar">
    <el-button
      class="jh-nav-drawer-trigger"
      text
      circle
      :aria-label="navDrawerVisible ? '关闭导航菜单' : '打开导航菜单'"
      :aria-expanded="navDrawerVisible ? 'true' : 'false'"
      @click="navDrawerVisible = !navDrawerVisible"
    >
      <font-awesome-icon icon="bars" />
    </el-button>
    <router-link class="navbar-brand logo" to="/" aria-label="DataY 首页">
      <img class="logo-mark" :src="logoUrl" alt="" width="32" height="32" />
      <span class="logo-text">
        <span class="navbar-title">Data<span class="logo-y">Y</span></span>
        <span class="logo-tagline">轻量数据平台</span>
      </span>
    </router-link>

    <global-search class="jh-navbar-search" />

    <div class="collapse navbar-collapse" id="header-tabs">
      <ul class="navbar-nav jh-nav-main">
        <li v-if="authenticated && availableTenants.length > 1" class="nav-item dropdown pointer nav-item--tenant">
          <el-dropdown trigger="click" data-cy="tenantMenu" popper-class="jh-dropdown-menu">
            <a href="javascript:void(0)" class="nav-link dropdown-toggle tenant-trigger">
              <font-awesome-icon icon="building" class="tenant-icon" />
              <span class="nav-label">{{ currentTenantDisplay }}</span>
            </a>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item
                  v-for="t in availableTenants"
                  :key="t.id"
                  @click="switchTenant(t)"
                  :class="{ active: currentTenantId === t.id }"
                >
                  <span class="tenant-check">
                    <font-awesome-icon v-if="currentTenantId === t.id" icon="check" />
                  </span>
                  <span
                    >{{ t.name }} <small class="text-muted">({{ t.code }})</small></span
                  >
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </li>
        <li v-if="authenticated && availableTenants.length > 1" class="nav-item nav-divider" aria-hidden="true"></li>
        <li v-if="authenticated" class="nav-item dropdown pointer">
          <el-dropdown trigger="click" id="datasource-menu" @command="goToMenu" popper-class="jh-dropdown-menu">
            <a
              href="javascript:void(0)"
              class="nav-link dropdown-toggle"
              :class="{ 'is-active': subIsActive(['/data-source', '/file-management']) }"
            >
              <span class="no-bold">数据源</span>
            </a>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="/data-source">
                  <span>数据源管理</span>
                </el-dropdown-item>
                <el-dropdown-item command="/file-management">
                  <span>文件管理</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </li>
        <li v-if="authenticated" class="nav-item dropdown pointer">
          <el-dropdown trigger="click" id="integration-menu" @command="goToMenu" popper-class="jh-dropdown-menu">
            <a
              href="javascript:void(0)"
              class="nav-link dropdown-toggle"
              :class="{ 'is-active': subIsActive(['/etl-task', '/etl-task-realtime', '/data-sync', '/data-compare']) }"
            >
              <span class="no-bold">数据集成</span>
            </a>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="/etl-task">
                  <span>批量任务</span>
                </el-dropdown-item>
                <el-dropdown-item command="/etl-task-realtime">
                  <span>实时任务</span>
                </el-dropdown-item>
                <el-dropdown-item command="/data-sync">
                  <span>数据迁移</span>
                </el-dropdown-item>
                <el-dropdown-item command="/data-compare">
                  <span>数据比对</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </li>
        <li v-if="authenticated" class="nav-item dropdown pointer">
          <el-dropdown trigger="click" id="model-menu" @command="goToMenu" popper-class="jh-dropdown-menu">
            <a
              href="javascript:void(0)"
              class="nav-link dropdown-toggle"
              :class="{ 'is-active': subIsActive(['/data-model', '/metric', '/analysis-dataset']) }"
            >
              <span class="no-bold">数据模型</span>
            </a>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="/data-model">
                  <span>维度建模</span>
                </el-dropdown-item>
                <el-dropdown-item command="/metric">
                  <span>指标管理</span>
                </el-dropdown-item>
                <el-dropdown-item command="/analysis-dataset">
                  <span>分析数据集</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </li>
        <li v-if="authenticated" class="nav-item dropdown pointer">
          <el-dropdown trigger="click" id="entity-menu" data-cy="entity" @command="goToMenu" popper-class="jh-dropdown-menu">
            <a
              href="javascript:void(0)"
              class="nav-link dropdown-toggle"
              :class="{ 'is-active': subIsActive(['/sql-job', '/dag-job', '/shell-job']) }"
            >
              <span class="no-bold">数据开发</span>
            </a>
            <template #dropdown>
              <el-dropdown-menu>
                <entities-menu></entities-menu>
                <!-- jhipster-needle-add-entity-to-menu - JHipster will add entities to the menu here -->
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </li>
        <li v-if="authenticated" class="nav-item dropdown pointer">
          <el-dropdown trigger="click" id="ops-menu" @command="goToMenu" popper-class="jh-dropdown-menu">
            <a
              href="javascript:void(0)"
              class="nav-link dropdown-toggle"
              :class="{ 'is-active': subIsActive(['/job-instance', '/alert-center', '/cluster']) }"
            >
              <span class="no-bold">任务运维</span>
            </a>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="/job-instance">
                  <span>任务实例</span>
                </el-dropdown-item>
                <el-dropdown-item command="/alert-center">
                  <span>告警中心</span>
                </el-dropdown-item>
                <el-dropdown-item v-if="hasAnyAuthority('ROLE_ADMIN') && authenticated" command="/cluster">
                  <span>集群管理</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </li>
        <li v-if="authenticated" class="nav-item dropdown pointer">
          <el-dropdown trigger="click" id="asset-menu" @command="goToMenu" popper-class="jh-dropdown-menu">
            <a
              href="javascript:void(0)"
              class="nav-link dropdown-toggle"
              :class="{ 'is-active': subIsActive(['/data-map', '/asset-catalog', '/asset-tags']) }"
            >
              <span class="no-bold">数据资产</span>
            </a>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="/data-map">
                  <span>数据地图</span>
                </el-dropdown-item>
                <el-dropdown-item command="/asset-catalog">
                  <span>资产目录</span>
                </el-dropdown-item>
                <el-dropdown-item command="/asset-tags">
                  <span>资产标签</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </li>
        <li v-if="authenticated" class="nav-item dropdown pointer">
          <el-dropdown trigger="click" id="data-quality-menu" @command="goToMenu" popper-class="jh-dropdown-menu">
            <a
              href="javascript:void(0)"
              class="nav-link dropdown-toggle"
              :class="{ 'is-active': subIsActive(['/data-quality/rule', '/data-quality/task']) }"
            >
              <span class="no-bold">数据质量</span>
            </a>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="/data-quality/rule">
                  <span>质量规则</span>
                </el-dropdown-item>
                <el-dropdown-item command="/data-quality/task">
                  <span>质量检核</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </li>
        <template v-for="menu in extensionMenus" :key="menu.id">
          <li v-if="menu.children?.length" class="nav-item dropdown pointer">
            <el-dropdown
              trigger="click"
              :id="`extension-menu-${menu.id}`"
              @command="goToMenu"
              popper-class="jh-dropdown-menu"
            >
              <a
                href="javascript:void(0)"
                class="nav-link dropdown-toggle"
                :class="{ 'is-active': isExtensionActive(menu) }"
              >
                <span class="no-bold">{{ menu.label }}</span>
              </a>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item
                    v-for="child in menu.children"
                    :key="child.id"
                    :command="child.route"
                  >
                    <span>{{ child.label }}</span>
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </li>
          <li v-else class="nav-item">
            <router-link
              class="nav-link"
              :to="menu.route || '/'"
              :class="{ 'is-active': isExtensionActive(menu) }"
            >
              <span class="no-bold">{{ menu.label }}</span>
            </router-link>
          </li>
        </template>
        <li v-if="authenticated" class="nav-item dropdown pointer">
          <el-dropdown trigger="click" id="application-menu" @command="goToMenu" popper-class="jh-dropdown-menu">
            <a
              href="javascript:void(0)"
              class="nav-link dropdown-toggle"
              :class="{ 'is-active': subIsActive(['/metric-ai', '/data-api', '/analysis-dashboard', '/app-package']) }"
            >
              <span class="no-bold">数据应用</span>
            </a>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="/metric-ai">
                  <span>智能问数</span>
                </el-dropdown-item>
                <el-dropdown-item command="/data-api">
                  <span>API 服务</span>
                </el-dropdown-item>
                <el-dropdown-item command="/analysis-dashboard">
                  <span>分析看板</span>
                </el-dropdown-item>
                <el-dropdown-item command="/app-package">
                  <span>应用市场</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </li>
      </ul>
      <ul class="navbar-nav jh-nav-utility ml-auto">
        <notification-bell />
        <li class="nav-item nav-divider" aria-hidden="true"></li>
        <li class="nav-item dropdown pointer nav-item--account">
          <el-dropdown trigger="click" id="account-menu" data-cy="accountMenu" @command="goToMenu" popper-class="jh-dropdown-menu">
            <a
              href="javascript:void(0)"
              class="nav-link dropdown-toggle account-trigger"
              :class="{ 'is-active': subIsActive(['/account', '/admin', '/service-config']) }"
            >
              <span class="account-avatar" aria-hidden="true">{{ accountInitial }}</span>
              <span class="account-name">{{ accountLabel }}</span>
            </a>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-if="authenticated" data-cy="settings" command="/account/settings">
                  <font-awesome-icon icon="user" />
                  <span>个人设置</span>
                </el-dropdown-item>
                <el-dropdown-item v-if="hasAnyAuthority('ROLE_ADMIN') && authenticated" command="/admin/user-management">
                  <font-awesome-icon icon="users" />
                  <span>用户管理</span>
                </el-dropdown-item>

                <el-dropdown-item
                  v-for="item in extensionAccountMenuItems"
                  :key="item.id"
                  v-show="authenticated && isExtensionVisible(item) && (!item.authorities || hasAnyAuthority(item.authorities))"
                  :command="item.route"
                >
                  <font-awesome-icon :icon="item.icon || 'building'" />
                  <span>{{ item.label }}</span>
                </el-dropdown-item>

                <el-dropdown-item v-if="hasAnyAuthority('ROLE_ADMIN') && authenticated" command="/admin/role-management">
                  <font-awesome-icon icon="users-cog" />
                  <span>角色管理</span>
                </el-dropdown-item>
                <el-dropdown-item v-if="hasAnyAuthority('ROLE_ADMIN') && authenticated" command="/admin/role-data-scope">
                  <font-awesome-icon icon="lock" />
                  <span>数据权限</span>
                </el-dropdown-item>
                <el-dropdown-item v-if="hasAnyAuthority(['ROLE_ADMIN', 'ROLE_TENANT_ADMIN']) && authenticated" command="/service-config">
                  <font-awesome-icon icon="cog" />
                  <span>服务配置</span>
                </el-dropdown-item>
                <el-dropdown-item v-if="authenticated" data-cy="logout" id="logout" @click="logout()">
                  <font-awesome-icon icon="sign-out-alt" />
                  <span>退出</span>
                </el-dropdown-item>
                <el-dropdown-item v-if="!authenticated" data-cy="login" id="login" @click="showLogin()">
                  <font-awesome-icon icon="sign-in-alt" />
                  <span>登录</span>
                </el-dropdown-item>
                <el-dropdown-item v-if="!authenticated" command="/register" id="register">
                  <font-awesome-icon icon="user-plus" />
                  <span>注册</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </li>
      </ul>
    </div>
  </nav>

  <el-drawer
    v-model="navDrawerVisible"
    class="jh-nav-drawer"
    direction="ltr"
    size="420px"
    :with-header="false"
    destroy-on-close
    append-to-body
  >
    <div class="jh-nav-drawer__inner">
      <div class="jh-nav-drawer__brand">
        <img class="logo-mark" :src="logoUrl" alt="" width="28" height="28" />
        <span class="jh-nav-drawer__brand-text">
          <span class="jh-nav-drawer__title">Data<span class="logo-y">Y</span></span>
          <span class="jh-nav-drawer__tagline">轻量数据平台</span>
        </span>
      </div>
      <div class="jh-nav-drawer__columns">
        <div class="jh-nav-drawer__groups">
          <el-button
            v-for="entry in drawerNavEntries"
            :key="entry.label"
            text
            class="jh-nav-drawer__group"
            :class="{ 'is-active': activeDrawerGroup === entry.label }"
            @click="selectDrawerGroup(entry)"
          >
            <span class="jh-nav-drawer__group-label">{{ entry.label }}</span>
            <font-awesome-icon
              v-if="entry.children && entry.children.length"
              icon="chevron-right"
              class="jh-nav-drawer__group-arrow"
            />
          </el-button>
        </div>
        <div ref="rightPaneRef" class="jh-nav-drawer__children">
          <section
            v-for="(group, groupIndex) in drawerGroups"
            :key="group.label"
            :data-group-index="groupIndex"
            class="jh-nav-drawer__section"
            :class="{
              'is-active': activeDrawerGroup === group.label,
              'is-pulsing': pulseDrawerGroup === group.label,
            }"
          >
            <div class="jh-nav-drawer__section-title">{{ group.label }}</div>
            <div class="jh-nav-drawer__grid">
              <el-button
                v-for="child in group.children"
                :key="child.route"
                text
                class="jh-nav-drawer__link"
                @click="handleDrawerSelect(child.route)"
              >
                <span class="jh-nav-drawer__link-text">{{ child.label }}</span>
              </el-button>
            </div>
          </section>
        </div>
      </div>
      <div v-if="!authenticated" class="jh-nav-drawer__footer">
        <el-button text class="jh-nav-drawer__action" @click="loginFromDrawer">
          <font-awesome-icon icon="sign-in-alt" />
          <span>登录</span>
        </el-button>
        <el-button text class="jh-nav-drawer__action" @click="handleDrawerSelect('/register')">
          <font-awesome-icon icon="user-plus" />
          <span>注册</span>
        </el-button>
      </div>
    </div>
  </el-drawer>
</template>

<script lang="ts" src="./jhi-navbar.component.ts"></script>

<!-- Add "scoped" attribute to limit CSS to this component only -->
<style scoped>
/* ==========================================================================
    Navbar
    ========================================================================== */
.jh-navbar {
  --jh-nav-height: 48px;
  height: var(--jh-nav-height);
  padding: 0 20px;
  flex-wrap: nowrap;
  background:
    radial-gradient(1100px 130px at 10% -40%, rgba(92, 145, 255, 0.22), transparent 62%),
    linear-gradient(100deg, #09162d 0%, #102248 52%, #132b59 100%);
  border-bottom: 1px solid rgba(126, 166, 255, 0.16);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.05);
}

.jh-navbar .profile-image {
  margin: -10px 0;
  height: 40px;
  width: 40px;
  border-radius: 50%;
}

/* --------------------------------------------------------------------------
    Brand
    -------------------------------------------------------------------------- */
.navbar-brand.logo {
  display: flex;
  align-items: center;
  gap: 10px;
  height: var(--jh-nav-height);
  margin: 0 24px 0 0;
  padding: 0 24px 0 0;
  border-right: 1px solid rgba(255, 255, 255, 0.1);
}

.logo-mark {
  display: block;
  flex: none;
  width: 32px;
  height: 32px;
  border-radius: 4px;
  filter: drop-shadow(0 4px 10px rgba(47, 125, 246, 0.35));
}

.logo-text {
  display: flex;
  flex-direction: column;
  justify-content: center;
  line-height: 1.15;
}

.navbar-title {
  display: block;
  color: #fff;
  font-size: 19px;
  font-weight: 700;
  letter-spacing: 0.4px;
}

.logo-y {
  color: #8ec5ff;
}

.logo-tagline {
  margin-top: 2px;
  color: rgba(210, 226, 255, 0.5);
  font-size: 10px;
  font-weight: 400;
  letter-spacing: 0.16em;
  white-space: nowrap;
}

/* --------------------------------------------------------------------------
    Primary navigation
    -------------------------------------------------------------------------- */
.jh-navbar .navbar-collapse {
  display: flex !important;
  flex-basis: auto;
  flex-grow: 0;
  height: var(--jh-nav-height);
  align-items: stretch;
}

/* 主导航已迁移到左上角抽屉菜单，隐藏顶栏上的横向菜单。 */
.jh-navbar .jh-nav-main {
  display: none;
}

/* 顶栏全局搜索 */
.jh-navbar .jh-navbar-search {
  flex: 0 1 300px;
  width: 300px;
  min-width: 160px;
  margin-right: 12px;
  margin-left: auto;
}

.jh-navbar .navbar-nav {
  align-items: stretch;
  padding: 0;
  margin: 0;
}

.jh-navbar .navbar-nav > .nav-item {
  display: flex;
  align-items: stretch;
  margin: 0;
}

/* Element Plus dropdown wrapper resets font-size/line-height to 14px/1.
   Stretch it to the full header height so the trigger fills the nav row. */
.jh-navbar :deep(.el-dropdown) {
  display: flex;
  align-items: stretch;
  height: 100%;
  font-size: inherit;
  line-height: inherit;
  color: inherit;
  vertical-align: baseline;
}

.jh-navbar .navbar-nav a.nav-link {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 100%;
  padding: 0 14px;
  border-radius: 0;
  color: rgba(224, 235, 255, 0.72);
  font-size: 14px;
  font-weight: 500;
  letter-spacing: 0.2px;
  transition:
    color 0.18s ease,
    background 0.18s ease;
}

.jh-navbar .navbar-nav a.nav-link:hover,
.jh-navbar .navbar-nav a.nav-link:focus {
  color: #fff;
  background: rgba(255, 255, 255, 0.06);
  outline: none;
}

.jh-navbar .navbar-nav a.nav-link.is-active {
  color: #fff;
  background: rgba(122, 178, 255, 0.18);
}

/* Caret: replace Bootstrap's solid triangle with a fine chevron. */
.jh-navbar .navbar-nav a.nav-link.dropdown-toggle::after {
  content: '';
  display: inline-block;
  width: 5px;
  height: 5px;
  margin: -2px 0 0 1px;
  border: 0;
  border-right: 1.5px solid currentColor;
  border-bottom: 1.5px solid currentColor;
  opacity: 0.55;
  transform: rotate(45deg);
  transition: opacity 0.18s ease;
}

.jh-navbar .navbar-nav a.nav-link.dropdown-toggle:hover::after,
.jh-navbar .navbar-nav a.nav-link.dropdown-toggle.is-active::after {
  opacity: 0.9;
}

.jh-navbar .navbar-nav > .nav-item.nav-divider {
  flex: none;
  align-self: center;
  width: 1px;
  height: 20px;
  margin: 0 10px;
  background: rgba(255, 255, 255, 0.12);
}

.jh-navbar .nav-item--tenant {
  margin-right: 2px;
}

.jh-navbar .tenant-trigger {
  color: rgba(224, 235, 255, 0.82);
}

.jh-navbar .nav-label {
  max-width: 132px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.jh-navbar .tenant-icon {
  font-size: 12px;
  opacity: 0.7;
}

.jh-navbar .tenant-trigger:hover .tenant-icon {
  opacity: 1;
}

/* --------------------------------------------------------------------------
    Utility area
    -------------------------------------------------------------------------- */
.jh-navbar .jh-nav-utility {
  flex-direction: row;
  align-items: stretch;
}

.jh-navbar .account-trigger {
  padding-right: 8px !important;
  padding-left: 12px !important;
}

.account-avatar {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: 50%;
  background: linear-gradient(135deg, #3b82f6 0%, #7cb6ff 100%);
  box-shadow: 0 0 0 1px rgba(255, 255, 255, 0.25);
  color: #fff;
  font-size: 12px;
  font-weight: 600;
  line-height: 1;
}

.account-name {
  max-width: 128px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* --------------------------------------------------------------------------
    Persistent drawer trigger (top-left)
    -------------------------------------------------------------------------- */
.jh-navbar .jh-nav-drawer-trigger {
  flex: none;
  width: 34px;
  height: 34px;
  margin: 0 10px 0 0;
  color: rgba(224, 235, 255, 0.82);
  font-size: 16px;
}

.jh-navbar .jh-nav-drawer-trigger:hover,
.jh-navbar .jh-nav-drawer-trigger:focus {
  color: #fff;
  background: rgba(255, 255, 255, 0.08);
}

/* --------------------------------------------------------------------------
    Navigation drawer (light, two columns: level-1 / level-2)
    -------------------------------------------------------------------------- */
:global(.jh-nav-drawer .el-drawer__body) {
  padding: 0;
  background: #fff;
}

:global(.jh-nav-drawer) {
  max-width: 92vw;
}

.jh-nav-drawer__inner {
  display: flex;
  flex-direction: column;
  height: 100%;
  color: #334155;
  background: #fff;
}

.jh-nav-drawer__brand {
  display: flex;
  flex: none;
  align-items: center;
  gap: 10px;
  height: 48px;
  padding: 0 18px;
  background:
    radial-gradient(1100px 130px at 10% -40%, rgba(92, 145, 255, 0.22), transparent 62%),
    linear-gradient(100deg, #09162d 0%, #102248 52%, #132b59 100%);
  border-bottom: 1px solid rgba(126, 166, 255, 0.16);
}

.jh-nav-drawer__brand-text {
  display: flex;
  flex-direction: column;
  justify-content: center;
  line-height: 1.15;
}

.jh-nav-drawer__tagline {
  margin-top: 2px;
  color: rgba(210, 226, 255, 0.5);
  font-size: 10px;
  font-weight: 400;
  letter-spacing: 0.16em;
  white-space: nowrap;
}

.jh-nav-drawer__title {
  color: #fff;
  font-size: 19px;
  font-weight: 700;
  letter-spacing: 0.4px;
}

.jh-nav-drawer__title .logo-y {
  color: #8ec5ff;
}

.jh-nav-drawer__columns {
  display: flex;
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

/* 第一栏：一级菜单 */
.jh-nav-drawer__groups {
  flex: none;
  width: 124px;
  padding: 8px 6px;
  overflow-y: auto;
  border-right: 1px solid #e6ecf5;
  background: #f5f8fd;
}

.jh-nav-drawer__groups .jh-nav-drawer__group {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  height: 40px;
  margin: 0 !important;
  padding: 0 10px !important;
  border-radius: 6px;
  color: #5b6b82;
  font-size: 13px;
  font-weight: 500;
}

.jh-nav-drawer__groups .jh-nav-drawer__group:hover,
.jh-nav-drawer__groups .jh-nav-drawer__group:focus {
  color: #2563eb;
  background: #eaf2ff;
}

.jh-nav-drawer__groups .jh-nav-drawer__group.is-active {
  color: #1d4ed8;
  background: #e3edff;
  box-shadow: inset 3px 0 0 #3b82f6;
  font-weight: 600;
}

.jh-nav-drawer__group-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.jh-nav-drawer__group-arrow {
  flex: none;
  margin-left: 4px;
  font-size: 10px;
  opacity: 0.45;
}

/* 第二栏：二级菜单，一行两个平铺 */
.jh-nav-drawer__children {
  position: relative;
  flex: 1;
  min-width: 0;
  padding: 8px 14px 16px;
  overflow-y: auto;
  background: #fff;
}

.jh-nav-drawer__section {
  padding: 4px 6px;
  border-radius: 8px;
  transition: background-color 0.18s ease;
}

.jh-nav-drawer__section + .jh-nav-drawer__section {
  margin-top: 4px;
  padding-top: 8px;
  border-top: 1px dashed #e8eef7;
}

.jh-nav-drawer__section.is-active {
  background: #f0f6ff;
}

.jh-nav-drawer__section.is-active .jh-nav-drawer__section-title {
  color: #2563eb;
}

/* 右栏内容全部可见、无需滚动时，点击一级菜单仍能获得可见反馈。 */
@keyframes jh-nav-drawer-section-pulse {
  0% {
    background: #dbeafe;
  }
  100% {
    background: #f0f6ff;
  }
}

.jh-nav-drawer__section.is-pulsing {
  animation: jh-nav-drawer-section-pulse 0.65s ease-out;
}

@media (prefers-reduced-motion: reduce) {
  .jh-nav-drawer__section {
    transition: none;
  }

  .jh-nav-drawer__section.is-pulsing {
    animation: none;
  }
}

.jh-nav-drawer__section-title {
  padding: 4px 4px 7px;
  color: #94a3b8;
  font-size: 11px;
  letter-spacing: 0.08em;
}

.jh-nav-drawer__grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px;
}

.jh-nav-drawer__children .jh-nav-drawer__link {
  display: flex;
  justify-content: flex-start;
  width: 100%;
  height: 36px;
  margin: 0 !important;
  padding: 0 10px !important;
  border-radius: 6px;
  color: #334155;
  font-size: 13px;
}

.jh-nav-drawer__children .jh-nav-drawer__link:hover,
.jh-nav-drawer__children .jh-nav-drawer__link:focus {
  color: #2563eb;
  background: #eef4ff;
}

.jh-nav-drawer__link-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.jh-nav-drawer__footer {
  display: flex;
  flex: none;
  flex-direction: column;
  padding: 10px 12px 16px;
  border-top: 1px solid #edf1f7;
  background: #fbfcfe;
}

.jh-nav-drawer__action {
  justify-content: flex-start;
  width: 100%;
  margin: 0 !important;
  color: #5b6b82;
}

.jh-nav-drawer__action:hover,
.jh-nav-drawer__action:focus {
  color: #1d4ed8;
  background: #f1f5fb;
}

@media screen and (max-width: 1280px) {
  .jh-navbar {
    padding: 0 16px;
  }

  .navbar-brand.logo {
    margin-right: 14px;
    padding-right: 16px;
  }

  .jh-navbar .navbar-nav a.nav-link {
    padding: 0 10px;
    font-size: 13px;
  }
}

@media screen and (max-width: 1080px) {
  .logo-tagline {
    display: none;
  }

  .navbar-brand.logo {
    margin-right: 8px;
    padding-right: 10px;
    border-right: none;
  }

  .jh-navbar .navbar-nav a.nav-link {
    padding: 0 8px;
    font-size: 12.5px;
  }

  .account-name {
    display: none;
  }

  .jh-navbar .nav-item.nav-divider {
    margin: 0 6px;
  }

  .jh-navbar .jh-navbar-search {
    flex-basis: 240px;
    width: 240px;
    margin-right: 10px;
  }
}

@media screen and (max-width: 800px) {
  .jh-navbar {
    padding: 0 12px;
  }

  .navbar-brand.logo {
    gap: 8px;
    margin-right: 6px;
    padding-right: 6px;
  }

  .jh-navbar .jh-navbar-search {
    flex: 1 1 160px;
    width: auto;
    max-width: 200px;
    min-width: 96px;
    margin-right: 6px;
    margin-left: auto;
  }

  .logo-mark {
    width: 28px;
    height: 28px;
  }

  .navbar-title {
    font-size: 18px;
  }

  .jh-navbar .navbar-nav a.nav-link {
    gap: 4px;
    padding: 0 6px;
    font-size: 12px;
  }

  .jh-navbar .account-trigger {
    padding-right: 4px !important;
    padding-left: 6px !important;
  }

  .account-avatar {
    width: 26px;
    height: 26px;
  }

  .jh-navbar .nav-item.nav-divider {
    margin: 0 4px;
  }
}

@media screen and (max-width: 560px) {
  .jh-navbar {
    padding: 0 8px;
  }

  .navbar-brand.logo .logo-text {
    display: none;
  }

  .jh-navbar .jh-navbar-search {
    min-width: 110px;
  }
}
</style>
