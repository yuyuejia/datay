# datay-platform

DataY Web 平台内核库。包含 domain/repository/service/web/security/mcp/ai/config 等可复用代码，
不包含 `main()`、不执行 Spring Boot repackage、不包含前端构建。

## 与 datay-web 的关系

- `datay-platform`：可被外部模块依赖的平台库。
- `datay-web`：薄启动器，依赖 `datay-platform`，保留原 artifactId、JAR 名和启动方式。
- `datay-core`：数据集成引擎，平台库通过它使用 ETL/数据源能力。
- 扩展契约：`com.data.datafusion.extension`（`Edition`、`DataYModule`、`FeatureGate`、`RequiresFeature`），已合并到本模块。

## 扩展契约

| 类型 | 用途 |
| --- | --- |
| `Edition` | 运行版本标识 |
| `DataYModule` | 扩展功能模块描述：id、版本、特性码、权限点、装配顺序 |
| `RequiresFeature` | 服务端特性校验注解 |
| `FeatureGate` | 特性开关接口，默认只放行 `community.*` |

扩展模块实现 `DataYModule`，通过 Spring 自动配置注册为 Bean；平台 `ModuleRegistry` 会自动汇总，
并暴露 `/api/modules` 与 `/api/features`。

新增契约方法必须提供默认实现；删除/修改公开方法需要新的 major 版本。

## 资源

Liquibase changelog、i18n、邮件模板、系统应用包、Dashboard schema 等共享资源位于本模块，
`datay-web` 与外部启动器通过 classpath 复用。
