# DataY Web - 基于 DataY Core 的数据平台

## 项目简介

DataY Web 是基于 [DataY Core](../datay-core/README.md) 数据集成引擎构建的数据平台产品，提供可视化的**任务设计**和**任务调度**能力。

- **任务设计**: 通过拖拽画布可视化编排 ETL 数据流，支持数据同步任务的可视化配置，同时提供 SQL、Shell、DAG 等多类型任务定义
- **任务调度**: 基于 Quartz 提供 Cron 定时调度、任务依赖调度、手动触发执行，并对任务实例进行全生命周期监控
- **底层引擎**: 直接嵌入 DataY Core 执行引擎，复用其 DuckDB 引擎、丰富的 ETL 组件以及高性能的数据处理能力

## 核心特性

- **可视化任务设计**: 基于 Vue Flow 的拖拽式 ETL 任务画布，节点连线编排数据流，双击节点即可配置组件参数
- **丰富的组件库**: 集成 DataY Core 的输入、处理、输出、路由组件，支持 MySQL Binlog CDC、DuckDB SQL 处理、Doris 流式加载等
- **多类型任务**: 支持 ETL、SQL、Shell、DAG 工作流、Demo 等多种任务类型
- **DAG 工作流编排**: 支持任务间依赖关系，执行时自动拓扑排序，按序调度子任务
- **定时调度**: Quartz Cron 表达式定时调度，支持任务上线/下线动态管理调度
- **依赖调度**: 配置任务依赖后，父任务成功后自动触发子任务，依赖未满足时任务自动进入等待状态并轮询恢复
- **数据同步**: 可视化选择同步表，自动完成目标表建表(DDL 转换)，支持全量/增量同步
- **任务实例监控**: 实例状态、执行节点、开始/结束时间、执行消息全流程跟踪，支持运行中任务终止
- **多数据源管理**: 统一管理数据源连接，支持连接测试与 schema/table/column 元数据浏览
- **调度解耦部署**: 调度 master 与执行 worker 可独立部署，也可合并部署，基于 Redis 队列进行分布式任务分发与 Leader 选举
- **AI SQL 助手**: 在数据查询页用自然语言生成 SQL，支持工具注册（function calling）与 Agent 循环，自动查询库表元数据并校验 SQL

## 系统架构

- **前端**: Vue 3 + Vite + TypeScript + Element Plus + Vue Flow
- **后端**: Spring Boot 3.4 + Java 17 + Spring Security(JWT) + JPA/Hibernate
- **调度引擎**: Quartz
- **数据处理引擎**: DataY Core（内置 DuckDB）
- **数据库**: 开发环境默认 H2，生产环境可配置 MySQL（参见 `src/main/docker/`）
- **项目管理**: 基于 JHipster 8.11.0 生成，模块间通过 Maven 管理

## 代码构建

### 环境要求

- Java 17+
- Maven 3.6+
- Node 22+（前端构建）

### 构建项目

DataY Web 依赖 datay-core，需先安装到本地仓库：

```bash
# 在项目根目录执行，先构建 datay-core
mvn -pl datay-core clean install -DskipTests
# 构建 datay-web
mvn -pl datay-web clean package
```

### 开发模式

后端与前端分别启动（两个终端）：

```bash
./mvnw
./npmw start
```

后端运行在 `http://localhost:8080`，前端 Vite 开发服务器运行在 `http://localhost:9000`（已代理到后端），修改代码浏览器自动刷新。

### 生产构建

```bash
./mvnw -Pprod clean verify
java -jar target/*.jar
```

访问 `http://localhost:8080`。

## 快速开始

开发模式默认账号：`admin / admin`

1. **配置数据源**: 进入「数据源」页面，添加源/目标数据源并测试连接
2. **设计任务**: 进入「ETL 任务」页面新建任务，从组件面板拖拽节点、连线编排数据流，双击节点配置参数
3. **配置调度**: 点击画布上方「调度」按钮，通过 Cron 表达式选择器设置定时规则并保存任务
4. **上线任务**: 任务列表点击「上线」，任务即加入调度
5. **查看实例**: 进入「任务实例」页面查看任务运行状态与执行信息

## 功能模块

| 模块 | 说明 |
| --- | --- |
| 数据源 | 数据源连接管理、连接测试、schema/table/column 元数据浏览 |
| ETL 任务 | 拖拽画布可视化设计 ETL 数据流，支持 Cron 调度配置、上线/下线 |
| 数据同步 | 可视化选表完成库表同步，自动建表，支持全量/增量同步 |
| 任务定义 | 定义 SQL、Shell、DAG 工作流等类型任务 |
| 任务实例 | 任务运行实例监控，支持实例停止 |
| 任务依赖 | 上线时配置上游依赖任务与有效时间窗口，实现依赖调度 |
| AI SQL 助手 | 数据查询页内置，自然语言转 SQL，支持工具注册与多轮 Agent 循环 |

