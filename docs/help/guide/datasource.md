# 数据源管理

数据源是 DataY 的数据出入口。数据集成、数据同步、元数据浏览都依赖这里注册的连接。

导航：**数据源 → 数据源管理**。

## 新建数据源

1. 点击「新建数据源」。
2. 填写名称、类型、连接 URL、默认 schema 等信息。
3. 点击「测试连接」确认连通。
4. 保存。

以 DuckDB 为例：

| 字段 | 示例 |
| --- | --- |
| 名称 | `电商数仓(DuckDB)` |
| 类型 | `DUCKDB` |
| 连接 URL | `jdbc:duckdb:./metadata.duckdb` |
| 默认 schema | `main` |
| 用户名 / 密码 | 按数据库要求填写 |

![数据源列表](../images/数据源列表.png)

## 测试连接

- 保存前建议先点「测试连接」，确认驱动、URL、账号密码正确。
- 连接失败时优先检查：网络是否可达、端口是否正确、账号权限、URL 参数（如时区、SSL）。

## 元数据浏览

在数据源详情中可浏览 **schema → table → column** 层级元数据，用于：

- 确认目标表是否已生成、字段是否齐全
- 为 ETL 节点、注册模式导入字段提供参考

## 数据查询与表血缘

在数据源详情进入「数据查询」后，左侧选择表并打开表详情，可以查看：

- 字段信息
- 索引信息
- 数据预览
- 数据血缘

「数据血缘」会展示当前物理表、绑定到该表的数据模型，以及模型关联的维度、指标、衍生指标和看板；同时包含数据同步、ETL 对该表的读写关系。ETL 任务会继续向上展开其来源物理表，并向下展开输出物理表，继续追踪输出表绑定的模型、指标和看板。血缘图以当前表为高亮根节点，便于从物理表反查业务模型和下游应用。

## 支持的数据源

| 分类 | 数据源 |
| --- | --- |
| 关系型数据库 | MySQL、Oracle、PostgreSQL、SQL Server、MariaDB、人大金仓 KingbaseES、GBase 8s、SAP HANA、Hive |
| 时序数据库 | TDengine、InfluxDB、Apache IoTDB |
| 向量数据库 | Milvus |
| 分析数据库 | DuckDB、Doris、ClickHouse、GreenPlum、YMatrix、Trino、Vertica、Hive |
| 数据湖 | DuckLake、Apache Polaris（Iceberg REST Catalog） |
| 文件系统 | 本地文件、MinIO 对象存储 |
| 缓存 / KV | Redis |
| CDC | MySQL Binlog、PostgreSQL 逻辑复制（WAL / pgoutput） |

### Redis 连接说明

Redis 作为非 JDBC 缓存 / KV 数据源接入，类型选择 `REDIS`：

| 配置项 | 说明 |
| --- | --- |
| 连接 URL | `redis://host:port`，TLS 使用 `rediss://host:port` |
| 默认端口 | `6379` |
| 用户名 / 密码 | 可选，支持 Redis ACL 与 `requirepass` |
| 默认 Schema | Redis DB 索引，例如 `0` |
| 额外参数 | `redis.timeout_seconds`：连接与命令超时，默认 `5` 秒 |

- 元数据浏览中，Redis key 会作为“表”展示，key 类型（string/hash/list/set/zset/stream）作为表类型。
- ETL 读写使用 `RedisInput` 与 `RedisOutput` 组件，支持键级 JSON 往返、TTL 与批量写入。
- 首版仅支持单机 Redis，暂不支持 Cluster / Sentinel。

### Milvus 连接说明

Milvus 作为向量数据库接入，类型选择 `MILVUS`，通过 Milvus RESTful API v2 访问，不依赖 gRPC / SDK。
当前适配 Milvus 2.4 / 2.5 / 2.6。

| 配置项 | 说明 |
| --- | --- |
| 连接 URL | `http://host:19530`、`https://host:19530` 或 `milvus://host:19530` |
| 默认端口 | `19530` |
| 用户名 / 密码 | 启用认证时填写，平台拼接为 `username:password` 作为 Bearer Token |
| 默认 Schema | Milvus database，默认 `default` |
| 额外参数 | `milvus.token`（API Key / Token）、`milvus.scheme`（`milvus://` 使用的协议）、`milvus.timeout_seconds`、`milvus.path_prefix` |

元数据映射关系：

- database → schema
- collection → table
- field → column
- index → 表索引

数据查询使用 JSON 信封。标量查询示例：

```json
{
  "database": "default",
  "collection": "docs",
  "filter": "id > 0",
  "outputFields": ["id", "title", "embedding"],
  "limit": 100
}
```

向量检索示例：

```json
{
  "database": "default",
  "collection": "docs",
  "search": {
    "vectors": [[0.1, 0.2, 0.3, 0.4]],
    "annsField": "embedding",
    "limit": 10,
    "filter": "category == \"guide\"",
    "outputFields": ["id", "title"]
  }
}
```

