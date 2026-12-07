# DataY 正式支持 Trino：一个入口，查询并同步你的湖仓数据

> 不搬数据，也能查；需要落库时，也能把 Trino 的结果同步到 DuckDB 或其他目标库。

---

## 01 数据分散，查询入口也需要统一

数据越来越多，系统却越来越分散。

Hive、Iceberg、MySQL、对象存储、数据集市……每多一个数据源，就多一套连接配置、多一套查询方式，也多一条需要维护的同步链路。

如果你也在面对这些问题，Trino 应该不陌生。它擅长把分散在不同系统中的数据统一到一个 SQL 入口里查询。

Trino 是一个分布式 SQL 查询引擎，核心能力是**跨数据源联合查询**。它可以在不移动数据的情况下，直接查询 Hive、Iceberg、关系型数据库、对象存储等多个数据源。

对于需要做湖仓分析、数据探索和临时取数的团队来说，Trino 往往是对外提供统一 SQL 入口的那一层。

但实际问题通常不止“能查”：

- 数据源怎么统一管理？
- Catalog、Schema、表结构怎么浏览？
- 查询结果怎么进入后续的数据处理流程？
- Trino 里的数据怎么同步到 DuckDB、数仓或业务库？

DataY 接入 Trino，解决的就是这些“查询之后”的问题。

---

## 02 DataY 为 Trino 做了什么？

### 标准 JDBC 接入，驱动自主上传

DataY 通过 Trino 官方 JDBC 驱动接入，数据源类型选择 `TRINO`，连接地址格式为：

```text
jdbc:trino://host:8080/catalog
```

也可以直接带上 Schema：

```text
jdbc:trino://host:8080/hive/default
```

其中：

- 默认端口：`8080`
- 驱动类：`io.trino.jdbc.TrinoDriver`
- 数据库 / Catalog：例如 `hive`、`iceberg`、`system`
- 默认 Schema：例如 `default`
- 用户名：Trino 用户名
- 密码：未启用认证时可以留空

JDBC 驱动不随平台预置。新建数据源时，上传与 Trino 服务端版本匹配的 `trino-jdbc-<version>.jar` 即可，上传后无需重启。

### 完整的 Catalog 元数据层级

Trino 的元数据不是传统的“库 → 表”两层结构，而是：

```text
catalog → schema → table → column
```

DataY 的元数据树严格按照这一层级展示。

你可以直接浏览：

- 当前 Trino 有哪些 Catalog
- 每个 Catalog 下有哪些 Schema
- 每个 Schema 下有哪些表
- 每张表有哪些字段、字段类型是什么

未显式选择 Catalog 时，平台会回退到连接的当前 Catalog，避免无意义地扫描全部 Catalog。

对于 `system` Catalog，也可以像普通 Catalog 一样浏览节点、查询等系统信息。

### SQL 查询与表预览

接入完成后，Trino 数据源可以直接在 DataY 中执行 SQL 查询。

日常的取数、预览、排查数据，不需要再切换到 Trino CLI 或其他客户端。

查询结果会以统一表格展示，字段名、字段类型和结果行数一目了然。

### ETL 读取与跨库同步

这是这次接入的重点能力之一。

DataY 的 ETL 任务可以直接把 Trino 作为源端，通过 `StreamJdbcInput` 组件读取数据，再交给下游组件处理或写入目标库。

常见链路包括：

```text
Trino → StreamJdbcInput → StreamJdbcOutput → DuckDB / 数仓
```

也支持在中间加入 SQL 转换、字段处理、路由等组件，组成更完整的数据处理流程。

对于跨库同步，DataY 会自动处理源表结构到目标库的建表语句和字段映射。目标表不存在时自动创建；写入模式支持全量覆盖、追加等场景。

### 复杂类型做了兼容处理

Trino 中常见 `ROW`、`ARRAY`、`MAP` 等复杂类型。

当这些数据跨库写入到不支持复杂类型的目标库时，DataY 会统一降级为 `VARCHAR`，避免因为类型不识别导致整个同步任务失败。

这让 Trino 的查询结果可以更顺畅地进入 DuckDB、关系型数据库等下游系统。

---

## 03 五步接入 Trino

在 DataY 中接入 Trino 很简单：

1. 打开「数据源」，新建数据源，类型选择 `Trino`
2. 上传与 Trino 版本匹配的 JDBC 驱动
3. 填写连接 URL，例如 `jdbc:trino://127.0.0.1:8080/tpch/tiny`
4. 填写 Catalog、Schema、用户名和密码
5. 点击「测试连接」，保存

保存后，就可以在数据查询页面浏览 Catalog、Schema、表和字段，也可以直接执行 SQL。

---

## 04 实测：Trino 数据同步到 DuckDB

我们使用 Docker 中的 Trino 482 做了一次完整验证。

环境信息：

- Trino 版本：`482`
- Catalog：`tpch`
- Schema：`tiny`
- 源表：`orders`
- 源表行数：`15000`
- 目标库：DuckDB
- 目标表：`main.trino_orders`

ETL 任务配置为：

```text
StreamJdbcInput（Trino tpch.tiny.orders）
        ↓
StreamJdbcOutput（DuckDB main.trino_orders，overwrite）
```

执行结果：

- 任务运行成功
- 目标表自动创建
- 同步行数：`15000`
- 重复运行后仍为 `15000` 行，覆盖写入正常
- 订单字段、金额、日期等数据与源端一致

这意味着，Trino 不再只是一个“查询入口”，它也可以成为 DataY 数据链路中的标准数据来源。

---

## 05 当前能力边界

首版 Trino 接入以**读取**为主，适合数据查询、元数据浏览和 ETL 读取。

需要注意：

- 作为 ETL 目标时，DataY 只生成标准 ANSI `CREATE TABLE`、`INSERT`、`DELETE`
- `UPSERT` 和 `REPLACE` 会明确报错
- 是否支持写入，取决于 Trino 底层 connector 的能力
- 如果需要复杂写入，建议使用 `SqlSink` 或 Trino 原生 SQL
- JDBC 驱动需要与 Trino 服务端版本匹配

这些边界不会影响绝大多数“查询 + 读取 + 同步”的场景。

---

## 06 写在最后

DataY 接入 Trino 后，湖仓数据可以更方便地进入统一的数据开发流程：

- 一个入口管理 Trino 数据源
- 一棵树浏览 Catalog、Schema、表和字段
- 一个页面执行 SQL 查询
- 一条 ETL 链路把 Trino 数据同步到 DuckDB 或其他目标库

如果你正在使用 Trino，或者正在寻找跨源查询与数据同步的轻量方案，现在可以在 DataY 中直接体验。

**Trino 数据源，已经就绪。**

---

## DataY 轻量数据平台

DataY 是一套开源、轻量的一体化数据平台。一个 JAR、2 核 4G，就能跑通「数据集成 → 数据建模 → 数据开发 → 任务调度 → 数据应用」的完整链路。

- 数据集成：MySQL、PostgreSQL、Oracle、SQL Server、Doris、ClickHouse、DuckDB、Trino 等数据源
- 数据湖：DuckLake、Apache Polaris（Iceberg REST Catalog）
- 任务调度：Cron、DAG、失败重试与暂停恢复
- 数据建模：维度、指标、分析看板
- AI 原生能力：AI SQL、ETL 设计助手、智能问数

产品首页：<http://datay.yuyuejia.com.cn/>  
在线体验：<http://datay-demo.yuyuejia.com.cn/>  
项目地址：<https://gitee.com/yuyuejia/datay>  
<https://github.com/yuyuejia/datay>