## 任务设计

### ETL 可视化设计

- 从组件面板拖拽组件节点到画布，通过连线编排数据流
- 双击节点打开配置弹窗，配置组件参数
- 通过 Cron 表达式选择器配置调度规则
- 保存后自动生成 DataY Core 可执行的任务 JSON（units + connections），由 DataY Core 引擎执行

支持的 ETL 组件（继承自 DataY Core，详见 [datay-core 组件文档](../datay-core/docs/component/)）：

- **输入组件**: `StreamJdbcInput`、`DorisArrowFlightInput`、`JdbcInput`、`MySQLBinlogInput`、`RedisInput`
- **处理组件**: `DuckDBSql`、`StreamSqlUnit`、`JavaScriptComponent`、`JsScriptComponent`、`EvaluateJsonPath`
- **输出组件**: `SqlSink`、`StreamJdbcOutput`、`DuckDBWrite`、`DuckLakeWrite`、`DorisStreamLoad`、`RedisOutput`、`ModelWrite`
- **其他组件**: `GenerateFlowFile`、`LogFlowFile`

### 任务类型

| 类型 | 说明 |
| --- | --- |
| ETL | 基于 DataY Core 引擎的数据集成任务 |
| SQL | 执行 SQL 脚本任务 |
| Shell | 执行 Shell 脚本任务 |
| DAG | DAG 工作流编排任务，按依赖关系拓扑排序执行 |
| DEMO | 演示任务 |

## 任务调度

- **Cron 定时调度**: 基于 Quartz，任务上线后自动注册调度，支持动态上下线
- **依赖调度**: 通过任务依赖(JobDepend)配置父子关系，父任务成功后触发子任务；依赖未满足时实例进入 WAITING 状态，由 WaitingJobQuartzTask 定时轮询恢复
- **上线依赖配置**: ETL / SQL / Shell / DAG 任务上线时可直接添加上游依赖任务，并为每个依赖设置有效时间窗口（分钟）
- **手动触发**: 支持任务立即执行一次（RUN）

### 调度部署模式

调度系统由 **master（调度）** 与 **worker（执行）** 两类角色组成，通过 `development.mode` 配置项声明当前进程承担的角色：

| 配置 | 说明 | 调度能力 | 执行能力 | 依赖 Redis |
| --- | --- | --- | --- | --- |
| `standalone` | 单机部署，调度与执行合一（默认） | 有 | 有 | 否 |
| `master` | master 独立部署，只负责调度，不执行任务 | 有 | 无 | 是 |
| `worker` | worker 独立部署，只负责执行任务，不参与调度 | 无 | 有 | 是 |
| `master,worker` | 同一个服务同时具备调度与执行能力 | 有 | 有 | 是 |
| `standalone,worker` | 按单机配置运行，同时额外承担 worker 职能 | 有 | 有 | 是 |

`standalone` 表达的是「单机部署」这一形态，可以和 master / worker 角色组合书写；
只写 `standalone` 时进程内事件不走 Redis，一旦带上 `master` / `worker` 就改用 Redis 事件通道。
多个角色用逗号分隔，分隔符同时支持分号与空格，大小写不敏感。

角色职责划分：

- **master**：初始化 Quartz 调度、维护任务上线/下线、接收 worker 上报的任务状态并落库，通过 Redis 队列下发待执行任务
- **worker**：从 Redis 队列消费待执行任务并执行，上报执行状态与日志，不初始化 Quartz 调度
- 多 master 部署时通过 Redis 分布式锁进行 Leader 选举，只有 Leader 负责调度，保证调度一致性
- **日志查看**：master / worker 分离部署时，日志文件只存在实际执行任务的 worker 上。master 根据任务实例的 `exec_node`
  把日志请求转发到对应 worker，因此 worker 地址与端口需对 master 可达，并保持 master / worker 的 JWT 签名密钥一致。

启动方式：部署角色统一由 `development.mode` 表达，**不需要额外的 Spring profile**：