ETL 使用 `MilvusInput` / `MilvusOutput`：

- `MilvusInput` 读取已存在的 collection，使用主键游标分页（`pk > 上一批主键`）规避 `limit + offset ≤ 16384` 限制；
- `MilvusOutput` 写入已存在的 collection，支持 `APPEND`、`UPSERT`、`OVERWRITE`（2.6+ truncate，2.4/2.5 删除全部实体后写入）三种模式；
- 首期不自动创建 collection，目标集合及其字段需要提前创建；
- autoId collection 写入时会自动忽略主键字段；`UPSERT` 仅适用于非 autoId collection；
- 查询前如果 collection 尚未加载，可在 `MilvusInput` 中开启「自动 Load」。

### InfluxDB 连接说明

InfluxDB 作为非 JDBC 时序数据库接入，类型选择 `INFLUXDB`。在「版本」下拉中选择 `1.x`、`2.x` 或 `3.x`：

| 版本 | 查询协议 | 默认端口 | 认证方式 |
| --- | --- | --- | --- |
| 1.x | InfluxQL（`POST /query`） | `8086` | 用户名 / 密码（Basic） |
| 2.x | Flux（`POST /api/v2/query`） | `8086` | API Token（`Token`）+ Org |
| 3.x | SQL（`POST /api/v3/query_sql`，默认）或 InfluxQL | `8181`（Core） | API Token（`Bearer`） |

| 配置项 | 说明 |
| --- | --- |
| 连接 URL | `http://host:port` / `https://host:port`，也兼容 `influxdb://host:port` 或 `host:port` |
| 默认 Schema | 2.x 为 Bucket；1.x / 3.x 为 Database |
| 额外参数 | `influx.org`（2.x Org）、`influx.token`（2.x / 3.x Token）、`influx.query_language`（3.x 为 `sql` 或 `influxql`）、`influx.database`、`influx.bucket`、`influx.scheme`、`influx.timeout_seconds` |

- 历史数据源未选择版本（`version` 为空）时保持兼容：配置了 Org 或 Token 按 2.x 连接，否则按 1.x 连接。
- 3.x 元数据通过 `/api/v3/configure/database` 与 `information_schema`（`iox` schema）读取。
- 3.x 写入走 `POST /api/v3/write_lp`；覆盖写入（overwrite）通过删除同名表实现（3.x Core 不支持按行删除），下次写入时会按行协议自动重建表。
- ETL 使用 `InfluxDBInput` / `InfluxDBOutput`：3.x 输入默认按 measurement 生成 SQL 查询（也可直接填写 SQL / InfluxQL），输出以行协议批量写入。
- `InfluxDBInput` 支持「全量同步（`syncMode=full`）」与「增量同步（`syncMode=incremental`）」：
  - 全量与增量同步都可以配置起始时间（`start`）和结束时间（`stop`）；两者均留空时同步所有数据（不附加时间范围）。2.x 未设置起始时间时使用 `range(start: 0)`，只设置结束时间时可读取结束时间之前的历史数据。
  - 增量同步配置「增量字段（`incrColumn`）」，默认 `time`（1.x / 2.x / 3.x 均支持）；1.x / 3.x 自动查询也支持数值或字符串字段，2.x 自动查询仅支持 `time`（其他字段需填写自定义 Flux 查询并在结果中返回该字段）。
  - 水位按 `lastIncrValue.<measurement>` 随任务状态持久化，并在每个批次发送成功后推进；同一增量值的记录不会被拆到不同批次，任务失败不会提交未发送批次的水位。
  - 首次执行没有水位时按全量/指定起止时间窗口读取；之后自动附加 `> 上次水位` 条件并忽略 `start` 初始窗口，避免任务暂停过久漏数据，仍可保留 `stop` 作为结束上界。
  - 自定义查询保持原语句不变，增量过滤在组件读取结果后完成，因此查询结果必须包含 `incrColumn` 字段；组件会按增量字段升序排序后再分批。
  - 增量同步请搭配 `append` / `update` 写入模式，避免 `overwrite` 清空历史数据；InfluxDB 3.x 的 SQL / InfluxQL 自动查询只引用 measurement（数据库由 `db` 参数指定）。

### TDengine 连接说明

TDengine 是一种时序数据库，DataY 支持数据源管理、元数据浏览、数据查询和 ETL 读写。新建数据源时类型选择 `TDENGINE`，默认使用 WebSocket 协议：

| 协议 | 连接 URL 示例 | 默认端口 | 驱动类 |
| --- | --- | --- | --- |
| WebSocket（默认） | `jdbc:TAOS-WS://127.0.0.1:6041/power` | `6041` | `com.taosdata.jdbc.ws.WebSocketDriver` |
| REST | `jdbc:TAOS-RS://127.0.0.1:6041/power` | `6041` | `com.taosdata.jdbc.rs.RestfulDriver` |
| 原生 | `jdbc:TAOS://127.0.0.1:6030/power` | `6030` | `com.taosdata.jdbc.TSDBDriver` |

