import type { Component } from 'vue';
import type { RouteRecordRaw } from 'vue-router';
import type { DbType } from '../entities/data-source/db-types';

/** 单个菜单项。children 为空时按普通链接渲染。 */
export interface MenuItemContribution {
  id: string;
  label: string;
  route?: string;
  order?: number;
  feature?: string;
  authorities?: string[];
  /** 图标名，账号菜单等按图标渲染的入口使用。 */
  icon?: string;
}

/** 顶级菜单。可带下拉子项。 */
export interface MenuContribution extends MenuItemContribution {
  children?: MenuItemContribution[];
}

/**
 * DataY 前端扩展包契约。
 *
 * <p>默认构建只注册内置扩展；外部构建通过 `@enterprise-extension` 别名注入外部扩展。
 * 扩展只新增菜单、路由和页面，不修改平台页面源码。</p>
 */
export interface DataYUiExtension {
  id: string;
  version: string;
  menus?: MenuContribution[];
  /** 注册到账号下拉菜单的入口，例如“用户管理”下的租户管理。 */
  accountMenuItems?: MenuItemContribution[];
  routes?: RouteRecordRaw[];
  /** ETL 设计器自定义配置面板，key 为组件 code。 */
  etlConfigComponents?: Record<string, Component>;
  /** 扩展数据源类型，构建时合并到平台数据源类型列表。 */
  dataSourceTypes?: DbType[];
  setup?: () => void;
}
