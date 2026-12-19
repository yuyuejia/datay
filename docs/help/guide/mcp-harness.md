# MCP Harness（让 AI Agent 直接操作平台）

DataY 提供 MCP（Model Context Protocol）端点 `/mcp/datay`，把平台对象管理和指标问数能力暴露给
Claude Desktop、Cursor、DSH 等 AI 客户端。Agent 可以按顺序完成：

```
建数据源 → 浏览表结构 → 建 ETL 任务并试跑 → 上线调度 → 建模型并物化 → 发布数据服务 → 一句话问指标
```

## 准备访问令牌

1. 进入 **右上角用户菜单 → 个人设置 → 访问令牌**。
2. 点击「新增访问令牌」，为不同客户端或场景分别创建。
3. 复制明文令牌（形如 `mcp_<userId>_<random>`，只展示一次）。

令牌可以单独停用、重新生成或删除；调用时使用令牌所属用户和默认租户，多租户可通过请求头切换。

## 客户端配置

### Claude Desktop / Cursor

```json
{
  "mcpServers": {
    "datay": {
      "type": "http",
      "url": "http://localhost:8080/mcp/datay",
      "headers": {
        "Authorization": "Bearer mcp_1_xxxxxxxxxxxx"
      }
    }
  }
}
```

### DSH

```json
{
  "mcpServers": {
    "datay": {
      "url": "http://localhost:8080/mcp/datay",
      "headers": { "Authorization": "Bearer mcp_1_xxxxxxxxxxxx" }
    }
  }
}
```

多租户场景可附加 `"X-Tenant-Code": "t3"` 或 `"X-Tenant-Id": "3"`；指定的租户必须属于令牌对应用户，否则调用会被拒绝。

## 工具分组

| 分组 | 能力 | 写操作 |
| --- | --- | --- |
| `datasource_*` | 数据源增删改查、测试连接、schema / table / column 浏览、SQL 查询、默认数仓 | 增删改、SQL、设置默认数仓为写 |
| `dataapi_*` | 数据服务列表、详情、取数、代理调用 API 来源 | 仅 `dataapi_call` 为写 |
| `etl_task_*` | 批量 / 实时任务目录、列表、详情、创建、更新、删除、立即执行、上线 / 下线、试跑、实例、执行计划预览 | 创建 / 更新 / 删除 / 执行 / 上线 / 下线为写 |
| `data_model_*` | 模型目录、模型与字段、维度取值、物化检查 / DDL / 选项 / 执行 | 增删改、保存字段、物化为写 |
| `analysis_dataset_*` | 分析数据集增删改查 | 增删改为写 |
| `metric_*` | 指标与指标目录增删改查、SQL 预览 | 增删改为写 |
| 指标问数 | `metric_query_guide`、`list_metrics`、`describe_metrics`、`sample_dimension_values`、`query_metric_data`、`retrieve_metric_context` | 只读 |
| 元工具 | `datay_harness_catalog` 一次列出全部工具、写标记与所需权限 | 只读 |

工具名以 `对象_动作` 命名，参数与结果均以 JSON 传递。完整工具清单和参数说明见
[DataY Harness 文档](https://github.com/yuyuejia/datay/blob/main/datay-web/docs/datay-mcp-harness.md)。

## 典型用法

在客户端中直接描述目标，例如：

> 把本地 MySQL 订单库接进来，建一个每天 2 点同步到 DuckLake 的 ETL 任务，先试跑看看数据，没问题再上线。

Agent 通常会依次调用 `datasource_create`、`datasource_tables`、`etl_task_create`、`etl_task_debug`、
`etl_task_online` 等工具；每一步都真实经过平台校验与权限控制。

### 通过 MCP 调用数据服务

```text
dataapi_list      {search:"store"}                  # 找到服务编码
dataapi_describe  {code:"store_sales"}              # 查看必需参数
dataapi_query     {code:"store_sales", params:{store_name:"北京朝阳大悦城店", pageNum:1, pageSize:5}}
```

`dataapi_query` 用于 TABLE / SQL / DATASET 来源，属于只读取数；API 来源必须使用 `dataapi_call`，
因为它会请求上游，可能产生外部副作用。

### 通过 MCP 问指标

```text
metric_query_guide     {question:"最近一周北京的销售额"}
list_metrics           {}
describe_metrics       {codes:["qs_sales_amount"]}
query_metric_data      {metricCodes:["qs_sales_amount"], dimensions:[], timeRange:{start:"2025-01-01", end:"2025-01-31"}}
```

指标问数工具与页面上的智能问数共用同一套查询实现和数据权限，不会绕过指标口径。

## 安全模型

1. 传输层校验 Bearer 令牌，缺失或非法直接返回 `401`。
2. 由令牌解析用户，并校验租户归属；领域服务与租户过滤器自动生效，跨租户数据不可见。
3. 以令牌用户身份执行，数据权限与页面行为一致。
4. 写工具受 `datay.mcp.harness.allow-mutating-tools` 开关控制，并校验工具声明的权限（如设置默认数仓需要管理员）。
5. 返回结果统一裁剪：数据源不返回密码，数据服务列表不返回 SQL 文本与上游凭据，任务列表不返回完整设计图。

### 只读部署

将 Harness 写开关关闭：

```yaml
datay:
  mcp:
    harness:
      allow-mutating-tools: false
```

或使用启动参数 / 环境变量：

```bash
--DATAY_MCP_HARNESS_ALLOW_MUTATING_TOOLS=false
```

关闭后所有写工具会返回明确错误，只保留查询、元数据浏览、任务试跑、指标问数，以及 TABLE / SQL / DATASET
来源的数据服务取数。

## 常见问题

- **连接返回 401**：检查令牌是否被停用或删除、请求头是否为 `Authorization: Bearer <token>`。
- **看不到某个租户的对象**：确认令牌对应用户属于该租户，并正确设置 `X-Tenant-Code` / `X-Tenant-Id`。
- **写操作被拒绝**：检查 `datay.mcp.harness.allow-mutating-tools` 是否为 `false`，以及用户是否具备对应角色权限。
- **数据服务返回 404**：确认服务是「启用」状态，并检查令牌用户所属租户。