- 前端默认按 WebSocket 拼接 URL；REST 或原生连接通过「自定义 URL」直接填写。
- `taos-jdbcdriver` 不随平台预置，需在新建数据源时通过「JDBC 驱动」上传 `-dist` 完整包（已包含 Jackson、Guava、WebSocket 等依赖）。
- 原生协议依赖本机 TDengine 客户端原生库；容器化部署建议优先使用 WebSocket 或 REST。
- TDengine 没有 schema 概念，**database 会作为 schema 展示**；左侧元数据树按 `database → table → column` 浏览。
- 每个表必须包含一个 `TIMESTAMP` 时间列，ETL 自动建表时会将该列放在第一列。
- TDengine 相同时间戳重复写入会覆盖旧值，因此 ETL 的 `update` 模式在 TDengine 上等价于 `insert/upsert`。
- **超级表（STable）不能直接执行普通 INSERT/UPDATE**。需要写入超级表时，请使用 `SqlSink` 并配置 `INSERT INTO 子表 USING 超级表 TAGS (...) VALUES (...)`；普通 ETL 输出节点会提前拦截并给出提示。

### Apache IoTDB 连接说明

Apache IoTDB 通过 JDBC 接入，提供两个数据源类型：

| 类型 | 适用版本 | 建模方式 | 连接 URL |
| --- | --- | --- | --- |
| `IOTDB` | 2.0.10–2.0.12 | 表模型（关系型） | `jdbc:iotdb://host:6667?sql_dialect=table` |
| `IOTDB_TREE` | 1.3.0–1.3.7（实测 1.3.7）、2.0.10–2.0.12 | 树模型（设备/测量点） | `jdbc:iotdb://host:6667/` |

- 驱动不随平台预置，需在数据源页面「JDBC 驱动」上传与服务端版本匹配的 `iotdb-jdbc-<version>-jar-with-dependencies.jar`；两个类型的驱动目录分别为 `drivers/iotdb/default/` 和 `drivers/iotdb_tree/default/`。客户端版本不应高于服务端版本；IoTDB 2.0.11+ 驱动要求 JDK 17（DataY 本身要求 Java 17）。
- **数据库通过「默认Schema」指定**，不写入连接 URL：表模型中 schema 是数据库名；树模型中 schema 是数据库路径（如 `root.sg`）。新建数据源时填写「默认Schema」即可，前端不再显示「数据库名」输入框。
- 表模型 URL 必须带 `sql_dialect=table`（简单 URL 模板已自带；自定义 URL 缺少时 Provider 会自动补齐）。表模型映射：database → schema，table → 表，TIMESTAMP/TAG/ATTRIBUTE/FIELD → 列；支持元数据浏览、数据查询、自动建表与通用 ETL 输入输出。自动建表要求源表至少有一个时间戳列，并把除时间列外的列全部生成为 `FIELD`；需要 TAG/ATTRIBUTE 建模时请先在 IoTDB 中建表，或使用 `SqlSink` 执行建表 SQL。相同时间戳重复写入会更新字段，`append`/`insert`/`update` 均按 INSERT 写入；`overwrite` 使用 `DELETE FROM <table>`；通用按行 `DELETE` 会被拒绝（IoTDB 没有关系型主键）。IoTDB 表名大小写不敏感并统一显示为小写，DataY 表模型目标表名会自动转为小写。
- 树模型映射：database → schema，device 路径（相对数据库，如 `d1` 或 `plant.d1`）→ 表，measurement → 列，时间列固定为 `time`。元数据通过 `SHOW DEVICES` / `SHOW TIMESERIES <device>.*` 读取，只包含当前设备的直属测量点，不包含子设备；自动建表使用 `CREATE ALIGNED TIMESERIES`，`overwrite` 使用 `DELETE FROM <device>.*`（只清理直属测量点；1.3.x/2.0.x 中不带通配符的 `DELETE FROM device` 不会删除数据）；通用按行 `DELETE` 会被拒绝。
- 树模型使用通用 ETL 时注意列名：`SELECT *` 返回的列名是完整时间序列路径（如 `root.sg.d1.s1`），而写入目标时的时间列名是 `time`、测量点列名是短名。跨库同步时请在输出组件配置 `header_map`，例如源列 `ts` 写入目标时间列 `time`，或把完整路径源列映射到目标短列名。元数据浏览和模型预览不受影响。
- 通用 ETL 的 `overwrite` 模式会先完成字段映射、目标写入校验和写入 SQL 检查，再执行清表；缺少时间列等配置错误会在清空目标数据前报错。表模型和树模型的 `INT32`/`INT64` 列会精确检查整数范围和数值的小数部分，无法无损转换时拒绝该批次并报告列名，不会静默截断或回绕。
- 官方文档说明 JDBC 主要用于第三方工具接入，写入吞吐不是最优；DataY 的 IoTDB 连接器基于 JDBC，适合中小批量与工具链集成。高吞吐写入建议使用 IoTDB 原生 Session API 或后续扩展。
- 端到端配置示例见 [DuckDB 同步到 Apache IoTDB](../../../datay-core/docs/example/duckdb-to-iotdb.md)。

