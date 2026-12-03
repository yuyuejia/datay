# 从 Kafka 到数据库，只差一个“数据格式转换”组件

> 文本数据接入，不该每次都重新写一遍消费者代码。

## 01 一条 Kafka 消息，难住了数据接入

在很多工业监控、环境监测、设备联网场景里，Kafka 中流动的数据并不是规整的 JSON，而是一段段“看起来像 CSV、又不完全是 CSV”的文本。

例如某环境监测平台通过 Kafka 推送设备数据：

```text
152526000006;xxxx;2026-11-23 17:50:00~
152526000006;10000000801MN0021024A07;0021;一采区二氧化氮;PPm;004;2026-11-22 23:59:56;;2026-11-22 23:59:56;0;2026-11-22 23:59:56;;;;;;2026-11-23 17:49:58;46e66cd9718248e96926d5b130a74398;2~
152526000006;10000000801MN004028A07;0004;一采区一氧化碳;PPm;001;2026-11-23 16:22:03;61.00;2026-11-23 16:55:11;25.00;2026-11-23 16:22:03;51.36;;;;;2026-11-23 17:49:42;2026-11-23 16:22:14;2026-11-23 17:49:58;64ac95a7d97889cdc178c7715856157e;2~
||
```

这段文本有几个明显特点：

- 记录之间用 `~` 分隔，而不是换行；
- 字段之间用 `;` 分隔；
- 文本末尾带 `||` 结束标记；
- 没有表头；
- 不同记录字段数量还不完全一致；
- 需要写入 MySQL、PostgreSQL、Doris 等关系型数据库。

如果靠手写代码处理，通常要经历这些步骤：

1. 从 Kafka 消费文本消息；
2. 按 `~` 拆分记录；
3. 按 `;` 拆分字段；
4. 处理结束标记、空字段、字段数量不一致；
5. 组装成 JSON 或对象列表；
6. 写入数据库；
7. 处理消费位点、异常重试和任务监控。

每接一个数据源，就要重复开发一遍。数据格式稍有变化，代码还得跟着改。

现在，这些工作可以通过一个「数据格式转换」组件配置完成。

## 02 数据格式转换组件是什么？

`DataFormatConvert` 是一个面向 ETL 数据流的格式转换组件，专门解决：

> 上游是 CSV / 文本，下游却需要结构化 JSON 数组。

组件支持以下输入：

| 输入格式 | 说明 |
| --- | --- |
| `CSV` | 按 CSV 规则解析，支持引号字段、字段内逗号/换行、双引号转义 |
| `TEXT` | 优先尝试 JSON，失败后按 CSV/文本解析 |
| `JSON_ARRAY` | 直接透传 |
| `JSON_OBJECT` | 包装为单元素数组 |
| `AUTO` | 根据上游 FlowFile 的数据格式自动判断 |

输出统一为 `JSON_ARRAY`，可以直接交给 SQL 转换、数据质量检核、JDBC 写入等下游组件。

核心能力包括：

- 自定义记录分隔符：默认换行，也支持 `~`、`|` 等；
- 自定义字段分隔符：默认逗号，也支持 `;`、`\t` 等；
- 可选记录结束标记：例如 `||`，解析前自动移除；
- 首行作为表头，或手动配置列名；
- 自动去除字段首尾空格；
- 自动跳过空行；
- 可选类型推断：数字、布尔值转成 JSON 原生类型；
- 从上游 JSON 字段中提取文本，例如 KafkaConsumer 的 `_value`；
- 自动重建表元数据，方便下游 JDBC 写入组件自动建表；
- 保留上游 FlowFile 属性与状态，Kafka 消费位点可以继续向下传递。

## 03 业务链路

整个链路可以非常简洁：

```text
业务系统 / 设备
        │
        ▼
      Kafka
        │
        ▼
 KafkaConsumer
        │  文本消息
        ▼
 DataFormatConvert
        │  JSON_ARRAY
        ▼
 StreamJdbcOutput
        │
        ▼
 MySQL / PostgreSQL / Doris
```

每个组件只做一件事：

- `KafkaConsumer`：消费消息；
- `DataFormatConvert`：把文本变成结构化 JSON；
- `StreamJdbcOutput`：把 JSON 写入目标数据库。

## 04 三步完成配置

### 第一步：KafkaConsumer 接收文本消息

```json
{
  ".id": "kafka_in",
  ".name": "KafkaConsumer",
  "bootstrapServers": "kafka:9092",
  "topic": "env-monitor",
  "groupId": "etl-env-monitor",
  "autoOffsetReset": "earliest",
  "enableAutoCommit": true,
  "batchSize": 100
}
```

