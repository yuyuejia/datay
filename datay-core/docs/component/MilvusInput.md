# MilvusInput 组件配置文档

## 组件概述

`MilvusInput` 是一个 Milvus 向量数据库输入组件，通过 Milvus RESTful API v2 从已存在的
collection 读取数据。组件按 `batchSize` 分批向下游传递 JSON 记录，并携带 collection 名与
表元数据，供下游组件（如 JDBC 输出）自动建表或字段映射。

在可视化画布中，`MilvusInput` 位于组件面板的 **数据输入** 分组，组件编码为 `MilvusInput`。

## 核心特性

- **主键游标分页**：使用 `pk > 上一批最大主键` 分批读取，规避 Milvus `limit + offset <= 16384` 的限制。
- **主键自动识别**：默认读取 collection 的 primary key；字段类型支持 Int64 与 VarChar。
- **标量过滤**：支持 Milvus 过滤表达式，例如 `age > 18 and city == "上海"`。
- **字段裁剪**：可指定输出字段，主键会自动加入；留空或 `*` 表示读取全部字段。
- **自动 Load**：查询前可自动检测并加载未加载的 collection。
- **版本兼容**：适配 Milvus 2.4 / 2.5 / 2.6。2.6+ 尝试 `orderByFields` 按主键排序，低版本不支持时自动回退。
- **只读**：首期只读取已存在的 collection，不自动创建集合。

## 数据映射

Milvus 对象与平台元数据模型的映射关系：

| Milvus | 平台 |
| --- | --- |
| database | Schema |
| collection | Table |
| field | Column |
| index | IndexMeta |
| primary key | 主键字段（用于游标分页） |

读取结果以下游统一的 JSON 数组传递，每行对应 collection 中的一条 entity。向量字段会以数组形式
保留（例如 `embedding: [0.1, 0.2, 0.3]`），JSON 字段会转换为嵌套对象。

## 配置参数

### 基础配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `.id` | String | 是 | - | 组件唯一标识 |
| `.name` | String | 是 | - | 组件名称，固定为 `MilvusInput` |
| `sourceId` | String / Object | 是 | - | Milvus 数据源 ID；任务运行时展开为完整连接信息 |
| `table` | String | 是 | - | 目标 collection 名称 |

> 数据库（Milvus database）由所选数据源的默认 Schema 自动确定，组件表单不再单独展示数据库字段。
> 如果数据源配置了多个 database，可在数据源选择弹窗中切换；保存任务时仍会写入 `schema` 配置供运行时使用。

### 读取配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `filter` | String | 否 | - | Milvus 标量过滤表达式，留空表示读取全部数据 |
| `outputFields` | String | 否 | `*` | 输出字段，逗号分隔；主键字段自动加入 |
| `primaryKeyField` | String | 否 | 自动识别 | 主键字段名；用于游标分页，支持 Int64 / VarChar |
| `batchSize` | Integer | 否 | `1000` | 每批读取条数，范围 `1 ~ 16384` |
| `limit` | Long | 否 | `0` | 读取总条数上限；`0` 表示不限制 |
| `autoLoad` | Boolean | 否 | `true` | 查询前若 collection 未加载则自动执行 load |

## 读取流程

1. 读取 collection 描述，获取主键字段与字段类型；必要时执行 load。
2. 根据 `filter` 与主键游标构造 Milvus 标量查询信封。
3. 通过 `entities/query` 分批读取，每批最多 `batchSize` 条。
4. 将本批记录以 JSON 数组发送给下游，并把本批最大主键作为下一批的游标。
5. 当结果为空、达到 `limit` 或游标不再前进时结束。

Milvus 2.6+ 会在查询中携带 `orderByFields: ["pk:asc"]` 以保证主键有序；2.4 / 2.5 返回
不支持 `orderByFields` 时，组件会自动去掉该参数并回退为普通查询。

## 任务 JSON 示例

### 读取全部字段

```json
{
  ".id": "milvus_source",
  ".name": "MilvusInput",
  "sourceId": {
    "type": "MILVUS",
    "url": "http://127.0.0.1:19530",
    "dbschema": "default"
  },
  "schema": "default",
  "table": "docs",
  "filter": "",
  "outputFields": "*",
  "batchSize": 1000,
  "limit": 0,
  "autoLoad": true
}
```

### 按条件读取部分字段

```json
{
  ".id": "milvus_source",
  ".name": "MilvusInput",
  "sourceId": {
    "type": "MILVUS",
    "url": "http://127.0.0.1:19530",
    "username": "root",
    "password": "Milvus",
    "dbschema": "default"
  },
  "schema": "default",
  "table": "docs",
  "filter": "category == \"guide\" and id > 100",
  "outputFields": "id,title,embedding",
  "primaryKeyField": "id",
  "batchSize": 500,
  "limit": 10000,
  "autoLoad": true
}
```

## 注意事项

- `table` 必须是已存在的 collection；`MilvusInput` 不会自动创建集合。
- 主键字段必须为 Int64 或 VarChar；若自动识别失败，请手动填写 `primaryKeyField`。
- 向量字段数据量较大，不需要向量时建议在 `outputFields` 中排除向量字段。
- `filter` 使用 Milvus 过滤表达式语法，字符串值使用双引号。
- 当 collection 未加载时查询会失败；保留 `autoLoad = true` 可自动执行 load。
- Milvus 2.4 / 2.5 不支持 `orderByFields`，组件已做自动回退；若数据量很大，建议在 2.6+ 上运行以获得稳定的主键有序分页。