### JDBC 驱动上传

平台不再自动从 Maven 仓库下载 JDBC 驱动。对于驱动未预置的数据源（如达梦、人大金仓、GBase 8s、SAP HANA、SQL Server、ClickHouse、TDengine、Apache IoTDB、Trino、Vertica、Hive、通用 JDBC），新建或编辑数据源时会出现「JDBC 驱动」区域：

1. 点击「选择并上传」，选择一个或多个 `.jar` 文件（选择后自动开始上传）；
2. 上传成功后驱动会保存到运行目录的 `drivers/<type>/default/`，并自动刷新该类型的连接池，无需重启。

说明：

- 上传会替换该类型已有驱动，避免多版本 jar 冲突；需要依赖 jar 时可一次上传多个文件。
- 请上传与所选数据库版本匹配的驱动。
- 通用 JDBC 数据源的驱动按数据源隔离，保存在 `drivers/jdbc/<owner>/default/`，不同数据源之间不共享；上传成功后会自动把该目录的相对路径填入 `jdbc.driverJar`，便于 Web 与 Docker worker 共用驱动目录。
- 分布式部署时，请确保 worker 与 Web 使用相同的驱动目录（或通过 `driver-dir` 挂载共享）。

### 人大金仓 KingbaseES 连接说明

KingbaseES 在 PostgreSQL 兼容模式下使用 PostgreSQL 协议语义，DataY 复用 PostgreSQL 方言完成元数据浏览、SQL 查询、ETL 读写与自动建表。新建数据源时类型选择 `KINGBASE`：

| 配置项 | 说明 |
| --- | --- |
| 连接 URL | `jdbc:kingbase8://host:54321/database` |
| 默认端口 | `54321` |
| 驱动类 | `com.kingbase8.Driver`（需上传 kingbase8 驱动 jar） |
| 用户名 | 数据库账号，通常为 `system` 或业务账号 |
| 默认 Schema | 目标 Schema，一般为 `public`，也可使用业务 Schema |

- 驱动未随平台预置，新建数据源时请上传**与数据库版本匹配**的 `kingbase8-*.jar`，保存到 `drivers/kingbase/default/`。推荐对应关系：
  - V8R3：`kingbase8-8.2.0-V008R003C002B0100.jar`（8.2.x 驱动）
  - V8R6：`kingbase8-8.6.0.jar`（8.6.x 驱动）
  - V9R1：`kingbase8-9.0.1.jar`（9.0.x 驱动）
- V8R3 必须使用 8.2.x 驱动。使用 8.6.x 驱动连接 V8R3 时，驱动会查询 `PG_CATALOG.PG_namespace` 等新版本系统视图，可能报 `relation "PG_CATALOG.PG_namespace" does not exist`，并导致元数据浏览、建表和部分写入失败。
- 建议数据库使用 PostgreSQL 兼容模式（而非 Oracle 兼容模式）；Oracle 兼容模式下标识符大小写折叠与类型语义不同，可能导致建表与元数据回读不一致。
- 自动建表使用未加引号的小写标识符，`COMMENT ON` 注释语句与 PostgreSQL 一致。
- V8R3 在 `--case-insensitive` 模式下默认 schema 在元数据中显示为 `PUBLIC`，按元数据中实际展示的值选择即可；SQL 中写 `public` 或 `PUBLIC` 均可正常访问。
- `INSERT ... ON CONFLICT` UPSERT 已实测在 V8R3（8.2.x 驱动）上可用；V8R6 / V9R1 请使用对应版本驱动，如遇不支持请改用 insert/append 写入模式。
- CDC 暂未接入 Kingbase 逻辑复制，实时同步场景可先使用 JDBC 增量同步。

### Vertica 连接说明

Vertica 是列式分析型数据库，DataY 通过 Vertica JDBC 驱动接入，支持数据源管理、元数据浏览、SQL 查询与 ETL 读写。新建数据源时类型选择 `VERTICA`：

| 配置项 | 说明 |
| --- | --- |
| 连接 URL | `jdbc:vertica://host:5433/database` |
| 默认端口 | `5433` |
| 驱动类 | `com.vertica.jdbc.Driver` |
| 用户名 | Vertica 数据库账号，通常为 `dbadmin` 或业务账号 |
| 默认 Schema | 目标 Schema，一般为 `public`，也可使用业务 Schema |

