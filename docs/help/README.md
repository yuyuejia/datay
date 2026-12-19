# DataY 帮助中心

> DataY 是一套**轻量数据平台**：一个 JAR、内嵌 DuckDB，在 **2 核 4G** 的机器上就能跑通
> **数据集成 → 数据建模 → 数据开发 → 任务调度 → 数据应用** 的完整链路。

本帮助中心集中了 DataY Core（数据集成引擎）与 DataY Web（可视化数据平台）的文档，
你可以用顶部搜索框按关键字检索，或从左侧目录逐级浏览。

---

## 文档目录

| 章节 | 内容 | 入口 |
| --- | --- | --- |
| **产品介绍** | DataY 整体介绍，涵盖轻量数据平台与 DataY Core 引擎 | [开始阅读](introduction/README.md) |
| **快速开始** | 环境要求、一键部署、应用市场初始化数据应用、首次登录 | [开始阅读](quickstart/README.md) |
| **使用指南** | 各功能模块的使用介绍：数据源、集成、开发、调度、告警、建模、指标、看板、问数、数据服务、MCP、数据权限 | [开始阅读](guide/README.md) |
| **场景案例** | 端到端实战、批量同步、CDC 实时同步、文件 / HTTP / 飞书接入 | [开始阅读](cases/README.md) |
| **集成模板市场** | 常用数据集成模板下载，导入后快速使用 | [浏览模板](../templates.html ':ignore :target=_self') |
| **ETL 组件介绍** | 输入 / 处理 / 输出 / 其他组件的配置说明 | [开始阅读](components/README.md) |

---

## 按能力找文档

| 能力 | 你会用到的 | 入口 |
| --- | --- | --- |
| 数据集成 | 数据源接入、ETL 组件、全量 / 增量 / CDC 同步 | [使用指南](guide/integration.md) · [ETL 组件](components/README.md) |
| 数据建模 | 维度建模、事实表关联、指标管理 | [维度建模](guide/modeling.md) · [指标管理](guide/metric.md) |
| 数据开发 | 拖拽画布、SQL / Shell / DAG 任务 | [任务设计与开发](guide/development.md) |
| 任务调度 | Cron 调度、依赖调度、master/worker 分离 | [任务调度与实例](guide/scheduler.md) |
| 运维告警 | 任务失败 / 超时告警、通知渠道、告警事件闭环 | [告警中心](guide/alert-center.md) |
| 数据应用 | 分析看板、智能问数、指标查询面板 | [分析看板](guide/analysis-dashboard.md) · [智能问数](guide/askdata.md) · [指标管理](guide/metric.md) |
| 数据服务 | 表 / SQL / 数据集 / 已有 API 发布成 HTTP 接口 | [数据服务](guide/data-service.md) |
| AI Agent 接入 | MCP Harness 管理平台对象、调用数据服务、指标问数 | [MCP Harness](guide/mcp-harness.md) |
| 数据权限 | 角色维度成员范围、数据集行级过滤、管理员例外 | [数据权限](guide/data-permission.md) |

---

## 快速入口

- 想马上跑起来：[快速开始](quickstart/README.md)
- 想下载常用模板：[集成模板市场](../templates.html ':ignore :target=_self')
- 想跟着做一遍：[电商指标问数闭环](cases/ecommerce.md)
- 想了解设计：[产品介绍](introduction/README.md)

---

## 获取帮助

有问题或建议，请通过项目 Issue 反馈，也欢迎加微信交流。

| 作者微信 | 技术交流群 |
| :---: | :---: |
| <img src="images/weixin.png" width="180" alt="DataY 作者微信" /> | <img src="https://datay.yuyuejia.com.cn/download/DataY%E6%8A%80%E6%9C%AF%E4%BA%A4%E6%B5%81%E7%BE%A4.png" width="180" alt="DataY 技术交流群" /> |
