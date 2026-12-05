# FtpInput FTP 文件输入组件配置文档

## 组件概述

`FtpInput` 从 FTP / FTPS 服务器读取文件，支持按目录、精确文件名或正则批量匹配，下载后交给 DuckDB 解析为 JSON 行数据并发送到下游。

适用场景：

- 定时从合作方 FTP 目录拉取 CSV / Excel / Parquet / JSON / 文本文件；
- 按文件名正则批量读取一批业务文件，例如 `^orders_.*\.csv$`；
- 按日期目录或日期文件前缀动态读取当天/历史文件；
- 下游直接接 `StreamJdbcOutput`、`DuckDBWrite` 等写入组件。

支持的格式：

| 格式 | 说明 |
| --- | --- |
| CSV / TSV | 支持自定义分隔符、表头、GBK 等非 UTF-8 编码转换 |
| Excel | 仅支持 `.xlsx`，首次使用时 DuckDB 会安装 `excel` 扩展 |
| Parquet | DuckDB 原生读取 |
| JSON / JSONL | 使用 DuckDB `read_json_auto` 自动推断字段 |
| 文本文件 | `.txt` / `.text` / `.log` 按行解析，每行输出为 `content` 字段，空行跳过 |

每个匹配文件独立输出，FlowFile 会携带 `_fileName`、`_remotePath`、`_filePath`、`_fileSize`、`_fileLastModified` 等属性。

## 配置参数说明

### 基础配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `.id` | String | 是 | - | 组件唯一标识符 |
| `.name` | String | 是 | - | 组件名称，固定为 `FtpInput` |
| `protocol` | String | 否 | `FTP` | `FTP` 或 `FTPS` |
| `host` | String | 是 | - | FTP 主机 |
| `port` | Number | 否 | `21` | FTP 端口；FTPS 隐式模式通常为 `990` |
| `username` | String | 否 | - | 用户名；留空使用匿名登录 |
| `password` | String | 否 | - | 密码 |
| `remoteDir` | String | 是 | `/` | 远程目录，支持动态参数 |
| `matchMode` | String | 否 | `ALL` | `ALL` 全部文件 / `NAME` 精确文件名 / `REGEX` 正则批量 |
| `fileName` | String | 条件必填 | - | `matchMode=NAME` 时填写，支持动态参数 |
| `fileRegex` | String | 条件必填 | - | `matchMode=REGEX` 时填写，Java 正则，支持动态参数 |
| `recursive` | Boolean | 否 | `false` | 是否递归子目录；递归时正则匹配相对路径 |
| `fileFormat` | String | 否 | `auto` | `auto` / `csv` / `excel` / `parquet` / `json` / `text`；文本文件按行输出为 `content` 字段 |
| `csvDelimiter` | String | 否 | `,` | CSV 分隔符，支持输入 `\t` |
| `csvHasHeader` | Boolean | 否 | `true` | CSV 首行是否作为表头 |
| `excelSheet` | String | 否 | - | Excel sheet 名称，留空读取第一个 |

### 高级配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
| --- | --- | --- | --- | --- |
| `controlEncoding` | String | 否 | `UTF-8` | FTP 控制通道编码，用于中文目录/文件名 |
| `passiveMode` | Boolean | 否 | `true` | 是否使用被动模式 |
| `ftpsImplicit` | Boolean | 否 | `false` | FTPS 是否使用隐式 TLS |
| `trustAllCerts` | Boolean | 否 | `false` | FTPS 是否信任所有证书，自签名环境可开启 |
| `connectTimeout` | Number | 否 | `30000` | 连接超时，毫秒 |
| `readTimeout` | Number | 否 | `60000` | 读取超时，毫秒 |
| `failWhenNoMatch` | Boolean | 否 | `false` | 未匹配到文件时是否让任务失败 |
| `fileEncoding` | String | 否 | `UTF-8` | 文件内容编码；非 UTF-8 的 CSV / JSON 会先转换为 UTF-8 |
| `batchSize` | Number | 否 | `10000` | 每批向下游发送的记录数 |