- JDBC 驱动未随平台预置，新建数据源时请上传与 Vertica 服务端版本匹配的 `vertica-jdbc-<version>.jar`，保存到 `drivers/vertica/default/`。
- 元数据层级为 `database → schema → table → column`，左侧元数据树按该层级浏览。
- Vertica 的 SQL 语法与 PostgreSQL 接近（双引号标识符、`LIMIT`、`TRUNCATE`、`COMMENT ON`），自动建表复用 PostgreSQL 风格的类型映射，并将 `BYTEA`、`MONEY`、`JSONB`、几何类型等转换为 Vertica 支持的 `VARBINARY`、`NUMERIC`、`LONG VARCHAR`。
- Vertica 不支持 `ON CONFLICT`，因此 `update`（UPSERT）写入模式会明确报错；请使用 `insert`/`append`、`delete` 或 `SqlSink`。`overwrite` 模式使用 `TRUNCATE TABLE` 清空目标表。

### GBase 8s 连接说明

GBase 8s 是南大通用基于 Informix 技术栈的事务型数据库。DataY 通过 GBase 8s JDBC 驱动接入，支持数据源管理、元数据浏览、SQL 查询、ETL 读写与自动建表。新建数据源时类型选择 `GBASE8S`：

| 配置项 | 说明 |
| --- | --- |
| 连接 URL | `jdbc:gbasedbt-sqli://host:9088/database:GBASEDBTSERVER=server` |
| 默认端口 | `9088` |
| 驱动类 | `com.gbasedbt.jdbc.Driver`（需上传 `gbasedbtjdbc_3.6.x` 驱动 jar） |
| 用户名 | 数据库账号 |
| 数据库名 | GBase 8s 数据库名（URL 路径部分） |
| 默认 Schema | 表 owner，例如 `gbasedbt` 或业务用户 |

- 驱动未随平台预置，请上传与 GBase 8s V8.8 匹配的 `gbasedbtjdbc_3.6.x.jar`（推荐 3.6.5），保存到 `drivers/gbase8s/default/`。
- 简易模式下只需填写主机、端口、数据库名，并在「扩展参数」中填写实例名 `GBASEDBTSERVER`；`DB_LOCALE` / `CLIENT_LOCALE` 默认 `zh_CN.utf8`。保存或测试连接时会自动拼入 URL：
  `jdbc:gbasedbt-sqli://host:9088/db:GBASEDBTSERVER=server;DB_LOCALE=zh_CN.utf8;CLIENT_LOCALE=zh_CN.utf8`。
- 使用「自定义 URL」时，请自行保留 `GBASEDBTSERVER` 等连接参数；后端在缺省时也会尝试从扩展参数补齐，并补充 `DELIMIDENT=y`。
- GBase 8s 未加引号的标识符折叠为小写；混合大小写表名/字段名需要双引号，并通过 `DELIMIDENT=y` 启用双引号标识符语义。
- 行数限制使用 `SELECT FIRST n`（不支持 `LIMIT`）；元数据层级为 `database → owner(schema) → table → column`。
- 自动建表映射：整数映射为 `SMALLINT` / `INTEGER` / `BIGINT`，小数映射为 `DECIMAL`，短字符串使用 `VARCHAR`（≤255 字节），较长字符串使用 `LVARCHAR`（≤32739 字节）或 `TEXT`，二进制默认使用 `BYTE`，时间使用 `DATETIME YEAR TO FRACTION(5)`。
  GBase 8s 的 `BLOB` 属于智能大对象，需要目标库预先创建可用的 sbspace；为开箱即用，平台默认把二进制列建为 `BYTE`（简单大对象，已验证 1 MB 数据可正常读写）。如目标库已配置 sbspace，可手工把列类型改为 `BLOB`。
- `update`（UPSERT）默认使用 `MERGE INTO ... USING (SELECT ? AS col ... FROM systables WHERE tabid = 1)`；目标表没有主键时退化为 `INSERT`。
  GBase 8s 的 `MERGE` 不接受 `TEXT` / `BYTE` / `BLOB` 参数，因此目标表包含 LOB 列时，平台会自动退化为逐行 `UPDATE`（未命中再 `INSERT`），无需额外配置。
- 自动建表的主键约束使用 GBase 8s 语法 `PRIMARY KEY (...) CONSTRAINT name`；该语法已在 V8.8 实例上验证。
- CDC 暂未接入 GBase 8s，实时同步场景可先使用 JDBC 增量同步。

### YMatrix 连接说明

YMatrix 是 Greenplum 系超融合时序数据库，兼容 PostgreSQL 协议。新建数据源时类型选择 `YMATRIX`，使用平台内置的 PostgreSQL 驱动即可：

| 配置项 | 说明 |
| --- | --- |
| 连接 URL | `jdbc:postgresql://host:5432/database` |
| 默认端口 | `5432` |
| 驱动类 | `org.postgresql.Driver`（平台内置，无需下载） |
| 用户名 | 初始化 YMatrix 时设置的管理员用户，通常为 `mxadmin` |
| 默认 Schema | 目标 Schema，一般为 `public` |