```bash
# 单机部署（默认，无需 Redis）
java -jar target/*.jar --spring.profiles.active=prod

# master 独立部署（仅调度，可多副本由 Leader 选举保证唯一性）
java -jar target/*.jar --spring.profiles.active=prod --development.mode=master

# worker 独立部署（仅执行，可水平扩展提升吞吐）
java -jar target/*.jar --spring.profiles.active=prod --development.mode=worker

# 同一个服务同时具备 master 与 worker 职能
java -jar target/*.jar --spring.profiles.active=prod --development.mode=master,worker
```

带 `master` / `worker` 角色的部署需要配置 Redis：

```yaml
spring:
  data:
    redis:
      host: 127.0.0.1
      port: 6379
      password: ''
      database: 0
```

也可以通过环境变量配置：`SPRING_DATA_REDIS_HOST` / `SPRING_DATA_REDIS_PORT` / `SPRING_DATA_REDIS_PASSWORD`，
以及部署角色 `DEVELOPMENT_MODE`（如 `DEVELOPMENT_MODE=master,worker`）。

master / worker 分离部署的容器编排参考示例见 [`src/main/docker/scheduler-cluster.yml`](src/main/docker/scheduler-cluster.yml)：

```bash
# 启动 master 与 worker
docker compose -f src/main/docker/scheduler-cluster.yml up -d
# worker 横向扩展
docker compose -f src/main/docker/scheduler-cluster.yml up -d --scale worker=3
```

## ETL 任务状态管理

ETL 中的有状态组件会把运行状态持久化，任务下次启动时读取恢复，避免重复同步：

- `StreamJdbcInput` / `JdbcInput`：保存增量列水位（`<组件id>.lastIncrValue.<表>`）
- `MySQLBinlogInput`：保存 binlog 文件与位点（`<组件id>.binlogFile`、`<组件id>.binlogPosition`）
- `PostgresCDCInput`：保存 WAL LSN（`<组件id>.binlogPosition`）
- `OracleCDCInput`：保存已提交 SCN（`<组件id>.binlogPosition`）

状态以 `jobCode`（即 `ETLTask.jobId`）为维度存储，支持在「ETL 任务列表 → 状态」中查询、修改、删除。

### 存储后端

状态存储配置位于 `dp_service_config` 的 `status-storage` 分组，可在状态管理弹窗的「状态存储配置」中设置：

| 配置 | 说明 | 默认值 |
| --- | --- | --- |
| `type` | `local` 或 `minio` | `local` |
| `local.base-path` | 本地状态目录（单机部署） | `./log` |
| `minio.endpoint` / `minio.access-key` / `minio.secret-key` | MinIO 连接信息 | 空 |
| `minio.bucket-name` | MinIO 桶名 | `datay-status` |

- **单机部署（standalone）**：使用 `local`，状态写入本地 `./log/status_<jobCode>.json`。
- **master/worker 分离部署**：建议使用 `minio`。master 在投递任务时解析当前租户的 `status-storage` 配置，并随任务事件下发到 worker；worker 执行时直接使用该配置，不再依赖 worker 本地的 `dp_service_config`。因此 worker 可以使用独立数据库，只需保证 master 能读到配置，并且 master/worker 访问同一个 MinIO。
- **配置生效时机**：配置修改后只影响之后新投递的任务实例；排队中或运行中的实例继续使用投递时的配置。
- **配置读取缓存**：状态存储配置在进程内缓存，默认 1 天；本节点修改配置会立即失效。多 master 部署时，其他节点最迟在缓存 TTL 后感知。可通过 `datay.status-storage.config-cache-ttl-seconds`（或环境变量 `DATAY_STATUS_STORAGE_CONFIG_CACHE_TTL_SECONDS`）调整，设为 `0` 可关闭缓存。

> 注意：分离部署时若仍使用 `local`，状态只落在各 worker 本地磁盘，master 无法读取，也无法跨节点恢复增量。事件下发了 `minio` 配置但 MinIO 初始化失败时，任务会直接失败，不会静默回退到 `local`。

## AI SQL 助手

数据查询页提供 AI 助手入口，用户用自然语言描述需求，助手自动生成可直接执行的 SQL。

### 工作方式：工具注册 + Agent 循环

助手不是「一次性提问」，而是走标准的 **function calling loop**：

1. 把用户需求与**已注册工具清单**一起下发给模型；
2. 模型判断信息不足时，会请求调用工具，例如先查有哪些表、哪些字段；
3. 平台在本进程真实执行工具（连到目标数据源查元数据 / 校验 SQL），把结果回填给模型；
4. 模型基于真实结果继续推理，**循环重复上述过程**，直到不再请求工具、直接给出最终 SQL；
5. 若循环次数达到 `max-tool-rounds` 上限仍未收敛，则关闭工具并追加收敛指令，**强制模型输出最终 SQL**。

