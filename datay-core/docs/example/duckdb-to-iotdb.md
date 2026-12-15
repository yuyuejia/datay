# DuckDB 同步到 Apache IoTDB

本文示例把 DuckDB 源表通过通用 ETL 组件写入 Apache IoTDB，分别演示 2.0 表模型和 1.3.x/2.0.x 树模型。

## 前提

- DataY 使用 JDK 17+、Maven 3.6+。
- 在数据源页面「JDBC 驱动」上传与服务端版本匹配的 `iotdb-jdbc-<version>-jar-with-dependencies.jar`：
  - 表模型（类型 `IOTDB`）：上传到 `drivers/iotdb/default/`，支持 2.0.10–2.0.12；
  - 树模型（类型 `IOTDB_TREE`）：上传到 `drivers/iotdb_tree/default/`，支持 1.3.0–1.3.7（实测 1.3.7）与 2.0.10–2.0.12。
- 客户端版本不应高于服务端版本。IoTDB 2.0.11+ 驱动要求 JDK 17。
- 数据库通过数据源的「默认Schema」指定，不写入连接 URL。目标数据库和表由 DataY 在首次写入时自动创建（树模型自动创建对齐时间序列；表模型自动创建表，除时间列外的列都生成为 FIELD）。

启动本地 IoTDB 验证实例可参考
[`datay-core/src/test/docker/iotdb/README.md`](../../src/test/docker/iotdb/README.md)。

## 准备 DuckDB 源表

```sql
CREATE TABLE main.iotdb_flow_src (
  ts TIMESTAMP,
  s1 DOUBLE,
  s2 INTEGER,
  label VARCHAR
);
INSERT INTO main.iotdb_flow_src VALUES
  (TIMESTAMP '2026-01-01 00:00:00', 1.5, 10, 'first'),
  (TIMESTAMP '2026-01-01 00:00:01', 2.5, 20, 'second');
```

## 同步到 IoTDB 2.0 表模型

```json
{
  "units": [
    {
      ".id": "StreamJdbcInput",
      ".name": "StreamJdbcInput",
      "sourceId": {
        "url": "jdbc:duckdb:./target/iotdb-flow-src.duckdb",
        "driver": "org.duckdb.DuckDBDriver",
        "dbschema": "main"
      },
      "schema": "main",
      "table": "iotdb_flow_src"
    },
    {
      ".id": "StreamJdbcOutput",
      ".name": "StreamJdbcOutput",
      "sourceId": {
        "type": "IOTDB",
        "url": "jdbc:iotdb://127.0.0.1:6667?sql_dialect=table",
        "driver": "org.apache.iotdb.jdbc.IoTDBDriver",
        "username": "root",
        "password": "root",
        "dbschema": "datay_it_e2e"
      },
      "schema": "datay_it_e2e",
      "table": "meters_e2e",
      "model": "overwrite"
    }
  ],
  "connections": [
    { "sourceId": "StreamJdbcInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
  ],
  "version": "1.0.0"
}
```

运行：

```bash
java -jar datay-core/target/datay-core-*-jar-with-dependencies.jar task.json
```

目标表会按源表元数据自动建表：`ts TIMESTAMP TIME`、`s1 DOUBLE FIELD`、`s2 INT32 FIELD`、`label STRING FIELD`。
`overwrite` 使用 `DELETE FROM` 清表；`append`/`insert`/`update` 均写入 INSERT，相同时间戳会更新字段。
IoTDB 没有关系型主键，通用按行 `DELETE` 会被拒绝。

## 同步到 IoTDB 树模型（1.3.x / 2.0.x）

树模型中数据库是 `root.datay_it_e2e`，设备是 `d1`，源表列 `s1`、`s2`、`label` 映射为测量点，时间列固定目标名为 `time`。
由于源时间列名为 `ts`，需要配置 `header_map` 将源列 `ts` 映射到目标时间列 `time`：

```json
{
  "units": [
    {
      ".id": "StreamJdbcInput",
      ".name": "StreamJdbcInput",
      "sourceId": {
        "url": "jdbc:duckdb:./target/iotdb-flow-src.duckdb",
        "driver": "org.duckdb.DuckDBDriver",
        "dbschema": "main"
      },
      "schema": "main",
      "table": "iotdb_flow_src"
    },
    {
      ".id": "StreamJdbcOutput",
      ".name": "StreamJdbcOutput",
      "sourceId": {
        "type": "IOTDB_TREE",
        "url": "jdbc:iotdb://127.0.0.1:6667/",
        "driver": "org.apache.iotdb.jdbc.IoTDBDriver",
        "username": "root",
        "password": "root",
        "dbschema": "root.datay_it_e2e"
      },
      "schema": "root.datay_it_e2e",
      "table": "d1",
      "model": "overwrite",
      "header_map": [
        { "source": "ts", "target": "time" }
      ]
    }
  ],
  "connections": [
    { "sourceId": "StreamJdbcInput", "targetId": "StreamJdbcOutput", "sourcePort": 0 }
  ],
  "version": "1.0.0"
}
```

首次写入会执行 `CREATE ALIGNED TIMESERIES root.datay_it_e2e.d1(s1 DOUBLE, s2 INT32, label TEXT)`。
树模型 `overwrite` 使用 `DELETE FROM root.datay_it_e2e.d1.*`（只清理直属测量点；1.3.x/2.0.x 中不带通配符的
`DELETE FROM root.datay_it_e2e.d1` 不会删除数据）；通用按行 `DELETE` 同样会被拒绝。

> 树模型作为**源**读取时，`SELECT *` 返回的列名是完整时间序列路径（如 `root.datay_it_e2e.d1.s1`），
> 目标库写入时请用输出组件的 `header_map` 把这些源列分别映射到目标列。更多限制见
> [数据源管理 · Apache IoTDB 连接说明](../../../docs/help/guide/datasource.md#apache-iotdb-连接说明)。