- 高可用连接可通过「自定义 URL」填写 `jdbc:postgresql://master:5432,standby:5432/database`。
- 元数据浏览、SQL 查询、ETL 读写与自动建表均复用 PostgreSQL 方言；自动建表默认不指定 `DISTRIBUTED BY` 与 MARS3 存储，需要针对性优化时可通过 `SqlSink` 自定义 DDL。
- `ON CONFLICT` UPSERT 需 YMatrix 5.x 及以上版本；4.x 版本请使用 insert/append 写入模式。

### Trino 连接说明

Trino 是分布式 SQL 查询引擎，DataY 通过 Trino JDBC 驱动接入，支持数据查询、元数据浏览和 ETL 读取。新建数据源时类型选择 `TRINO`：

| 配置项 | 说明 |
| --- | --- |
| 连接 URL | `jdbc:trino://host:8080/catalog`，可追加 `/schema`，如 `jdbc:trino://host:8080/hive/default` |
| 默认端口 | `8080` |
| 驱动类 | `io.trino.jdbc.TrinoDriver` |
| 数据库 / Catalog | 对应 Trino 的 Catalog，例如 `hive`、`iceberg`、`system` |
| 默认 Schema | 可选，对应 Trino 的 Schema，例如 `default`；不填时由查询或连接默认值决定 |
| 用户名 | Trino 用户名，通常为业务账号 |
| 密码 | Trino 未启用认证时可留空 |

- JDBC 驱动未随平台预置，新建数据源时请上传与 Trino 服务端版本匹配的 `trino-jdbc-<version>.jar`，保存到 `drivers/trino/default/`。
- 元数据层级为 `catalog → schema → table → column`。左侧元数据树按该层级浏览；未显式选择 catalog 时，平台会回退到连接的当前 catalog，避免扫描全部 catalog。
- SQL 查询、表预览和 ETL 读取均走标准 JDBC 游标；Trino 的 `ROW`、`ARRAY`、`MAP` 等复杂类型在跨库写入时统一降级为 `VARCHAR`，避免目标数据库无法识别。
- 首版以读取为主。作为 ETL 目标时只生成标准 ANSI `CREATE TABLE` / `INSERT` / `DELETE`；`UPSERT` 与 `REPLACE` 会明确报错，是否支持写入取决于底层 connector，需要写入时请改用 `SqlSink` 或 Trino 原生 SQL。
- Trino 的 `system` catalog 可用于查看节点、查询等系统信息，元数据浏览与普通 catalog 一致。

### Apache Hive 连接说明

Apache Hive 通过 HiveServer2 JDBC 驱动接入，支持数据源管理、元数据浏览、SQL 查询以及 ETL 读写。新建数据源时类型选择 `HIVE`：

| 配置项 | 说明 |
| --- | --- |
| 连接 URL | `jdbc:hive2://host:10000/database` |
| 默认端口 | `10000`（HiveServer2） |
| 驱动类 | `org.apache.hive.jdbc.HiveDriver` |
| 数据库 | Hive database，对应平台的 Schema |
| 默认 Schema | 目标 database；不填时与连接 URL 中的 database 一致 |
| 认证 | 首期支持无认证、用户名/密码（PLAIN），以及自定义 URL 参数 |

版本与驱动：

- 首期适配 Hive `2.3.9` / `3.1.3` / `4.0.1`。
- 驱动未随平台预置，请上传与服务端版本匹配的 `hive-jdbc-<version>-standalone.jar`，保存到 `drivers/hive/default/`。
- Hive 2.x / 3.x 的 standalone 驱动在 JDK 17 下运行可能需要补充 JAXB 等依赖，可将所需依赖 jar 一并上传；平台会使用同一驱动目录加载。
- Kerberos / LDAP 等企业认证计划在二期支持；首期可通过「自定义 URL」追加 `;principal=...` 等 HiveServer2 连接参数，但平台不负责 Kerberos 票据管理。

元数据与 SQL：

- Hive 没有 catalog 概念，层级为 `database → table → column`，database 即平台的 Schema。
- 库表浏览优先读取 JDBC 元数据，驱动实现不完整时自动回退 `SHOW DATABASES`、`SHOW TABLES` 与 `DESCRIBE`。
- 标识符使用反引号；Hive 会将未加引号的 database/table/column 折叠为小写，平台在自动建表和写入时统一使用小写名称。
- SQL 编辑器与表预览使用 Hive 方言（反引号 + `LIMIT`）。
- 自动建表使用 `STORED AS PARQUET`，不生成主键约束。`ARRAY`、`MAP`、`STRUCT`、`UNIONTYPE`、`INTERVAL` 等复杂类型降级为 `STRING`；Hive JDBC 不支持 `setBytes`，二进制列同样降级为 `STRING` 并按 Base64 写入。

ETL 写入：

