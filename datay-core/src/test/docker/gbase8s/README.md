# GBase 8s 验证实例

GBase 8s 通过 Docker 启动，用于运行 `Gbase8sIntegrationTest` 端到端测试。测试覆盖：

- 连接与连通性测试（`jdbc:gbasedbt-sqli://127.0.0.1:19088/testdb:GBASEDBTSERVER=gbase01;...`）
- owner（schema）/ 表 / 字段元数据浏览，主键、`BYTE`、`TEXT`、`LVARCHAR` 回读
- 自动建表（GBase 8s 方言，含命名主键约束）
- BIGINT / DECIMAL / BOOLEAN / DATETIME / VARCHAR / LVARCHAR / TEXT / BYTE 类型写入回读
- INSERT、参数化查询、DELETE
- `StreamJdbcOutput` ETL 写入：目标表不存在时自动建表
- 非 LOB 表的 `update`（MERGE UPSERT）路径
- LOB 表的 `update` 回退路径（逐行 UPDATE + INSERT，因为 GBase 8s 的 MERGE 不支持 TEXT/BYTE/BLOB 参数）

## 镜像说明

使用社区镜像 `liaosnet/gbase8s:v8.8_3633x42_csdk_x64`。该镜像只提供 `linux/amd64`，
Apple Silicon 上需要 Docker Desktop 开启 Rosetta / 模拟运行。

> 实测 `v8.8_3633x21_csdk_x64` 在 Apple Silicon 上初始化会卡在共享内存阶段，
> 请使用 `v8.8_3633x42_csdk_x64` 或更新版本。

## 启动

```bash
cd datay-core/src/test/docker/gbase8s
docker compose up -d
```

也可以直接使用 `docker run`：

```bash
docker run -d \
  --name datay-gbase8s \
  --hostname gbase8s \
  --privileged=true \
  -p 19088:9088 \
  -e SERVERNAME=gbase01 \
  -e USERPASS='GBase123$%' \
  -e CPUS=2 \
  -e MEMS=2048 \
  -v gbase8s-data:/opt/gbase/data \
  docker.1ms.run/liaosnet/gbase8s:v8.8_3633x42_csdk_x64
```

首次启动需要解压并初始化数据文件，通常 30 秒到 2 分钟。查看日志：

```bash
docker logs -f datay-gbase8s
```

看到 `Start database as standard mode.` 后即可连接。默认账号：`gbasedbt` / `GBase123$%`，
端口 `19088`，数据库 `testdb`，owner 为 `gbasedbt`。

如果拉取镜像较慢，可以替换为可达的 Docker Hub 镜像代理，例如：

```bash
docker pull docker.1ms.run/liaosnet/gbase8s:v8.8_3633x42_csdk_x64
```

## 驱动

GBase 8s JDBC 驱动不随平台预置。推荐使用官方 3.6.5 驱动（驱动类 `com.gbasedbt.jdbc.Driver`）：

```bash
mkdir -p datay-core/drivers/gbase8s/default
curl -L -o datay-core/drivers/gbase8s/default/gbasedbtjdbc_3.6.5.218.jar \
  https://maven.aliyun.com/repository/public/com/gbasedbt/jdbc/3.6.5.218/jdbc-3.6.5.218.jar
```

> 通过 Web 页面运行平台时，驱动需上传到运行目录的 `drivers/gbase8s/default/`；
> 通过 Maven 运行集成测试时，测试进程工作目录是 `datay-core`，因此使用
> `datay-core/drivers/gbase8s/default/`。两处可以同时放一份。

## 运行测试

```bash
cd /path/to/datay
JAVA_HOME="$(/usr/libexec/java_home -v 17)" \
GBASE8S_IT_URL="jdbc:gbasedbt-sqli://127.0.0.1:19088/testdb:GBASEDBTSERVER=gbase01;DB_LOCALE=zh_CN.utf8;CLIENT_LOCALE=zh_CN.utf8" \
GBASE8S_IT_USER="gbasedbt" \
GBASE8S_IT_PASSWORD='GBase123$%' \
mvn -pl datay-core test -Dtest=Gbase8sIntegrationTest
```

可选环境变量：

| 变量 | 默认值 | 说明 |
|------|--------|------|
| `GBASE8S_IT_URL` | 无（未设置则跳过） | 连接串，需包含 `GBASEDBTSERVER` |
| `GBASE8S_IT_USER` | `gbasedbt` | 用户名 |
| `GBASE8S_IT_PASSWORD` | `GBase123$%` | 密码 |

## 跨库同步验证

`Gbase8sToTargetsIntegrationTest` 使用真实的 `ETLFlowTask` 验证：

```text
GBase 8s → DuckDB / Oracle / MySQL / PostgreSQL
```

覆盖源端读取、目标表自动建表、中文 / 数值 / 布尔 / 时间 / `TEXT` / `BYTE` 写入和 `NULL` 值。
目标库不可用时，对应测试会自动跳过。

测试默认连接以下本地实例：

| 目标 | 地址 | 账号 / 库 |
|------|------|-----------|
| DuckDB | `jdbc:duckdb:./target/gbase8s_to_duckdb_verify.duckdb` | 本地文件 |
| Oracle | `jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1` | `datay` / `datay123`，Schema `DATAY` |
| MySQL | `jdbc:mysql://127.0.0.1:13306/test` | `root` / `Datay@12345` |
| PostgreSQL | `jdbc:postgresql://127.0.0.1:15432/datay` | `datay` / `datay123`，Schema `public` |

```bash
cd /path/to/datay
JAVA_HOME="$(/usr/libexec/java_home -v 17)" \
mvn -pl datay-core test -Dtest=Gbase8sToTargetsIntegrationTest
```

> GBase 8s 源端仍使用 19088 端口和上方集成测试中的账号。

## 注意事项

- 二进制列默认建为 `BYTE`。`BLOB` 是智能大对象，需要目标库存在可用 sbspace；
  默认实例未创建 sbspace，直接使用 `BLOB` 会插入失败。
- `MERGE` 不支持 `TEXT` / `BYTE` / `BLOB` 参数。平台在目标表含 LOB 列时会自动
  退化为逐行 `UPDATE` + 缺失时 `INSERT`，集成测试覆盖了该路径。
- 命名主键约束使用 GBase 8s 语法 `PRIMARY KEY (...) CONSTRAINT name`，不要使用
  标准 SQL 的 `CONSTRAINT name PRIMARY KEY (...)`。

## 清理

```bash
cd datay-core/src/test/docker/gbase8s
docker compose down -v
```
