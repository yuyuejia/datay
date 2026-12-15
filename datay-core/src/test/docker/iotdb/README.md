# Apache IoTDB 验证实例

IoTDB 由 Docker 一键启动，用于运行 IoTDB 表模型/树模型集成测试：

- `IotdbIntegrationTest`：2.0 表模型（连接、元数据、自动建表、写入、更新、删除/清表、按行 DELETE 校验）；
- `IotdbTreeIntegrationTest`：树模型（数据库/设备/测量点元数据、`CREATE ALIGNED TIMESERIES`、写入、清表、按行 DELETE、父/子设备直属测量点范围、INT64 边界值），可分别连接 1.3.7 或 2.0.10 服务端；
- `IotdbFlowIntegrationTest`：DuckDB 与 IoTDB 之间的端到端 ETL 流程（双向）；树模型用例使用 `header_map` 对齐时间列和完整路径列名，并验证缺少时间映射时覆盖写不会先清表。

## 启动

```bash
cd datay-core/src/test/docker/iotdb
docker compose up -d
```

- 2.0.10：`127.0.0.1:6667`，容器名 `datay-iotdb-2.0`；
- 1.3.7：`127.0.0.1:6668`，容器名 `datay-iotdb-1.3`；
- 默认账号：`root` / `root`。

> IoTDB 镜像默认 `dn_rpc_address=127.0.0.1`，从宿主机通过端口映射连接会失败。上面的
> `docker-compose.yml` 已在启动前把 `/iotdb/conf/iotdb-system.properties` 中的
> `dn_rpc_address` 改为 `0.0.0.0`。如果直接用 `docker run` 启动，需要同样修改配置并重启容器。

## 安装 JDBC 驱动

驱动不随平台预置，也不在测试 classpath 中。测试前从 Maven Central 下载与服务端匹配的完整包，放到对应驱动目录（`*.jar` 已被 `.gitignore` 忽略，不要提交）：

```text
datay-core/drivers/iotdb/default/iotdb-jdbc-2.0.10-jar-with-dependencies.jar
datay-core/drivers/iotdb_tree/default/iotdb-jdbc-1.3.7-jar-with-dependencies.jar
# 或树模型使用 2.0.10 驱动：
# datay-core/drivers/iotdb_tree/default/iotdb-jdbc-2.0.10-jar-with-dependencies.jar
```

同一个驱动目录只放一个版本的 jar，避免依赖冲突。驱动可以从
`https://repo1.maven.org/maven2/org/apache/iotdb/iotdb-jdbc/<version>/iotdb-jdbc-<version>-jar-with-dependencies.jar`
下载。客户端版本不应高于服务端版本；2.0.11+ 驱动要求 JDK 17。

表模型与树模型是两个独立数据源类型，各自加载驱动；同一进程可以同时使用不同版本（例如
2.0.10 表模型驱动 + 1.3.7 树模型驱动），连接池会为每个 Provider 固定自己的驱动类。

## 运行测试

测试类被 Surefire 默认排除，使用 `-Dtest=类名` 显式运行（在仓库根目录执行，JDK 17）：

```bash
# 2.0 表模型
IOTDB_IT_URL="jdbc:iotdb://127.0.0.1:6667?sql_dialect=table" \
  mvn -pl datay-core test -Dtest=IotdbIntegrationTest

# 2.0 树模型（drivers/iotdb_tree/default 放 2.0.10 驱动）
IOTDB_TREE_IT_URL="jdbc:iotdb://127.0.0.1:6667/" \
  mvn -pl datay-core test -Dtest=IotdbTreeIntegrationTest

# 1.3.7 树模型（drivers/iotdb_tree/default 换 1.3.7 驱动）
IOTDB_TREE_IT_URL="jdbc:iotdb://127.0.0.1:6668/" \
  mvn -pl datay-core test -Dtest=IotdbTreeIntegrationTest

# 端到端 ETL（DuckDB ↔ IoTDB，双向；同时开启两个变量时表/树用例都运行）
IOTDB_IT_URL="jdbc:iotdb://127.0.0.1:6667?sql_dialect=table" \
IOTDB_TREE_IT_URL="jdbc:iotdb://127.0.0.1:6667/" \
  mvn -pl datay-core test -Dtest=IotdbFlowIntegrationTest
```

可选环境变量：

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `IOTDB_IT_URL` | 无（未设置则跳过） | 表模型连接串，建议带 `sql_dialect=table` |
| `IOTDB_TREE_IT_URL` | 无（未设置则跳过） | 树模型连接串，例如 `jdbc:iotdb://127.0.0.1:6667/` |
| `IOTDB_IT_USER` / `IOTDB_IT_PASSWORD` | `root` / `root` | 表模型、端到端测试账号 |
| `IOTDB_TREE_IT_USER` / `IOTDB_TREE_IT_PASSWORD` | `root` / `root` | 树模型账号 |

## 清理

```bash
cd datay-core/src/test/docker/iotdb
docker compose down -v
```