当 Kafka 消息不是 JSON 对象时，KafkaConsumer 会把消息体放入 FlowFile 的 `_value` 字段中，同时保留 `_topic`、`_partition`、`_offset` 等元数据。

也就是说，上游传递到下一环节的数据大致是：

```json
[
  {
    "_topic": "env-monitor",
    "_partition": 0,
    "_offset": 1024,
    "_timestamp": 1763891400000,
    "_key": null,
    "_value": "152526000006;xxxx;2026-11-23 17:50:00~||"
  }
]
```

### 第二步：DataFormatConvert 转换格式

针对前面的文本格式，配置如下：

```json
{
  ".id": "format_convert",
  ".name": "DataFormatConvert",
  "sourceFormat": "TEXT",
  "sourceField": "_value",
  "recordSeparator": "~",
  "recordTerminator": "||",
  "delimiter": ";",
  "hasHeader": false,
  "trimFields": true,
  "skipEmptyLines": true,
  "inferTypes": false
}
```

配置含义：

| 配置项 | 值 | 作用 |
| --- | --- | --- |
| `sourceFormat` | `TEXT` | 按文本处理，优先尝试 JSON，失败后按 CSV 解析 |
| `sourceField` | `_value` | 从 KafkaConsumer 生成的 JSON 记录中提取文本 |
| `recordSeparator` | `~` | 按 `~` 拆分多条记录 |
| `recordTerminator` | `||` | 移除文本末尾的 `||` 结束标记 |
| `delimiter` | `;` | 按 `;` 拆分字段 |
| `hasHeader` | `false` | 这段文本没有表头 |
| `trimFields` | `true` | 去除字段首尾空格 |
| `skipEmptyLines` | `true` | 跳过空行 |
| `inferTypes` | `false` | 默认保留字符串，避免 `00123` 这类编码丢失前导零 |

如果目标表字段是明确的，还可以通过 `columnNames` 直接指定列名：

```json
{
  "columnNames": "device_id,device_code,point_code,point_name,unit,status,collect_time"
}
```

如果没有配置列名，组件会自动生成 `col_1`、`col_2`……，后续可以在写入组件中通过字段映射转换。

### 第三步：StreamJdbcOutput 写入目标数据库

```json
{
  ".id": "db_out",
  ".name": "StreamJdbcOutput",
  "datasource": {
    "url": "jdbc:mysql://127.0.0.1:3306/env_db",
    "driver": "com.mysql.cj.jdbc.Driver",
    "username": "etl_user",
    "password": "******",
    "dbschema": "env_db"
  },
  "schema": "env_db",
  "table": "env_monitor",
  "model": "append",
  "header_map": [
    { "source": "col_1", "target": "device_id" },
    { "source": "col_2", "target": "device_code" },
    { "source": "col_3", "target": "point_code" },
    { "source": "col_4", "target": "point_name" }
  ]
}
```

如果目标表不存在，`StreamJdbcOutput` 可以结合上游表元数据自动建表；如果目标表已存在，则按 `header_map` 做字段映射后写入。

> `header_map` 中的目标字段请按实际业务语义配置；如果已经在转换阶段通过 `columnNames` 指定了真实字段名，这里也可以省略映射。

## 05 转换效果

使用前面的配置，原始文本会被转换成 JSON 数组。

核心结构大致如下：

```json
[
  {
    "col_1": "152526000006",
    "col_2": "xxxx",
    "col_3": "2026-11-23 17:50:00",
    "col_4": ""
  },
  {
    "col_1": "152526000006",
    "col_2": "10000000801MN0021024A07",
    "col_3": "0021",
    "col_4": "一采区二氧化氮",
    "col_5": "PPm",
    "col_7": "2026-11-22 23:59:56",
    "col_19": "2"
  },
  {
    "col_1": "152526000006",
    "col_2": "10000000801MN004028A07",
    "col_3": "0004",
    "col_4": "一采区一氧化碳",
    "col_20": "64ac95a7d97889cdc178c7715856157e",
    "col_21": "2"
  }
]
```

组件会自动处理：

- 按最大列数扩展字段；
- 缺失字段补空字符串；
- 不同记录字段数量不一致；
- 末尾 `||` 结束标记；
- 多段文本合并成一个 JSON 数组；
- Kafka 消费位点状态继续向下游传递。

在测试数据中，3 段业务文本最终被转换成 3 条 JSON 记录、21 个字段。

## 06 几个关键细节

### 1. 为什么需要 sourceField？

KafkaConsumer 对非 JSON 文本消息会生成类似下面的记录（这里省略 `_topic`、`_partition` 等元数据字段）：

```json
[
  { "_value": "原始文本内容" }
]
```

