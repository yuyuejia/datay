import { shallowRef } from 'vue';
import type { Component } from 'vue';
import type { Router } from 'vue-router';
import type { DataYUiExtension, MenuContribution } from './types';

const registeredExtensions = shallowRef<DataYUiExtension[]>([]);

const etlConfigComponents = new Map<string, Component>();

/** 注册扩展包。重复调用时以最后一次为准，便于 HMR/外部构建覆盖。 */
export function registerUiExtensions(extensions: DataYUiExtension[]): void {
  registeredExtensions.value = extensions.filter(Boolean);
  etlConfigComponents.clear();
  registeredExtensions.value.forEach(extension => {
    Object.entries(extension.etlConfigComponents ?? {}).forEach(([code, component]) => {
      etlConfigComponents.set(code, component);
    });
    extension.setup?.();
  });
  // 便于外部构建/自动化测试检查扩展是否真正注册。
  if (typeof window !== 'undefined') {
    (window as Window & { __DATAY_UI_EXTENSIONS__?: unknown }).__DATAY_UI_EXTENSIONS__ = registeredExtensions.value;
  }
}

export function listUiExtensions(): DataYUiExtension[] {
  return registeredExtensions.value;
}

/** 获取外部/第三方扩展注册的 ETL 配置面板。 */
export function getEtlConfigComponent(code: string): Component | undefined {
  return etlConfigComponents.get(code);
}

/** 汇总注册到账号下拉菜单的扩展入口。 */
export function listExtensionAccountMenuItems(): MenuItemContribution[] {
  return registeredExtensions.value
    .flatMap(extension => extension.accountMenuItems ?? [])
    .slice()
    .sort((left, right) => (left.order ?? 1000) - (right.order ?? 1000));
}

/** 汇总所有扩展菜单并按 order 排序。 */
export function listExtensionMenus(): MenuContribution[] {
  return registeredExtensions.value
    .flatMap(extension => extension.menus ?? [])
    .slice()
    .sort((left, right) => (left.order ?? 1000) - (right.order ?? 1000));
}

/**
 * 把扩展路由挂到现有 router。扩展路由建议统一使用独立前缀，避免与平台路径冲突。
 */
export function installExtensionRoutes(router: Router, extensions: DataYUiExtension[]): void {
  const installedNames = new Set<string>();
  extensions.forEach(extension => {
    extension.routes?.forEach(route => {
      if (route.name && installedNames.has(String(route.name))) {
        return;
      }
      router.addRoute(route);
      if (route.name) {
        installedNames.add(String(route.name));
      }
    });
  });
}