好处是生成的 SQL 表名、字段名全部来自真实元数据，避免模型凭空编造；同时按需查询 schema，比一次性把整库结构塞进提示词更省 token。

### 内置工具

| 工具名 | 说明 | 属性 |
| --- | --- | --- |
| `list_database_objects` | 按 `schemas` → `tables` → `columns` 逐级查询数据库结构元数据 | 只读 |
| `validate_sql` | 用数据库真实解析器预校验 SQL，失败返回报错信息供模型自修 | 只读 |
| `preview_sql_result` | 小样本试跑 SELECT（外层强制 LIMIT），确认查询口径 | 只读 |

工具默认只读，具备副作用的写工具需要显式开启 `allow-mutating-tools` 才会暴露给模型。

### 扩展新工具

实现 `com.data.datafusion.ai.tool.AiTool` 接口，打上 `@Component` 即可，注册中心会自动收集，无需改动任何中心化代码：

```java
@Component
public class MyTool implements AiTool {
    @Override public String name() { return "my_tool"; }
    @Override public String description() { return "工具用途说明，供模型判断何时调用"; }
    @Override public Map<String, Object> parametersSchema() { /* JSON Schema */ }
    @Override public Object execute(Map<String, Object> args, AiToolContext ctx) { /* ... */ }
}
```

### 配置

```yaml
datay:
  ai:
    enabled: true
    base-url: https://api.deepseek.com/v1   # 兼容 OpenAI Chat Completions 协议
    api-key: sk-xxxx
    model: deepseek-chat
    max-tool-rounds: 6            # Agent 循环最大轮次
    max-tool-calls-per-round: 8   # 单轮工具调用上限
    allow-mutating-tools: false   # 是否允许写工具
```

也支持环境变量覆盖：`DATAY_AI_BASE_URL` / `DATAY_AI_API_KEY` / `DATAY_AI_MODEL`。
未配置 `api-key` 时助手自动降级为不可用，不影响原有查询功能。

OpenAI / DeepSeek / 通义千问 / Ollama 等只要兼容该协议，替换 `base-url` 与 `model` 即可接入。

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/ai/sql/status` | 查询助手可用状态与已注册工具数 |
| GET | `/api/ai/sql/tools` | 列出已注册的工具定义 |
| POST | `/api/ai/sql/generate` | 传入自然语言需求，返回最终 SQL、说明及工具调用轨迹 |

## 支持的数据源

- **关系型数据库**: MySQL, Oracle, PostgreSQL, SQL Server, MariaDB, 人大金仓 KingbaseES, Vertica, Apache Hive
- **时序数据库**: TDengine（WebSocket / REST / 原生）, Apache IoTDB（表模型 / 树模型）
- **分析数据库**: DuckDB, Doris, ClickHouse, GreenPlum, Vertica, Apache Hive
- **文件系统**: 本地文件、MinIO 对象存储
- **CDC**: MySQL Binlog, PostgreSQL 逻辑复制, Oracle LogMiner, MongoDB Change Streams

## 监控与日志

- 任务实例状态全程跟踪：APPENDING / RUNNING / WAITING / SUCCESSFUL / FAILED / TIMEOUT / INTERRUPTED
- 记录执行节点（`IP:端口`）、开始/结束时间、执行消息
- Spring Boot Actuator 管理端点：`/management/*`（健康检查、指标、日志）
- 详细的后端执行日志

## 测试

```bash
# 后端测试
./mvnw verify

# 前端单元测试 (Vitest)
./npmw test

# 代码质量
npm run lint
```

## 开源协议

`datay-web`（含 Spring Boot 后端与 Vue 前端）采用 [Apache License 2.0](../LICENSE)，与仓库根目录一致，无独立授权范围。`package.json` 中的 `private: true` 仅表示不发布到公共 npm registry；`license` 字段已同步为 `Apache-2.0`。JHipster 脚手架默认生成的 `UNLICENSED` 不代表本项目授权。第三方依赖遵循各自许可证。

## 联系方式

产品不断完善中，如有问题或建议，请通过项目 Issue 反馈，我们会尽快回复您。支持个性化需求，可以加微信联系我们。

| 作者微信 | 技术交流群 |
| :---: | :---: |
| <img src="../datay-core/docs/images/datay.jpg" width="180" alt="DataY 作者微信"> | <img src="https://datay.yuyuejia.com.cn/download/DataY%E6%8A%80%E6%9C%AF%E4%BA%A4%E6%B5%81%E7%BE%A4.png" width="180" alt="DataY 技术交流群"> |
