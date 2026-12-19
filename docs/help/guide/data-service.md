# 数据服务（API 服务）

数据服务（页面上也叫 **API 服务**）把「数据源的表」「自定义 SQL」「分析数据集」或「已有 API」发布成统一的 HTTP 接口，
第三方系统只需携带访问令牌即可取数，不必直接连接数据库。

导航：**数据应用 → API 服务**。

## 快速上手

1. 点击「新建数据服务」。
2. 填写 **服务名称** 与 **服务编码**（编码会出现在调用地址 `/open-api/data/{code}` 中，需唯一）。
3. 选择 **数据来源**，按来源补全配置。
4. 点击「接口调试」，确认参数、返回行数与分页结果符合预期。
5. 点击「保存」。只有状态为 **启用** 的服务才能被外部调用。


> 服务编码一旦被外部系统引用就不建议随意修改；调整服务配置时可以先停用，验证通过后再启用。

## 四种数据来源

| 来源 | 页面选项 | 适用场景 | 返回字段 | 分页 |
| --- | --- | --- | --- | --- |
| 数据源的表 | 数据源的表 | 发布一张物理表的只读查询 | 可选返回字段，留空返回全部字段 | `pageNum` / `pageSize`，默认 20，最大 1000 |
| 自定义 SQL | 自定义 SQL | 对单表/多表做只读查询、聚合与参数化过滤 | SQL 实际返回列 | `pageNum` / `pageSize`，默认 1000，最大 10000 |
| 分析数据集 | 分析数据集 | 复用已发布的 SQL 数据集或指标数据集口径 | 数据集返回列 | `pageNum` / `pageSize`，默认 1000，最大 10000 |
| 已存在的 API | 已存在的 API | 代理调用已有 HTTP 接口，统一鉴权与返回格式 | JSONPath 提取结果 | 不做服务端分页 |

### 数据源的表

- 选择数据源、Schema 与数据表后，可在「返回字段」中勾选需要返回的列；不勾选则返回全部字段。
- 调用时传入与字段同名的参数，会按该字段做等值过滤。例如传 `store_key=S001` 等价于 `WHERE store_key = 'S001'`。
- 过滤字段不受「返回字段」限制，仍可使用整表任意字段。
- `pageNum`、`pageSize` 为保留参数，不再作为字段过滤条件。

### 自定义 SQL

- 在「自定义 SQL」中编写只读查询；SQL 中用 `${参数名}` 声明调用参数。
- 调用时同名参数会作为 **预编译参数** 安全绑定，不是字符串拼接；未传的参数按 SQL `NULL` 处理。

```sql
SELECT *
FROM ads_daily_sales
WHERE ${storeKey} IS NULL OR store_key = ${storeKey}
ORDER BY stat_date_key, store_key
```

- 支持 `pageNum`（默认 1）与 `pageSize`（默认 1000，最大 10000）分页。服务会先查询总行数，再对 SQL 外层追加分页条件。
- 仅允许 SELECT / WITH 等只读语句；可执行 DDL / DML 的语句会被拦截。
- SQL 末尾的分号会被忽略，无需手动去除。

### 分析数据集

- 选择已启用的分析数据集，数据服务的取数逻辑与看板、指标查询共用同一套数据集实现。
- **SQL 数据集**：数据集 SQL 中声明的 `${param}` 参数调用时必须全部传入，缺参返回 `400`。
- **指标数据集**：按数据集保存的指标、维度与时间范围执行；可用 `start` / `end` 覆盖时间范围。
- 支持 `pageNum` / `pageSize` 分页；数据集来源会继承令牌所属用户的行级数据权限。

### 已存在的 API

- 支持从 cURL 命令导入请求地址、方法、请求头和请求体。
- 可配置请求地址、方法、超时（毫秒）、SSL 证书校验、请求头、请求体与 JSONPath 数据提取路径。
- 请求头 / 请求体 / 请求地址中可使用 `${参数名}` 占位符，调用时按同名参数替换。
- 可以配置「前置处理」先获取 Token：支持 **前置请求**（按 Token 路径提取）或 **处理脚本**，并可设置 Token 缓存秒数。
- 上游返回非 2xx、JSONPath 无匹配或响应不是合法 JSON（配置了提取路径时）都会返回明确错误。
- 接口调试会 **真实请求上游**；POST / PUT / PATCH / DELETE 可能产生数据变更，请确认目标环境后再执行。

## 接口调试

点击表单右上角「接口调试」：

1. 服务会自动识别 SQL 占位符、表字段或 API 占位符作为调试参数。
2. SQL 来源会自动补充 `pageNum`（1）与 `pageSize`（1000）两个默认参数，可按需修改。
3. 点击「发送调试请求」后，可查看 `code`、耗时、总条数、当前页/每页条数，以及「返回数据」「原始响应体」；
   API 来源还会展示「上游响应」与「前置处理」结果。

