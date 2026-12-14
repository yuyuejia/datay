# StreamJdbcInput 组件配置文档

## 组件概述

StreamJdbcInput 是一个数据输入组件，该组件特别适合需要处理大数据量、要求全量或增量同步的数据迁移和ETL场景。支持常用的关系型数据库Mysql,Postgres,Oracle等数据源. 该组件支持多表同步、增量数据同步和批量数据处理，是数据集成和ETL流程中的重要源头组件。

## 核心特性

- ✅ **多表同步支持**: 支持同时同步多个数据库表
- ✅ **增量数据同步**: 基于增量字段实现增量数据同步
- ✅ **流式读取**: 使用流式读取技术，避免内存溢出
- ✅ **批量处理**: 默认每 10,000 条记录批量发送到下游，可通过 `batchSize` 调整
- ✅ **分区读取**: 读取前按 `splitSize`（默认 100,000 行）和指定分区字段（未配置时使用单列主键）生成分区查询，支持多线程共享执行
- ✅ **状态持久化**: 自动保存增量同步状态
- ✅ **条件过滤**: 支持自定义WHERE条件过滤数据
- ✅ **动态参数**: WHERE 条件支持 `${attr:属性名}`、`${FLOW_FILE_DATA}`、`#{...}` 等动态参数
- ✅ **PostgreSQL 外部表**: 支持读取 FDW 外部表（`FOREIGN TABLE`）进行 JDBC 全量 / 增量同步；PostgreSQL 逻辑复制（CDC）不支持外部表

## 流式读取的驱动前提

组件通过「只进、只读游标 + 分批预取」读取数据，内存占用与单批数据量相关，而不是整表数据量。不同驱动的流式开关不同，平台已在 `DBUtils.createStreamStatement` 中统一适配：

| 数据源协议 | 适配方式 |
|------------|----------|
| MySQL / MariaDB / TiDB / Doris / StarRocks / OceanBase / PolarDB | `fetchSize = Integer.MIN_VALUE`，逐行流式读取 |
| PostgreSQL / Kingbase / Greenplum / GaussDB / YMatrix | 查询连接关闭 `autoCommit`，`fetchSize = 1000`，使用服务端游标 |
| Oracle / SQL Server / ClickHouse / HANA / 达梦 / TDengine / SQLite / Trino 等 | `fetchSize = 1000`，按批预取 |
| DuckDB | 数据源 Provider 设置 `jdbc_stream_results=true`，驱动按 chunk 流式返回（`fetchSize` 会被驱动调整为内部块大小） |

注意事项：

1. PostgreSQL 协议必须关闭 `autoCommit`，否则驱动会忽略 `fetchSize` 并一次性加载全部结果（组件已自动处理，无需手工配置）。
2. SQL Server 请保持驱动默认的 `responseBuffering=adaptive`，不要显式设置为 `full`，否则会整包缓存查询结果。
3. 使用「通用 JDBC」数据源时，请确认驱动支持 `setFetchSize` 或服务端游标；不支持流式读取的驱动仍可能把结果全量加载到内存。

## 配置参数

### 必需参数

| 参数名 | 类型 | 必填 | 描述 | 示例 |
|--------|------|------|------|------|
| `table` | String | ✅ | 要同步的表名，支持多表（逗号分隔） | `"user,order,product"` |
| `datasource` | DatasourceInfo | ✅ | 数据源连接信息 | 见数据源配置 |

### 可选参数

| 参数名 | 类型 | 必填 | 描述 | 示例 |
|--------|------|------|------|------|
| `incrColumn` | String | ❌ | 增量字段配置，支持JSON格式多表配置 | `"{\"user\": \"id\", \"order\": \"update_time\"}"` |
| `partitionColumn` | String | ❌ | 每张表的读取分区字段，支持JSON格式多表配置；未配置、字段不存在或类型不支持时回退单列主键 | `"{\"user\": \"id\", \"order\": \"update_time\"}"` |
| `where` | String | ❌ | 自定义WHERE条件，支持多表通用条件与动态参数 | `"status = '${attr:status}'"` |
| `batchSize` | Integer | ❌ | 每个 FlowFile 承载的记录数，默认 `10000`；配置 `maxRowsPerPartition` 时也会作为该值兼容处理 | `5000` |
| `splitSize` | Integer | ❌ | 每个分区的目标行数，默认 `100000`；按分区字段切分，没有可用字段时整表作为一个分区 | `50000` |

## 分区读取

组件在读取每张表前，会先按 `splitSize` 和分区字段生成分区查询 SQL；无论并发数是否为 1 都会进行分区：

