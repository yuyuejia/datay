# DuckDB 扩展离线包

DataY 的多个能力依赖 DuckDB 扩展。扩展默认在**真正使用时**按需安装：

1. 先查找本地离线包；
2. 本地不存在时，再回退到 DuckDB 官方扩展仓库联网下载。

应用启动时不会批量安装扩展，也不会因为某个扩展缺失而阻断启动。

## 使用的扩展

| 扩展（官方文件名） | 用途 |
| --- | --- |
| `httpfs` | S3 / HTTP(S) 读写 |
| `iceberg` | Apache Polaris / Iceberg REST Catalog |
| `avro` | 读取 Iceberg manifest |
| `ducklake` | DuckLake |
| `mysql_scanner` | ATTACH MySQL |
| `postgres_scanner` | ATTACH PostgreSQL |
| `sqlite_scanner` | ATTACH SQLite |
| `excel` | `read_xlsx` / Excel 文件读取 |
| `quack` | Quack 远程协议 |

`parquet`、`json`、`icu`、`core_functions` 由 DuckDB 静态内置，无需安装。

## 下载离线包

使用 `tools/FetchDuckDbExtensions.java` 下载全部平台、全部扩展：

```bash
java tools/FetchDuckDbExtensions.java \
  --version 1.5.6 \
  --platforms all \
  --out ./duckdb-extensions
```

只下载 Linux 服务器需要的平台：

```bash
java tools/FetchDuckDbExtensions.java \
  --version 1.5.6 \
  --platforms linux-amd64,linux-arm64
```

只下载部分扩展：

```bash
java tools/FetchDuckDbExtensions.java \
  --version 1.5.6 \
  --platforms all \
  --extensions httpfs,iceberg,ducklake,excel
```

脚本支持 `mysql` / `postgres` / `sqlite` 别名，会自动转换为官方文件名。

生成后的目录结构：

```text
duckdb-extensions/
├── manifest.json
├── README.md
└── v1.5.6/
    ├── osx_amd64/
    ├── osx_arm64/
    ├── linux_amd64/
    ├── linux_arm64/
    └── windows_amd64/
        ├── httpfs.duckdb_extension.gz
        ├── iceberg.duckdb_extension.gz
        ├── avro.duckdb_extension.gz
        ├── ducklake.duckdb_extension.gz
        ├── mysql_scanner.duckdb_extension.gz
        ├── postgres_scanner.duckdb_extension.gz
        ├── sqlite_scanner.duckdb_extension.gz
        ├── excel.duckdb_extension.gz
        └── quack.duckdb_extension.gz
```

目录中的版本号必须与运行环境的 `PRAGMA version` 一致，例如 `v1.5.6`。
平台名必须与 `PRAGMA platform` 一致，例如 `linux_amd64`、`osx_arm64`。

## 配置

默认从工作目录下的 `duckdb-extensions` 查找离线包。也可以通过配置或环境变量指定：

```yaml
datay:
  duckdb:
    extensions:
      dir: ${DATAY_DUCKDB_EXTENSIONS_DIR:./duckdb-extensions}
      fallback-remote: ${DATAY_DUCKDB_EXTENSIONS_FALLBACK_REMOTE:true}
```

对应环境变量：

```bash
export DATAY_DUCKDB_EXTENSIONS_DIR=/opt/datay/duckdb-extensions
# 内网环境可关闭联网回退
export DATAY_DUCKDB_EXTENSIONS_FALLBACK_REMOTE=false
```

查找顺序：

1. `datay.duckdb.extensions.dir` / `DATAY_DUCKDB_EXTENSIONS_DIR`
2. 系统属性 `-Ddatay.duckdb.extensions.dir=...`
3. 工作目录下的 `./duckdb-extensions`
4. 运行 jar 所在目录下的 `duckdb-extensions`

同时兼容两种布局：

```text
<dir>/<version>/<platform>/<extension>.duckdb_extension.gz
<dir>/<platform>/<extension>.duckdb_extension.gz
```

## Docker 部署

把离线包目录挂载到容器内，并设置环境变量：

```bash
docker run \
  -v /opt/datay/duckdb-extensions:/app/duckdb-extensions:ro \
  -e DATAY_DUCKDB_EXTENSIONS_DIR=/app/duckdb-extensions \
  -e DATAY_DUCKDB_EXTENSIONS_FALLBACK_REMOTE=false \
  ...
```

## 行为说明

- 扩展已安装时直接跳过，不重复安装。
- 找到本地离线包时执行 `INSTALL '<本地文件>'`，由 DuckDB 解压并缓存到默认扩展目录。
- 本地离线包不存在时执行 `INSTALL <extension>`，由 DuckDB 从官方仓库下载。
- 本地离线包损坏导致安装失败时，默认会记录警告并尝试联网安装；设置
  `fallback-remote=false` 后则直接报错。
- `DATAY_DUCKDB_EXTENSIONS_FALLBACK_REMOTE=false` 适合严格内网环境，可以提供明确的缺失扩展提示。
- 离线包目录体积较大（全平台约 389MB），默认不提交 Git，请按需人工分发。