调试使用与服务执行相同的参数绑定和 SQL 校验逻辑，不会跳过只读检查。

## 鉴权与调用

### 创建访问令牌

在 **右上角用户菜单 → 个人设置 → 访问令牌** 中点击「新增访问令牌」。令牌明文只展示一次，请及时保存。

- 令牌形如 `mcp_<userId>_<random>`，可用于 MCP 客户端，也可用于调用本系统的数据服务。
- 支持为不同场景创建多个令牌，并可单独停用、重新生成或删除。
- 调用数据服务时，令牌所属用户及其租户决定可访问的服务和数据权限。

### 两种传递方式

```bash
# Header 鉴权
curl "http://localhost:8080/open-api/data/store_sales?store_name=北京朝阳大悦城店&pageNum=1&pageSize=5" \
  -H "Authorization: Bearer mcp_1_xxxxxxxxxxxx"

# Query 参数鉴权
curl "http://localhost:8080/open-api/data/store_sales?store_name=北京朝阳大悦城店&access_token=mcp_1_xxxxxxxxxxxx"
```

- 支持 `GET` 与 `POST`。`POST` 同时读取查询参数与 JSON 请求体，请求体中的同名参数优先。
- 请求参数也可放在 JSON 请求体中：

```bash
curl -X POST "http://localhost:8080/open-api/data/store_sales" \
  -H "Authorization: Bearer mcp_1_xxxxxxxxxxxx" \
  -H "Content-Type: application/json" \
  -d '{"store_name":"北京朝阳大悦城店","pageNum":1,"pageSize":5}'
```

### 返回结构

```json
{
  "code": 0,
  "message": "success",
  "data": [
    { "month_name": "2025-01", "store_name": "北京朝阳大悦城店", "sales_amount": 6186.6 }
  ],
  "columns": ["month_name", "store_name", "sales_amount"],
  "total": 4,
  "pageNum": 1,
  "pageSize": 5
}
```

| 字段 | 说明 |
| --- | --- |
| `code` | `0` 表示成功；失败时等于 HTTP 状态码 |
| `message` | 成功为 `success`，失败为错误原因 |
| `data` | 查询结果行数组；API 来源为 JSONPath 提取后的内容 |
| `columns` | 返回字段名列表 |
| `total` | 符合条件的总行数（表 / SQL 来源分页时为总数） |
| `pageNum` / `pageSize` | 实际生效的分页参数 |

失败时 HTTP 状态码与响应体 `code` 一致，例如 `400` 参数错误、`401` 令牌无效、`404` 服务不存在或已停用、`500` 执行失败。

## 调用说明、文档导出与统计

- 列表中的 **调用说明** 会展示请求方式、请求地址、鉴权方式、参数说明与 cURL 示例。
- 在「调用说明」中可 **下载 Markdown** 或 **下载 OpenAPI** 文档，直接提供给第三方。
- 列表中的 **统计** 记录每次调用：时间、调用人 / 客户端 IP、来源（对外 API / 接口调试）、方法、响应状态、耗时、返回行数与详情。
- 列表支持按名称 / 编码 / 表 / 描述搜索，并可按 API 服务目录归类。

## 通过 MCP 调用数据服务

DataY Harness 把数据服务能力也暴露给了 AI Agent：

| 工具 | 说明 |
| --- | --- |
| `dataapi_list` | 列出当前租户的数据服务 |
| `dataapi_describe` | 查看服务详情与所需参数；SQL 来源附带 SQL 文本与分页说明 |
| `dataapi_query` | 调用 TABLE / SQL / DATASET 来源服务取数（只读） |
| `dataapi_call` | 调用 API 来源服务，会请求上游，属写操作 |

TABLE / SQL / DATASET 来源属于只读取数，关闭写操作开关后仍可使用；API 来源受服务端
`datay.mcp.harness.allow-mutating-tools` 开关控制。完整说明见 [MCP Harness](guide/mcp-harness.md)。

## 常见问题

- **调用返回 404**：检查服务编码是否正确、状态是否为「启用」、当前令牌所属租户是否与创建服务的租户一致。
- **调用返回 400 缺少参数**：SQL 数据集要求数据集中声明的全部 `${param}` 参数都传入。
- **返回行数不符合预期**：确认调用时传入的 `pageSize` 是否超过上限（表 1000，SQL / 数据集 10000），以及 `pageNum` 是否从 1 开始。
- **自定义 SQL 报错**：确认语句为只读查询，并且参数占位符使用 `${name}` 而不是 `#{name}` 或 `?`。
- **看不到上游接口调试详情**：API 来源的调试结果在「上游响应」与「前置处理」页签中，仅在调试时返回。
