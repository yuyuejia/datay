# 使用指南

本指南按**功能模块**介绍 DataY 平台的使用方法。建议先按顺序通读一遍，再按需查阅。

## 功能模块总览

| 模块 | 你能用它做什么 | 指南 |
| --- | --- | --- |
| 数据源管理 | 注册数据源、测试连接、浏览 schema / table / column 元数据 | [数据源管理](guide/datasource.md) |
| 数据集成与同步 | 拖拽 ETL 画布或可视化选表，把源数据同步进数仓 | [数据集成与同步](guide/integration.md) |
| 任务设计与开发 | 定义并编排 ETL、SQL、Shell、DAG 等任务 | [任务设计与开发](guide/development.md) |
| 任务调度与实例 | Cron 调度、依赖调度、上线 / 下线、实例监控 | [任务调度与实例](guide/scheduler.md) |
| 告警中心 | 任务失败 / 超时告警、站内信 / 邮件 / Webhook 通知、事件处理 | [告警中心](guide/alert-center.md) |
| 维度建模 | 定义维度 / 事实表与关联关系，构建星型模型 | [维度建模](guide/modeling.md) |
| 指标管理 | 定义原子指标、衍生指标，统一业务口径 | [指标管理](guide/metric.md) |
| 智能问数 | 用自然语言直接取数，无需编写 SQL | [智能问数](guide/askdata.md) |
| 分析看板 | 用数据集、图表、筛选器搭建标准报表与大屏 | [分析看板](guide/analysis-dashboard.md) |
| 数据服务 | 把表 / SQL / 数据集 / 已有 API 发布成带鉴权的 HTTP 接口 | [数据服务](guide/data-service.md) |
| MCP Harness | 让 AI Agent 通过 MCP 管理平台对象、调用数据服务与指标问数 | [MCP Harness](guide/mcp-harness.md) |
| 数据权限 | 按角色限制维度成员范围和数据集行级范围 | [数据权限](guide/data-permission.md) |

## 典型操作流程

```
① 注册数据源 ─▶ ② 数据集成 / 同步 ─▶ ③ 维度建模 ─▶ ④ 指标管理 ─▶ ⑤ 数据应用
   datasource       integration        modeling       metric          askdata / dashboard / data-service
```

1. **数据源管理**：先把源库、目标库都注册进来，并测试连通。
2. **数据集成与同步**：选择数据源，编排任务把数据同步进数仓物理表。
3. **维度建模**：在数仓之上定义维度与事实模型，赋予业务语义。
4. **指标管理**：基于事实表定义指标口径，供报表与问数统一使用。
5. **数据应用**：用智能问数或公共指标查询面板取数，用分析看板做报表 / 大屏，或发布数据服务供第三方调用。
6. **自动化接入**：通过 MCP Harness 让 AI Agent 操作平台对象与指标问数。

> 数据权限是横切能力：完成指标和数据集配置后，可在 **右上角用户菜单 → 数据权限** 中按角色限制可见范围。详见 [数据权限](guide/data-permission.md)。

## 相关章节

- [快速开始](quickstart/README.md)：平台部署与首次登录
- [场景案例](cases/README.md)：完整链路的实战教程
- [ETL 组件介绍](components/README.md)：画布节点的配置参数
- [DataY Harness 完整工具清单](https://github.com/yuyuejia/datay/blob/main/datay-web/docs/datay-mcp-harness.md)：MCP 工具、参数与安全模型
