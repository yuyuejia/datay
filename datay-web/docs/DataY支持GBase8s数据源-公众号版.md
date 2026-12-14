# DataY 正式支持 GBase 8s：国产事务型数据库，从接入到 ETL 一次打通

> 不是简单加一个 JDBC 驱动，而是从连接、元数据、SQL 方言、类型映射到 ETL 读写，做一整套适配。

---

## 01 为什么是 GBase 8s？

在国产化替代的浪潮里，GBase 8s 是一类很典型、也很有代表性的数据库。

它来自南大通用，基于 Informix 技术栈，主打事务处理，在金融、政务、电信、能源等行业有大量存量系统。很多团队对它的要求并不复杂：

- 业务系统能稳定跑；
- 数据能顺利接出来；
- 需要的时候能同步到分析库、数据湖或另一个业务库。

但真正做过接入的人都知道，GBase 8s 和 MySQL、PostgreSQL 的使用习惯差别不小：

- 数据库层级是 `database → owner(schema) → table`，Schema 对应的是表 owner；
- 标识符默认折叠为小写，混合大小写需要双引号，并且依赖 `DELIMIDENT=y`；
- 分页不支持 `LIMIT`，要用 `SELECT FIRST n`；
- 连接串需要带 `GBASEDBTSERVER`、`DB_LOCALE`、`CLIENT_LOCALE` 等参数；
- 二进制大对象分 `BYTE` 和 `BLOB`，行为并不一样；
- `MERGE` 对 `TEXT` / `BYTE` / `BLOB` 参数有限制。

如果只是“能连上”，这些差异最后都会变成使用者的坑。

DataY 这次做的事情，就是把这些坑提前填掉。

---

## 02 DataY 为 GBase 8s 做了什么？

### 标准 JDBC 接入，驱动自主上传

DataY 通过 GBase 8s 官方 JDBC 驱动接入，数据源类型选择 `GBASE8S`，默认端口 `9088`。

连接地址格式为：

```text
jdbc:gbasedbt-sqli://host:9088/database:GBASEDBTSERVER=server
```

实际使用中通常会带上字符集参数：

```text
jdbc:gbasedbt-sqli://host:9088/testdb:GBASEDBTSERVER=gbase01;DB_LOCALE=zh_CN.utf8;CLIENT_LOCALE=zh_CN.utf8
```

其中：

- 驱动类：`com.gbasedbt.jdbc.Driver`
- 默认端口：`9088`
- 数据库名：URL 路径部分，例如 `testdb`
- 默认 Schema：表 owner，例如 `gbasedbt` 或业务用户
- 实例名：`GBASEDBTSERVER`，例如 `gbase01`

GBase 8s JDBC 驱动不随平台预置。新建数据源时上传与 GBase 8s V8.8 匹配的 `gbasedbtjdbc_3.6.x.jar`（推荐 3.6.5）即可，上传后无需重启。

### 简易模式自动拼 URL

GBase 8s 的连接参数比较多，手工拼 URL 很容易漏。

在 DataY 的简易模式下，只需要填写：

- 主机
- 端口
- 数据库名
- 实例名 `GBASEDBTSERVER`

`DB_LOCALE` 和 `CLIENT_LOCALE` 默认使用 `zh_CN.utf8`，保存或测试连接时平台会自动拼装完整 URL：

```text
jdbc:gbasedbt-sqli://host:9088/db:GBASEDBTSERVER=server;DB_LOCALE=zh_CN.utf8;CLIENT_LOCALE=zh_CN.utf8
```

使用「自定义 URL」时，也可以保留自己的连接参数，后端在缺省时会尝试从扩展参数补齐，并补充 `DELIMIDENT=y`。

### 按 owner 浏览元数据

GBase 8s 的元数据层级是：

```text
database → owner(schema) → table → column
```

DataY 的元数据树严格按照这一层级展示，可以直接浏览：

- 当前数据库有哪些 owner；
- 每个 owner 下有哪些表和视图；
- 每张表有哪些字段、字段类型、长度和精度；
- 主键信息。

未显式指定 Schema 时，平台会回退到连接的默认 owner，避免扫描无关对象。

### 按 GBase 8s 方言执行 SQL

接入完成后，GBase 8s 数据源可以直接在 DataY 中执行 SQL 查询。

平台会按 GBase 8s 方言自动处理行数限制，使用：

```sql
SELECT FIRST 100 * FROM gbasedbt.orders;
```

而不是生成 GBase 8s 不支持的 `LIMIT`。

混合大小写的表名、字段名也可以正常使用，平台会在需要时补充 `DELIMIDENT=y`，并按照带引号的标识符生成 SQL。

### ETL 读写与自动建表

GBase 8s 可以作为 ETL 的源端，也可以作为目标端：

- 全量同步
- 增量同步
- 字段映射
- 自动建表
- INSERT / UPDATE / DELETE
- LOB 字段读写

从其他数据源同步到 GBase 8s 时，DataY 会自动完成类型转换和 DDL 生成：

| 通用类型 | GBase 8s 类型 |
| --- | --- |
| 整数 | `SMALLINT` / `INTEGER` / `BIGINT` |
| 小数 | `DECIMAL` |
| 短字符串 | `VARCHAR`（≤255 字节） |
| 长字符串 | `LVARCHAR` / `TEXT` |
| 二进制 | `BYTE` |
| 时间 | `DATETIME YEAR TO FRACTION(5)` |

建表、主键、字段长度都会按 GBase 8s 的语法生成。

---

## 03 几个“看不见”的适配工作

真正费时间的，往往不是把驱动传上去，而是这些细节。

