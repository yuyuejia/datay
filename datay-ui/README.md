# datay-ui

DataY 前端与扩展内核。

## 职责

- Vue 3 应用、页面、样式和静态资源。
- 构建产物输出到 `target/classes/static/`，打成 `datay-ui-<version>.jar`。
- `datay-web` 只依赖该 JAR 提供静态资源，不再直接构建前端。
- 暴露 `createDataYApp`、`DataYUiExtension`、`registerUiExtensions` 等扩展契约。

## 开发

```bash
cd datay-ui
npm install
npm run start
```

Vite 监听 `9000`，`/api` 代理到 `8080` 后端。

## 构建

```bash
mvn -pl datay-ui -DskipTests package
```

构建会执行 `npm install` 和 `npm run webapp:build`。

## 扩展机制

默认构建通过 `@enterprise-extension` 别名注入空扩展；外部构建把该别名覆盖为扩展文件：

```ts
import type { DataYUiExtension } from '@datay/ui';

export const enterpriseExtension: DataYUiExtension = {
  id: 'datay.enterprise',
  version: '1.3.0.1',
  menus: [{ id: 'ext', label: '扩展示例', route: '/ext/example', feature: 'example.feature' }],
  routes: [
    {
      path: '/ent/governance',
      name: 'EnterpriseGovernance',
      component: EnterpriseGovernance,
      // 扩展路由通过 meta.tab 自动生成页签，无需修改平台 TAB_DEFINITIONS
      meta: { tab: { title: '扩展示例', path: '/ext/example', closable: true } },
    },
  ],
};
```

扩展只新增菜单、路由和页面，不修改平台页面源码；导航栏通过 `extension-nav-menu` 渲染扩展菜单。

## 说明

`package.json` 目前仍是 `private`，当前 MVP 通过源码构建期组合；后续可发布 `@datay/ui` npm 包，下游改为依赖固定版本。