## 匹配规则

- `ALL`：读取目录下所有非目录文件；
- `NAME`：只读取文件名完全相同的文件；
- `REGEX`：使用 Java 正则匹配，`find()` 语义，支持一次匹配多个文件；
- 未开启递归时，正则只匹配文件名；
- 开启递归时，正则匹配相对于 `remoteDir` 的路径，例如 `nested/.*\.csv$`；
- 文件按相对路径排序后依次处理，保证执行顺序稳定。

## 动态参数

`remoteDir`、`fileName`、`fileRegex` 支持动态参数，每次任务执行时解析。

常用时间参数：

| 表达式 | 说明 |
| --- | --- |
| `#{NOW + 0d, yyyyMMdd}` | 当前日期，例如 `20261205` |
| `#{NOW - 1d, yyyyMMdd}` | 昨天日期，例如 `20261204` |
| `#{NOW - 1d, yyyy-MM-dd}` | 昨天日期，例如 `2026-12-04` |
| `#{NOW - 1d, yyyyMMddHHmmss}` | 昨天当前时刻 |
| `#{JOB_CODE}` | 任务编码 |
| `#{JOB_INSTANCE_CODE}` | 任务实例编码 |

示例：

```text
remoteDir  = /data/orders/#{NOW - 1d, yyyyMMdd}
fileName   = orders_#{NOW - 1d, yyyyMMdd}.csv
fileRegex  = ^orders_#{NOW - 1d, yyyyMMdd}_.*\.csv$
```

如果参数无法解析，任务会直接失败并提示未解析的参数，避免误读错误目录。

## 配置示例

按正则批量读取订单 CSV：

```json
{
  ".id": "ftp_orders",
  ".name": "FtpInput",
  "protocol": "FTP",
  "host": "192.168.1.10",
  "port": 21,
  "username": "etl",
  "password": "******",
  "remoteDir": "/data/orders",
  "matchMode": "REGEX",
  "fileRegex": "^orders_.*\\.csv$",
  "recursive": false,
  "fileFormat": "auto",
  "csvHasHeader": true,
  "batchSize": 10000
}
```

## 完整任务片段

```json
{
  "units": [
    {
      ".id": "ftp_orders",
      ".name": "FtpInput",
      "host": "192.168.1.10",
      "port": 21,
      "username": "etl",
      "password": "******",
      "remoteDir": "/data/orders",
      "matchMode": "REGEX",
      "fileRegex": "^orders_.*\\.csv$",
      "fileFormat": "csv",
      "csvHasHeader": true
    },
    {
      ".id": "mysql_orders",
      ".name": "StreamJdbcOutput",
      "datasource": {
        "url": "jdbc:mysql://127.0.0.1:3306/demo",
        "driver": "com.mysql.cj.jdbc.Driver",
        "username": "root",
        "password": "******",
        "dbschema": "demo"
      },
      "table": "orders",
      "schema": "demo",
      "model": "append"
    }
  ],
  "connections": [
    { "sourceId": "ftp_orders", "targetId": "mysql_orders" }
  ]
}
```

## 注意事项

- 组件会将文件先下载到本地临时目录，再交给 DuckDB 解析；大文件需要预留足够的临时磁盘空间。
- `.xls` 旧版 Excel 不支持，请先另存为 `.xlsx`。
- FTPS 默认使用显式 TLS；使用隐式 TLS 时请将端口改为 `990` 并开启 `ftpsImplicit`。
- 调试运行时只读取采样行数。
- 源组件开启并发时，匹配文件会按 `workerIndex` 取模分配，避免多个线程重复读取同一文件。
- 组件本身不记录已读文件状态；定时任务建议使用带日期的目录与正则，避免重复读取历史文件。