### BYTE 还是 BLOB？

GBase 8s 的 `BLOB` 属于智能大对象，需要目标库预先创建可用的 sbspace。默认实例往往没有配置，直接用 `BLOB` 建表，插入就会失败。

DataY 默认把二进制列映射为 `BYTE`，开箱即用，并且已经验证 1 MB 数据可以正常读写。

如果目标库已经配置了 sbspace，也可以手工把列类型改成 `BLOB`。

### MERGE 不支持 LOB 参数

GBase 8s 的 `MERGE` 语句不能直接绑定 `TEXT` / `BYTE` / `BLOB` 参数。

DataY 的处理方式是：

> 目标表包含 LOB 列时，自动退化为逐行 `UPDATE`，未命中再执行 `INSERT`。

对使用者来说不需要额外配置，`update` 模式仍然可以正常使用。

### 命名主键约束语法不同

标准 SQL 写法：

```sql
CONSTRAINT pk_orders PRIMARY KEY (id)
```

在 GBase 8s 上会报语法错误。正确写法是：

```sql
PRIMARY KEY (id) CONSTRAINT pk_orders
```

DataY 的自动建表已经按 GBase 8s 语法生成。

### 双引号标识符

GBase 8s 默认把未加引号的标识符折叠为小写。混合大小写的表名、字段名需要双引号，并且连接参数要带：

```text
DELIMIDENT=y
```

平台在需要时会自动补充该参数，quoted identifiers 的建表、读写也已经验证通过。

---

## 04 真实实例验证，不是“纸面支持”

这次适配没有只停留在单元测试。

我们使用 GBase 8s V8.8 真实实例做了端到端验证，覆盖：

- 连接与连通性测试
- owner / 表 / 字段元数据浏览
- 自动建表
- 多类型 CRUD
- 非 LOB 表的 `MERGE` UPSERT
- LOB 表的 `UPDATE + INSERT` 回退
- `DELETE`
- quoted identifiers

同时，相关单元测试和前端测试也全部通过。

这意味着，GBase 8s 不只是出现在数据源列表里，而是可以真正参与 DataY 的数据集成链路。

---

## 05 5 分钟接入 GBase 8s

### 第一步：准备驱动

上传 GBase 8s 官方 JDBC 驱动，推荐 3.6.5：

```text
gbasedbtjdbc_3.6.x.jar
```

驱动类：

```text
com.gbasedbt.jdbc.Driver
```

### 第二步：新建数据源

在 DataY 中选择 **GBase 8s**，填写：

- 主机
- 端口（默认 `9088`）
- 数据库名
- 用户名 / 密码

### 第三步：填写扩展参数

简易模式下填写实例名：

```text
GBASEDBTSERVER=gbase01
```

`DB_LOCALE` 和 `CLIENT_LOCALE` 默认使用 `zh_CN.utf8`。

### 第四步：测试连接

点击“测试连接”，通过后保存。

### 第五步：开始使用

- 在元数据树里浏览表结构；
- 在 SQL 查询里执行语句；
- 在 ETL 任务里把 GBase 8s 作为源端或目标端；
- 需要时开启自动建表。

---

## 06 当前能力边界

首版 GBase 8s 接入覆盖数据源管理、元数据浏览、SQL 查询、ETL 读写与自动建表。

需要注意：

- GBase 8s CDC 暂未接入，实时同步场景目前可以先使用 JDBC 增量同步；
- 二进制列默认使用 `BYTE`；如需 `BLOB`，目标库需要提前配置 sbspace；
- `update` 模式在目标表包含 LOB 列时使用逐行 `UPDATE + INSERT`，性能会低于普通 `MERGE`；
- JDBC 驱动需要与 GBase 8s 服务端版本匹配。

这些边界不会影响大多数“数据接入 + 批量同步 + 分析查询”的场景。

---

## 07 适合哪些场景？

- **国产数据库存量系统接入**：把 GBase 8s 的数据同步到分析库或数据湖；
- **GBase 8s 之间数据迁移**：跨实例、跨库同步；
- **业务库到数仓**：GBase 8s → DuckDB / Doris / ClickHouse；
- **多源汇总**：把 GBase 8s 与其他业务库统一接入 DataY；
- **轻量数据平台建设**：2 核 4G 也能跑通从接入到分析的完整链路。

---

## 08 写在最后

DataY 一直坚持一个很朴素的目标：

> 数据平台可以很小，功能不打折。

这次支持 GBase 8s，不只是一个数据源列表里多了一个名字，而是希望让使用国产数据库的团队，也能用更低的成本，把数据集成、建模、调度和分析跑起来。

如果你正在使用 GBase 8s，欢迎试试 DataY。

**GBase 8s 数据源，已经就绪。**

---

## DataY 轻量数据平台

DataY 是一套开源、轻量的一体化数据平台。一个 JAR、2 核 4G，就能跑通「数据集成 → 数据建模 → 数据开发 → 任务调度 → 数据应用」的完整链路。

- 数据集成：MySQL、PostgreSQL、Oracle、SQL Server、GBase 8s、Doris、ClickHouse、DuckDB、Trino 等数据源
- 数据湖：DuckLake、Apache Polaris（Iceberg REST Catalog）
- 任务调度：Cron、DAG、失败重试与暂停恢复
- 数据建模：维度、指标、分析看板
- AI 原生能力：AI SQL、ETL 设计助手、智能问数

产品首页：<http://datay.yuyuejia.com.cn/>  
在线体验：<http://datay-demo.yuyuejia.com.cn/>  
项目地址：<https://gitee.com/yuyuejia/datay>  
<https://github.com/yuyuejia/datay>