- 首期仅支持 `insert` / `append` / `overwrite`。Hive 原生不支持通用 `UPDATE`、`DELETE`、`UPSERT`、`REPLACE`，这些模式会明确报错；需要行级更新时请改用 Hive ACID 事务表并通过 `SqlSink` 执行。
- Hive JDBC 不支持 `addBatch()`，平台使用专用多行 `INSERT ... VALUES` 写入器，每个批次执行一次 `executeUpdate()`。
- Hive 的 `INSERT ... VALUES` 不支持普通字段列表，平台按目标表字段顺序提供全部字段；源端缺失或未映射的字段绑定 `NULL`。
- `overwrite` 使用 `INSERT OVERWRITE TABLE` 覆盖数据，而不是先执行 `TRUNCATE`，以兼容外部表；空批次覆盖会退化为 `TRUNCATE TABLE`。
- 首期不自动管理分区/分桶。写入分区表时请确保源数据包含分区字段并显式选择字段映射，或在 `SqlSink` 中自行设置 `hive.exec.dynamic.partition` 等参数。

### Apache Polaris 连接说明

Apache Polaris 是 Iceberg REST Catalog 的实现，DataY 通过 DuckDB 的 `iceberg` 扩展完成元数据浏览与读写。新建数据源时类型选择 `POLARIS`：

| 配置项 | 说明 |
| --- | --- |
| 连接地址 | `polaris://host:8181/warehouse`，`warehouse` 为 Polaris 的 Catalog 名称 |
| 默认端口 | `8181` |
| 用户名 | OAuth2 Client ID |
| 密码 | OAuth2 Client Secret |
| 默认 Schema | 目标 Namespace（不存在时自动创建） |

常用扩展参数：

- `polaris.catalog_uri`：REST Catalog 完整地址，默认按 `http://host:port/api/catalog` 推导；通过反向代理或 HTTPS 暴露时填写。
- `polaris.scope` / `polaris.oauth2_server_uri`：自定义 OAuth2 授权范围与 Token 地址。
- `polaris.access_delegation_mode`：凭证委派模式，默认 `vended_credentials`；设置为 `none` 时需补充 `s3.key_id` / `s3.secret` 等 S3 凭证。
- `polaris.stage_create_tables` / `polaris.disable_multi_table_commit` / `polaris.skip_create_table_metadata_updates` / `polaris.remove_files_on_delete`：部分 Catalog 版本对 `CREATE TABLE`、多表提交等 REST 接口支持不完整时，用于透传 DuckDB 的兼容开关。
- `s3.endpoint` / `s3.region` / `s3.url_style` / `s3.use_ssl`：对象存储连接参数。`s3.endpoint` 可写 `http://host:port` 或 `host:port`，协议会根据 `http://` / `https://` 自动推导 `USE_SSL`（也可用 `s3.use_ssl` 显式指定）。

注意事项：

- 读写实际由 DuckDB 完成，首次连接需要安装 `httpfs`、`iceberg` 扩展，请确保运行环境可访问 DuckDB 扩展仓库或已预装扩展。
- 每个 Polaris 数据源使用独立的本地 DuckDB 文件挂载一份 Catalog，凭证只写入 DuckDB Secret。
- DuckDB 目前对 Iceberg REST Catalog 的写入仅支持 S3 / S3 Tables / GCS 作为底层存储，暂不支持其他对象存储或本地文件系统。
- Iceberg 表没有主键，也不支持 `TRUNCATE`；ETL 的 `update` / `delete` 通过 CDC 变更前镜像（`__before`）匹配旧行，`overwrite` 使用 `DELETE` 清空后写入。
- 建表语句自动转换为 Iceberg 支持的类型（`TINYINT`/`SMALLINT` 归并为 `INTEGER`，`TEXT`/`JSON` 归并为 `VARCHAR`，`DECIMAL` 精度上限 38），不带主键约束。

#### 表健康监控

在「数据查询」左侧表树中打开表预览后，切换到「健康监控」页签，可以查看 Iceberg 表的存储健康情况：

- 数据文件数量、总大小、平均文件大小；
- 小文件数量（默认阈值 128 MB）及小文件占比；
- 删除文件数量与大小（Position Deletes / Equality Deletes）；
- 分区字段、分区转换与分区数量；
- Manifest List 大小、Manifest 文件数量与总大小；
- 当前元数据文件大小、元数据版本数量；
- 快照数量、最近操作与最近更新时间；
- 自动生成健康分、风险提示与治理建议。

健康监控目前仅支持 Apache Polaris / Iceberg 表，其他数据源会提示不支持。

#### DuckLake 表健康监控

DuckLake 数据源的表在「数据查询」预览页同样提供「健康监控」页签，统计口径适配 DuckLake：

- 物理 Parquet 数据文件数量、大小与小文件占比；
- 物理删除文件（`ducklake_delete_file`）与内联删除标记（`ducklake_inlined_delete_*`）；
- 分区字段、转换方式与分区数量（支持 `ALTER TABLE ... SET PARTITIONED BY` 的表）；
- 内联数据行数（小表会被 DuckLake 内联到元数据 Catalog 中）；
- 快照数量、最近操作，以及 DuckLake 元数据 Catalog 文件与 WAL 大小。

