# Vertica 验证实例

Vertica 通过 Docker 启动，用于运行 `VerticaIntegrationTest` 端到端测试。测试覆盖：

- 连接与连通性测试（`jdbc:vertica://127.0.0.1:5433/VMart`）
- schema / 表 / 字段元数据浏览，主键、精度、注释回读
- 自动建表（Vertica 方言，复用 PostgreSQL 风格类型映射）与 `COMMENT ON`
- INSERT、参数化查询、DELETE
- `update`（UPSERT）写入模式明确报错（Vertica 不支持 `ON CONFLICT`）
- `StreamJdbcOutput` ETL 写入：append / overwrite（TRUNCATE）/ delete，目标表不存在时自动建表
- `StreamJdbcInput -> StreamJdbcOutput` 完整 ETL 同步：Vertica → DuckDB
- SMALLINT / BIGINT / NUMERIC / DOUBLE PRECISION / VARCHAR / TEXT / BOOLEAN / DATE / TIMESTAMP 类型写入回读

## 镜像说明

Vertica 官方已下线单机版社区镜像（`vertica/vertica-ce` / `opentext/vertica-ce`），
目前 Docker Hub 只保留面向 Kubernetes 的 `opentext/vertica-k8s` 镜像。
24.4 及之后的镜像切换到 vclusterops 部署方式，不再内置 sshd / sudo，无法直接用 `admintools`
单机建库；因此这里选用仍采用 admintools 部署方式的 `23.4.0-0` 镜像。
该镜像已经通过 `install_vertica --license CE` 完成安装并内置 CE 授权，但不会自动创建数据库；
本目录通过 `entrypoint.sh` 补齐单节点初始化：启动 sshd、创建数据库、启动数据库并保持容器运行。

镜像仅提供 `linux/amd64`，Apple Silicon 上需要 Docker Desktop 开启 Rosetta / 模拟运行。

## 启动

```bash
cd datay-core/src/test/docker/vertica
docker compose up -d
```

首次启动需要创建数据库，健康检查最长等待 2 分钟：

```bash
docker compose ps
docker compose exec vertica /opt/vertica/bin/vsql -U dbadmin -w Datay123456 -d VMart -c "SELECT version();"
```

默认账号：`dbadmin` / `Datay123456`，端口 `5433`，数据库 `VMart`，默认 schema `public`。

如果拉取镜像较慢，可以替换为可达的 Docker Hub 镜像代理，例如：

```bash
docker pull docker.1ms.run/opentext/vertica-k8s:23.4.0-0
docker tag docker.1ms.run/opentext/vertica-k8s:23.4.0-0 opentext/vertica-k8s:23.4.0-0
```

## 驱动

Vertica JDBC 驱动不随平台预置，需要放到 `drivers/vertica/default/`。驱动版本建议与服务端一致：

```bash
mkdir -p datay-core/drivers/vertica/default
curl -L -o datay-core/drivers/vertica/default/vertica-jdbc-24.4.0-0.jar \
  https://maven.aliyun.com/repository/public/com/vertica/jdbc/vertica-jdbc/24.4.0-0/vertica-jdbc-24.4.0-0.jar
```

> 通过 Web 页面运行平台时，驱动需上传到运行目录的 `drivers/vertica/default/`；通过 Maven 运行集成测试时，
> 测试进程工作目录是 `datay-core`，因此使用 `datay-core/drivers/vertica/default/`。两处可以同时放一份。

## 运行测试

```bash
cd /path/to/datay
JAVA_HOME="$(/usr/libexec/java_home -v 17)" \
VERTICA_IT_URL="jdbc:vertica://127.0.0.1:5433/VMart" \
VERTICA_IT_USER="dbadmin" \
VERTICA_IT_PASSWORD="Datay123456" \
mvn -pl datay-core test -Dtest=VerticaIntegrationTest
```

可选环境变量：

| 变量 | 默认值 | 说明 |
|------|--------|------|
| `VERTICA_IT_URL` | 无（未设置则跳过） | 连接串 |
| `VERTICA_IT_USER` | `dbadmin` | 用户名 |
| `VERTICA_IT_PASSWORD` | `Datay123456` | 密码 |

## 平台验证

启动 Web 平台后，可通过接口验证数据源、元数据、SQL 查询与 ETL 同步：

```bash
TOKEN=$(curl -s -X POST http://localhost:8080/api/authenticate \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin","rememberMe":false}' \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["id_token"])')

# 1. 上传驱动
curl -s -X POST http://localhost:8080/api/drivers/vertica/upload \
  -H "Authorization: Bearer $TOKEN" \
  -F "files=@drivers/vertica/default/vertica-jdbc-24.4.0-0.jar"

# 2. 创建数据源
curl -s -X POST http://localhost:8080/api/data-sources \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"name":"本地Vertica","type":"VERTICA","url":"jdbc:vertica://127.0.0.1:5433/VMart","username":"dbadmin","password":"Datay123456","dbschema":"public"}'

# 3. SQL 查询
curl -s -X POST http://localhost:8080/api/data-sources/<id>/query \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT 1"}'
```

ETL 同步可在页面「数据集成 / 数据同步」中创建任务，或在集成测试中通过
`StreamJdbcInput -> StreamJdbcOutput` 直接验证（见 `streamJdbcInputSyncsVerticaToDuckDB`）。

## 清理

```bash
cd datay-core/src/test/docker/vertica
docker compose down -v
```