`sourceField="_value"` 的作用，就是从每条 JSON 记录中提取原始文本，再交给格式转换逻辑处理。

这样既保留了 Kafka 消息的元数据，又能把文本内容结构化。

### 2. 为什么记录分隔符要单独配置？

很多系统虽然叫“CSV”，但记录之间并不用换行，而是用 `~`、`||`、`#` 等特殊字符。

`recordSeparator` 让组件不再假设“一条记录一定是一行”，可以适配更多行业数据格式。

### 3. 为什么 inferTypes 默认关闭？

如果开启类型推断：

- `1` 会变成数字；
- `12.5` 会变成小数；
- `true` 会变成布尔值。

这听起来很智能，但对设备编码、行政区划、物料编号等字段并不友好。

例如：

```text
00123
```

如果被推断成数字，就会变成 `123`，前导零丢失。

因此组件默认保持字符串，只有在明确需要数值类型时才开启 `inferTypes`。

### 4. 表元数据为什么重要？

DataFormatConvert 会根据转换结果重建 `_tableMetadata`。

下游 `StreamJdbcOutput` 可以据此：

- 自动识别字段名和字段类型；
- 在目标表不存在时自动建表；
- 在目标表已存在时做字段映射；
- 减少手工建表和字段配置。

### 5. Kafka 位点会不会丢？

不会。

DataFormatConvert 会复制上游 FlowFile 的属性与状态，KafkaConsumer 写入的位点状态会继续传递到下游。只有下游写入成功后，位点才会随状态一起提交。

## 07 还能用在这些场景

除了 Kafka 文本消息，这个组件还适合：

- HTTP 接口上传 CSV 文本，转换为 JSON 后入库；
- MQTT 设备消息解析；
- 文件采集、日志采集中的分隔文本处理；
- 旧系统导出文本与新系统 JSON 接口之间的格式适配；
- 数据同步任务中，对非标准 CSV 做预处理；
- 数据质量检核前，先把原始文本结构化为 JSON 数组。

## 08 总结

数据接入的难点，很多时候不是“连不上”，而是“连上了但格式不对”。

`DataFormatConvert` 把常见的文本格式转换能力沉淀成可配置组件：

- 不用为每种文本格式重复写消费者代码；
- 记录分隔符、字段分隔符、结束标记都可以配置；
- 支持从 Kafka `_value` 中提取文本；
- 输出标准 JSON 数组，直接对接下游 SQL 和数据库写入；
- 保留位点状态和表元数据，兼顾可靠性与易用性。

从 Kafka 到数据库，中间可能只差一个「数据格式转换」组件。

---

如果你正在处理 Kafka 文本数据、工业设备数据或非标准 CSV 入库，不妨试试用配置代替重复代码。

## 09 关于 DataY

DataY 是一套**极致轻量、高性能**的数据平台。

它不依赖 Hadoop、Spark 等重型组件，一个 JAR 即可启动，在 **2 核 4G** 的机器上就能跑通「数据集成 → 数据建模 → 任务调度 → 数据分析」的完整链路。

平台由两部分组成：

- **DataY Core**：流批一体的数据集成引擎，内置 DuckDB，支持 JSON 配置定义任务、自动建表、CDC 实时同步与可扩展 ETL 组件；
- **DataY Web**：可视化数据平台，提供拖拽式 ETL 画布、任务调度、维度建模、指标管理、分析看板和智能问数。

围绕数据全生命周期，DataY 提供：

- **数据集成**：支持 MySQL、PostgreSQL、Oracle、SQL Server、Doris、ClickHouse、Kafka、MQTT 等数据源与消息源，支持全量、增量和 CDC 实时同步；
- **数据开发**：可视化拖拽编排 ETL 数据流，也支持 JSON 配置直接定义任务；
- **任务调度**：Quartz Cron 调度、DAG 工作流、失败重试、master/worker 分离部署；
- **高性能数仓**：内嵌 DuckDB，支持 DuckLake / Iceberg 数据湖，也可外挂 Doris、ClickHouse；
- **数据应用**：维度建模、指标管理、分析看板、AI 智能问数与 MCP Agent 能力。

本文介绍的 `DataFormatConvert`，就是 DataY ETL 组件体系中的一个基础组件。它把“文本格式转换”这类高频、重复的数据接入工作，沉淀为可视化、可配置、可复用的平台能力。

从 Kafka 文本消息，到结构化 JSON，再到目标数据库，DataY 希望让数据接入回归简单。

🌐 **DataY 产品首页**：http://datay.yuyuejia.com.cn/

如果你正在做数据集成、实时同步、数仓建设或智能问数，欢迎了解 DataY，也欢迎交流你的数据接入场景。
