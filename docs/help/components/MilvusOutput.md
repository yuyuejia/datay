# MilvusOutput 组件配置文档

## 组件概述

`MilvusOutput` 是一个 Milvus 向量数据库输出组件，通过 Milvus RESTful API v2 将上游数据按批写入
已存在的 collection。组件支持追加、按主键覆盖与清空后写入三种模式，适合 MySQL / PostgreSQL 等
关系型数据源到 Milvus 的向量同步。

在可视化画布中，`MilvusOutput` 位于组件面板的 **数据输出** 分组，组件编码为 `MilvusOutput`。

## 核心特性

- **三种写入模式**：`APPEND`、`UPSERT`、`OVERWRITE`。
- **批量写入**：按 `batchSize` 拆分 `entities/insert` / `entities/upsert` 请求。
- **autoId 兼容**：autoId collection 自动忽略输入中的主键字段。
- **字段过滤**：非动态字段 collection 自动忽略 schema 之外的字段，避免整批写入失败。
- **类型转换**：字符串形式的向量 / JSON 会自动解析为数组或对象。
- **只写已存在集合**：首期不自动创建 collection。

## 写入模式

| 模式 | 行为 | 适用场景 |
| --- | --- | --- |
| `APPEND` | 调用 `entities/insert` 追加写入 | 只追加、不去重 |
| `UPSERT` | 调用 `entities/upsert`，按 collection 主键覆盖 | 主键已存在时更新 |
| `OVERWRITE` | 首批写入前清空 collection，再 `insert` | 全量重建 collection 数据 |

> `OVERWRITE` 在 Milvus 2.6+ 使用 `collections/truncate`；Milvus 2.4 / 2.5 的 REST v2
> 没有该端点，组件会自动退化为 `entities/delete` 删除全部实体，并用 Strong 一致性确认清空后再写入。
>
> `UPSERT` 要求 collection 使用非 autoId 主键，且上游数据包含主键字段。autoId collection
> 使用 `UPSERT` 会直接报错，请改用 `APPEND` 或 `OVERWRITE`。

## 配置参数

### 基础配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `.id` | String | 是 | - | 组件唯一标识 |
| `.name` | String | 是 | - | 组件名称，固定为 `MilvusOutput` |
| `sourceId` | String / Object | 是 | - | Milvus 数据源 ID；任务运行时展开为完整连接信息 |
| `table` | String | 是 | - | 目标 collection 名称；留空时尝试使用 FlowFile 的表名 |

> 数据库（Milvus database）由所选数据源的默认 Schema 自动确定，组件表单不再单独展示数据库字段。
> 如果数据源配置了多个 database，可在数据源选择弹窗中切换；保存任务时仍会写入 `schema` 配置供运行时使用。

### 写入配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `model` | String | 否 | `APPEND` | `APPEND` / `UPSERT` / `OVERWRITE` |
| `batchSize` | Integer | 否 | `500` | 单个写入请求的最大实体数，范围 `1 ~ 16384` |

### 自动建集合

开启 `autoCreate` 后，目标 collection 不存在时会按上游字段自动创建 schema、向量索引并 load。

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `autoCreate` | Boolean | 否 | `false` | 是否自动创建 collection / 索引 / load |
| `primaryKeyField` | String | 否 | `chunk_id` | 主键字段名 |
| `primaryKeyType` | String | 否 | `VARCHAR` | `VARCHAR` / `INT64`，需与上游主键值类型一致 |
| `autoId` | Boolean | 否 | `false` | 是否使用 Milvus autoId；autoId 不支持 UPSERT |
| `vectorField` | String | 否 | `embedding` | 向量字段名 |
| `dimension` | Integer | 否 | `0` | 向量维度；`0` 表示读取上游 `_embedding_dimension` 属性 |
| `metricType` | String | 否 | `COSINE` | `COSINE` / `IP` / `L2` |
| `indexType` | String | 否 | `AUTOINDEX` | `AUTOINDEX` / `HNSW` / `IVF_FLAT` |
| `enableDynamicField` | Boolean | 否 | `true` | 是否允许未声明字段写入 `$meta` |
| `varcharMaxLength` | Integer | 否 | `65535` | VarChar 字段最大长度 |

> 文本切分链路建议使用 `TextSplitter` 输出的 `chunk_id` 作为主键，`EmbeddingComponent` 输出的
> `embedding` 作为向量字段；`EmbeddingComponent` 会自动写入 `_embedding_dimension`，组件可直接读取。

## 写入流程

1. 解析上游 JSON 数组，逐行转换为 Milvus entity。
2. 首次写入某个 collection 前：
   - `autoCreate=true` 且 collection 不存在时，自动创建 schema、向量索引并 load；
   - 否则检查 collection 是否存在；
   - 校验上游向量维度与 collection 向量字段维度是否一致。
3. 读取目标 collection 描述，获取字段列表、主键与 autoId 标记。
4. autoId collection 自动移除主键字段；非动态字段 collection 过滤未知字段。
5. 将字符串形式的向量 / JSON 字段解析为数组或对象。
6. 按 `batchSize` 调用 `entities/insert` 或 `entities/upsert`。
7. `OVERWRITE` 模式在首批写入前对同一 collection 执行一次清空：
   Milvus 2.6+ 使用 `truncate`，2.4 / 2.5 使用 `entities/delete` 删除全部实体并确认清空完成。

## 任务 JSON 示例

### 追加写入

```json
{
  ".id": "milvus_sink",
  ".name": "MilvusOutput",
  "sourceId": {
    "type": "MILVUS",
    "url": "http://127.0.0.1:19530",
    "dbschema": "default"
  },
  "schema": "default",
  "table": "docs",
  "model": "APPEND",
  "batchSize": 500
}
```

### 按主键覆盖写入

```json
{
  ".id": "milvus_sink",
  ".name": "MilvusOutput",
  "sourceId": {
    "type": "MILVUS",
    "url": "http://127.0.0.1:19530",
    "username": "root",
    "password": "Milvus",
    "dbschema": "default"
  },
  "schema": "default",
  "table": "docs",
  "model": "UPSERT",
  "batchSize": 500
}
```

### 全量重建 collection 数据

```json
{
  ".id": "milvus_sink",
  ".name": "MilvusOutput",
  "sourceId": {
    "type": "MILVUS",
    "url": "https://milvus.example.com:19530",
    "dbschema": "default"
  },
  "schema": "default",
  "table": "docs",
  "model": "OVERWRITE",
  "batchSize": 1000
}
```

## 注意事项

- 默认要求目标 collection 及其字段已存在；开启「自动建集合」后会自动创建 schema、向量索引并 load。
- 自动建集合时，非主键/向量字段会按上游 `TableMeta` 或首行数据类型映射为 `Int64` / `Double` / `Bool` / `VarChar` / `JSON`。
- 上游字段名必须与 collection schema 字段名一致；非动态字段 collection 的多余字段会被忽略。
- 向量字段可以是 JSON 数组，也可以是字符串形式的数组（如 `"[0.1,0.2,0.3]"`）。
- autoId collection 不需要提供主键；若上游包含主键字段，组件会自动移除。
- `OVERWRITE` 会在任务首次写入该 collection 前执行一次清空（2.6+ truncate，2.4/2.5 删除全部实体）；多批次任务不会重复清空。
- 写入后如需立即检索，请确保 collection 已 load；Milvus 会按自身 flush 策略使数据可见。
- `sourceId` 需要指向 `MILVUS` 类型数据源；连接方式与 `MilvusInput` 一致。