- **分区字段优先级**：优先使用 `partitionColumn` 中该表配置的字段；未配置、字段不存在或类型不支持时，回退单列主键；仍不可用时整表作为一个分区。
- **数据迁移页面**：数据迁移任务的每张表可在展开区选择「读取分区」字段，配置保存在表级 `columeConfig` 中，保存任务时自动转换为组件的 `partitionColumn` 配置。
- **Doris 主键识别**：Doris 通过 MySQL 协议读取表元数据时不返回主键；组件按数据源类型识别 Doris Provider，并从 `SHOW CREATE TABLE` 的 `UNIQUE KEY` 解析主键，因此单列 `UNIQUE KEY` 表可以正常按主键分区。
- **分区数**：`ceil(待读取行数 / splitSize)`。待读取行数、最小值和最大值通过 `COUNT/MIN/MAX` 获取，并叠加当前 `where` 与增量条件，避免增量同步时生成大量空分区。
- **NULL 处理**：分区字段可空时，范围查询之外会额外生成一个 `column IS NULL` 分区，保证 NULL 行不会丢失，也不会重复读取。
- **执行方式**：每个分区仍然使用 JDBC 游标流式读取，按 `batchSize` 分批向下游发送。
- **连接使用**：每个分区执行前从连接池获取连接，执行完立即归还，避免单个连接长期占用被服务端重置。
- **单线程**：`parallelism=1` 时顺序执行所有分区查询。
- **并发**：`parallelism>1` 时多个线程共享同一份分区 SQL 队列，每条分区 SQL 只被执行一次，不会重复读取。
- **生成时机**：分区 SQL 按表惰性生成，不会预先一次性生成全库所有表的分区；`parallelism=1` 时一张表的分区执行完后再生成下一张表，`parallelism>1` 时下一张表可能在上游表最后几个分区仍在执行时开始生成。
- **支持类型**：数值列、日期时间列（`DATE` 按天、`DATETIME` / `TIMESTAMP` 按秒）、数字字符串列、普通字符串列（按首字符 0-9、a-z、A-Z）。
- **日期字面量**：Oracle / DM 使用 `TO_DATE` / `TO_TIMESTAMP`，SQL Server 使用 `CAST(... AS date/datetime2)`，其余数据库使用标准带引号字符串，避免 NLS 或方言差异。
- **增量水位**：该表所有分区完成后，由最后完成的线程写入所有分区中的全局最大增量值。
- **调试模式**：不分区，仅 0 号线程参与采样，避免并发线程重复采样。

示例：

```json
{
  ".id": "c125de36",
  ".name": "StreamJdbcInput",
  "table": "orders,order_items",
  "parallelism": 4,
  "splitSize": 50000,
  "partitionColumn": {
    "orders": "created_at",
    "order_items": "id"
  },
  "datasource": {
    "type": "mysql",
    "url": "jdbc:mysql://localhost:3306/testdb",
    "username": "root",
    "password": "password",
    "dbschema": "testdb"
  }
}
```

> 说明：分区字段应尽量有序、分布均匀并建立索引；未配置 `partitionColumn` 时按单列主键切分，没有可用字段时自动回退为整表读取。

## WHERE 动态参数

`where` 条件支持 DataY 通用动态参数语法，运行时根据触发本次读取的 FlowFile 解析：

| 参数语法 | 说明 |
|----------|------|
| `${attr:属性名}` | 只取 FlowFile 属性，例如 `${attr:stat_date}` |
| `${属性名}` | 取 FlowFile 属性，例如 `${stat_date}` |
| `${FLOW_FILE_DATA}` | 当前 FlowFile 的完整数据内容 |
| `#{...}` | 内置参数，例如 `#{UUID}`、`#{TIMESTAMP}`、`#{JOB_CODE}`、`#{JOB_INSTANCE_CODE}`、`#{NOW - 1d, yyyy-MM-dd}` |
| `${ytenantid}` | 兼容旧配置，取组件配置的 `ytenantId` |

示例：

```json
{
  ".id": "c125de36",
  ".name": "StreamJdbcInput",
  "table": "orders",
  "where": "stat_date >= '${attr:start_date}' AND status = '${attr:status}'"
}
```

注意事项：

1. 动态参数会先替换为字符串再拼接进 SQL，因此字符串和日期需要自行加引号，例如 `stat_date >= '${attr:start_date}'`。
2. 源组件在查询前还没有数据行，因此不支持从数据行字段取值的 `${字段名}`；请使用 FlowFile 属性或 `#{...}` 内置参数。
3. 未解析的参数会保持原样并记录 WARN 日志，最终可能由数据库报 SQL 语法错误，请先在调试页确认属性名。
4. 参数值直接进入 SQL，请确保配置和上游数据可信，避免 SQL 注入风险。