> DuckLake 会把较小的数据内联在元数据 Catalog 中。此时物理文件数为 0，健康页会显示「内联数据」行数，不会误判为小文件。需要查看文件级指标时，写入超过内联阈值的数据即可生成 Parquet 文件。

#### 常用运维操作

表详情页顶部工具栏提供两个运维下拉入口：

- 「表运维」：与「刷新」按钮并列，包含当前表的落盘内联数据、合并小文件、清理删除标记、刷新元数据等操作。
- 「Catalog 运维」：位于「数据查询」页面顶部 header 右侧，包含过期快照、清理旧文件、清理孤儿文件、一键维护等作用于整个 DuckLake Catalog 的操作。按钮常显，DuckLake Catalog 级操作不依赖表详情即可执行；当前 Catalog 不支持运维操作时置灰。

执行前会弹出确认框；删除类操作默认使用演练模式（dry-run），确认影响范围后再关闭演练执行。

DuckLake 支持的运维操作：

- 刷新元数据
- 落盘内联数据（`ducklake_flush_inlined_data`）
- 合并小文件（`ducklake_merge_adjacent_files`）
- 清理删除标记（`ducklake_rewrite_data_files`）
- 过期快照（`ducklake_expire_snapshots`，Catalog 级）
- 清理旧文件（`ducklake_cleanup_old_files`，Catalog 级）
- 清理孤儿文件（`ducklake_delete_orphaned_files`，Catalog 级）
- 一键维护（`CHECKPOINT`，Catalog 级）

标记为 `CATALOG` 的操作会作用于整个 DuckLake Catalog，而不是单张表。快照过期/文件清理会丢失时间旅行能力或删除存储文件，请先使用演练模式确认。

Apache Polaris / Iceberg 表目前支持「刷新元数据」。DuckDB 的 Iceberg 扩展尚未提供 `rewrite_data_files`、`expire_snapshots`、`rewrite_manifests`、`remove_orphan_files` 等维护过程，页面会将这些操作置灰并提示使用 Spark 或 Floe 执行。

## 扩展新的数据源

新增数据源时，优先通过 Provider 扩展，而不是修改中心化的类型开关。

### 最小步骤

1. 新增一个 `DataSourceProvider`。JDBC 数据源继承 `JdbcDataSourceProvider`，并实现 `descriptor()`：

```java
@DataSourceRegister("exampledb")
public class ExampleDataSourceProvider extends JdbcDataSourceProvider {
    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return new DataSourceTypeDescriptor()
            .setType("EXAMPLEDB")
            .setDisplayName("Example DB")
            .setJdbc(true)
            .setDefaultPort("9000")
            .setDriverClassName("com.example.jdbc.Driver")
            .setJdbcUrlTemplate("jdbc:example://{host}:{port}/{database}")
            .setSupportedVersions(List.of("1.0"))
            .setDriverJars(Map.of("1.0", "example-jdbc-1.0.jar"))
            .setCategory("relational")
            .setSqlDialect("postgresql")
            .setIcon("/content/images/example.svg");
    }
}
```

2. （可选）如果方言与现有转换器不同，实现 `createTypeConverter()` 并返回独立 `TypeConverter`。Provider 注册时会自动注册该方言，无需修改 `DatabaseConverter`。
3. （可选）如果 URL 格式特殊，覆写 `parseConnectionUrl()`；标准 `{host}/{port}/{database}` 模板无需覆写。
4. （可选）把图标放到 `datay-ui/src/main/webapp/content/images/`，在 `descriptor().setIcon(...)` 中引用；未提供图标时前端使用通用 JDBC 图标。

### 自动生效的能力

- `GET /api/data-sources/types` 会把 Provider 的 descriptor 返回给前端，前端登录后自动合并，无需再维护静态类型表。
- URL 识别、驱动类名、版本列表、默认版本、驱动 jar 提示、连接信息解析、ETL 源表名引用等均优先从 descriptor/Provider 获取。
- 前端 SQL 编辑器与格式化方言由 descriptor 的 `sqlDialect` / `sqlFormatterDialect` 决定；取值参考 `mysql`、`mariadb`、`postgresql`、`duckdb`、`transactsql`、`plsql`、`sql`。
- `categories` / `ui` 可分别提供类型选择器分类和前端表单元数据（如 `network`、`credentials`、`schemaEnabled`）。

> `DBType` 仍用于兼容历史驱动与已知内置类型；只有需要复用现有 `DBType` 元数据时才扩展它，新增数据源不强制登记。

## 下一步

- [数据集成与同步](guide/integration.md)：用注册好的数据源编排同步任务
- [ETL 组件介绍](components/StreamJdbcInput.md)：了解各数据源对应的输入 / 输出组件