## 数据源配置 (DatasourceInfo)

StreamJdbcInput 使用标准的 DatasourceInfo 对象配置数据源连接：

```json
{
  "type": "mysql",
  "url": "jdbc:mysql://localhost:3306/testdb",
  "username": "root",
  "password": "password",
  "dbschema": "testdb"
}
```

## 配置示例

### 示例1: 单表全量同步

```json
{
  ".id": "c125de36",
  ".name": "StreamJdbcInput",
  "datasource": {
    "url": "jdbc:mysql://127.0.0.1:3306",
    "driver": "com.mysql.jdbc.Driver",
    "username": "root",
    "password": "password",
    "dbschema": "source"
  },
  "table": "common_data_types",
  "where": ""
}
```

### 示例2: 多表增量同步

```json
{
  ".id": "c125de36",
  ".name": "StreamJdbcInput",
  "table": "user,order,product",
  "incrColumn": "{\"user\": \"update_time\", \"order\": \"id\", \"product\": \"modify_time\"}",
  "datasource": {
    "type": "mysql",
    "url": "jdbc:mysql://localhost:3306/testdb",
    "username": "root",
    "password": "password",
    "dbschema": "testdb"
  }
}
```

### 示例3: 带条件过滤的同步

```json
{
  ".id": "c125de36",
  ".name": "StreamJdbcInput",
  "table": "user",
  "where": "status = 'active' AND create_time > '2024-01-01'",
  "datasource": {
    "type": "mysql",
    "url": "jdbc:mysql://localhost:3306/testdb",
    "username": "root",
    "password": "password",
    "dbschema": "testdb"
  }
}
```

## 增量同步机制

### 增量字段配置格式

**单表模式** (传统格式):
```
"incrColumn": "id"
```
**多表模式** (JSON格式):
```
"incrColumn": "{"table1": "field1", "table2": "field2"}"
```

### 数据读取流程
1. **连接数据库**: 建立与源数据库的连接
2. **解析配置**: 解析多表配置和增量字段配置
3. **加载状态**: 加载上次同步的增量状态
4. **构建查询**: 根据配置构建SQL查询语句
5. **流式读取**: 分批读取数据（默认每批 10000 条，可通过 `batchSize` 调整）
6. **状态更新**: 记录当前批次的增量最大值
7. **数据发送**: 将数据发送到下游组件

### 增量同步逻辑

1. **首次执行**: 查询表中所有记录
2. **后续执行**: 只查询增量字段值大于上次最大值的记录
3. **状态保存**: 自动保存每个表的最后增量值
4. **断点续传**: 支持从上次中断的位置继续同步

> 平台画布中的完整配置、调度与状态清理步骤，见 [MySQL 全量同步与增量同步案例](cases/mysql-full-incremental-sync.md)。

## 调试模式

调试运行时不会加载历史增量状态，同时会把采样行数上限（默认 100 行）直接下推到 SQL，避免大表调试时执行完整查询：

- MySQL、PostgreSQL、DuckDB、达梦等：`SELECT ... LIMIT 100`
- SQL Server、HANA：`SELECT TOP 100 * FROM (...) t`
- Oracle：`SELECT * FROM (...) t WHERE ROWNUM <= 100`

因此调试时源库最多返回采样上限条记录。多表同步时按表分别限制行数。

## 性能配置

- **批量大小**: 默认每 10,000 条记录作为一个批次，可通过 `batchSize` 按内存与下游处理能力调整
- **分区大小**: 默认每 100,000 行作为一个分区，可通过 `splitSize` 调整；分区查询会顺序或并发执行
- **流式读取**: 使用数据库游标避免内存溢出
- **并发分区**: 多个线程共享同一份按单列主键生成的分区 SQL 队列，每条分区只执行一次

## 注意事项

1. **权限要求**: 需要源数据库的SELECT权限
2. **网络连接**: 确保到源数据库的网络连接稳定
3. **增量字段**: 增量字段应为有序字段（如ID、时间戳）
4. **内存使用**: 大数据量同步时注意调整JVM内存参数
5. **事务隔离**: 建议使用读已提交的事务隔离级别

## 版本兼容性

- 支持 MySQL、PostgreSQL、Oracle 等主流数据库
- 需要JDBC驱动支持

---

*本文档基于 StreamJdbcInput 组件 v1.0 版本编写*
