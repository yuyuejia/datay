# OracleCDCInput 组件配置文档

## 组件概述

OracleCDCInput 是一个基于 Oracle **日志挖掘（LogMiner / `DBMS_LOGMNR`）** 的实时数据输入组件，用于捕获 Oracle 数据库的数据变更。组件通过 JDBC 读取在线与归档重做日志，实时解析 `INSERT`、`UPDATE`、`DELETE` 事件，是构建实时数据同步、CDC（Change Data Capture）和流式 ETL 流程的核心输入组件。

组件无需部署 Debezium、GoldenGate、XStream 等额外组件，仅依赖数据库内置的 `DBMS_LOGMNR`。

## 核心特性

- **实时数据变更捕获**：基于 LogMiner 挖掘重做日志，秒级捕获数据变更
- **支持多种事件类型**：`INSERT`、`UPDATE`、`DELETE`
- **断点续传**：以已提交事务的最大 SCN 作为位点随数据流持久化，任务重启自动续采
- **表选择 / 表级过滤**：支持多选表同步，不选表时默认同步 schema 下所有表；同时保留基于表名的正则过滤（不区分大小写）以兼容旧配置
- **自动定位日志**：CDB/PDB 环境下自动发现所需日志，非 PDB 环境自动注册在线与归档日志
- **事件合并优化**：按表与事件类型合并，减少下游写入次数

## 前置要求

在源 Oracle 上需要满足：

```sql
-- 1. 开启归档模式（需要 SYSDBA，且需要重启数据库到 MOUNT 状态）
SHUTDOWN IMMEDIATE;
STARTUP MOUNT;
ALTER DATABASE ARCHIVELOG;
ALTER DATABASE OPEN;

-- 2. 开启补充日志（最小 + 全列，全列用于补全 UPDATE 的未变更列）
ALTER DATABASE ADD SUPPLEMENTAL LOG DATA;
ALTER DATABASE ADD SUPPLEMENTAL LOG DATA (ALL) COLUMNS;

-- 3. 采集账号授权（在目标 PDB / 非 CDB 库中执行）
GRANT LOGMINING TO <采集账号>;
GRANT SELECT ANY TRANSACTION TO <采集账号>;
GRANT EXECUTE ON SYS.DBMS_LOGMNR TO <采集账号>;
GRANT EXECUTE ON SYS.DBMS_LOGMNR_D TO <采集账号>;
GRANT SELECT ON SYS.V_$LOGMNR_CONTENTS TO <采集账号>;
GRANT SELECT ON SYS.V_$LOGMNR_LOGS TO <采集账号>;
GRANT SELECT ON SYS.V_$ARCHIVED_LOG TO <采集账号>;
GRANT SELECT ON SYS.V_$LOGFILE TO <采集账号>;
GRANT SELECT ON SYS.V_$LOG TO <采集账号>;
GRANT SELECT ON SYS.V_$DATABASE TO <采集账号>;
```

> CDB 环境下需在 `CDB$ROOT` 与目标 PDB 中分别开启补充日志，并在访问表的 PDB 中授权。

## 配置参数

### 必需参数

| 参数名 | 类型 | 必填 | 描述 |
|--------|------|------|------|
| `datasource` | DatasourceInfo | ✅ | Oracle 数据源连接信息 |
| `schema` / `schemaName` | String | ✅ | 采集的 schema（Oracle 中即用户），缺省取数据源的 `dbschema`，再缺省取用户名大写 |

### 可选参数

| 参数名 | 类型 | 必填 | 描述 | 示例 |
|--------|------|------|------|------|
| `tables` | String | ❌ | 选择同步的表，多个表名以逗号分隔；为空表示同步 schema 下所有表。非空时优先于 `tableNamePattern`；所选表不存在时任务直接失败 | `"CDC_DEMO,CUSTOMERS"` |
| `tableNamePattern` | String | ❌ | 表名过滤正则（兼容旧配置），仅在未配置 `tables` 时生效，为空表示采集 schema 下所有表，不区分大小写 | `"CDC_.*"` |
| `startScn` | Long | ❌ | 指定起始 SCN，为空表示从上次保存位点或当前 SCN 开始 | `2149300` |
| `pollIntervalMs` | Long | ❌ | 日志挖掘轮询间隔（毫秒），默认 `1000` | `500` |
| `snapshot` | Boolean | ❌ | 首次运行（无断点）时先读取历史全量数据，再启动增量同步，默认 `false` | `true` |
| `snapshotFetchSize` | Integer | ❌ | 快照分批大小，默认 `10000` | `5000` |
| `ignoreError` | Boolean | ❌ | 采集出错时是否仅记录日志而不中断任务，默认 `true` | `false` |

## 数据源配置 (DatasourceInfo)

```json
{
  "type": "oracle",
  "url": "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1",
  "driver": "oracle.jdbc.OracleDriver",
  "username": "datay",
  "password": "datay123",
  "dbschema": "DATAY"
}
```

## 配置示例

### 示例1：采集 schema 下全部表

```json
{
  ".id": "OracleCDCInput",
  ".name": "OracleCDCInput",
  "datasource": {
    "url": "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1",
    "username": "datay",
    "password": "datay123",
    "dbschema": "DATAY"
  },
  "schema": "DATAY"
}
```

### 示例2：选择多张表 + 指定轮询间隔

```json
{
  ".id": "oracle-cdc-input",
  ".name": "OracleCDCInput",
  "datasource": {
    "url": "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1",
    "username": "datay",
    "password": "datay123",
    "dbschema": "DATAY"
  },
  "schema": "DATAY",
  "tables": "CDC_DEMO,CUSTOMERS",
  "pollIntervalMs": 1000
}
```

> 未配置 `tables` 时才会回退到 `tableNamePattern`；两者都为空表示同步 schema 下所有表。选择组件为多选，不选择任何表即默认全部表。

### 示例3：按正则过滤（兼容旧配置）

```json
{
  ".id": "oracle-cdc-input",
  ".name": "OracleCDCInput",
  "datasource": {
    "url": "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1",
    "username": "datay",
    "password": "datay123",
    "dbschema": "DATAY"
  },
  "schema": "DATAY",
  "tableNamePattern": "CDC_DEMO|CUSTOMERS",
  "pollIntervalMs": 1000
}
```

### 示例4：从指定 SCN 开始

```json
{
  ".id": "oracle-cdc-input",
  ".name": "OracleCDCInput",
  "datasource": {
    "url": "jdbc:oracle:thin:@//127.0.0.1:1521/FREEPDB1",
    "username": "datay",
    "password": "datay123"
  },
  "startScn": 2149300
}
```

## 工作原理

1. **校验与解析**：校验数据库处于 `ARCHIVELOG` 模式并开启补充日志，解析采集表范围。
2. **建立挖掘会话**：在同一 JDBC 连接（同一 Oracle 会话）上完成 LogMiner 的开始、查询与结束；并设置 NLS 时间格式便于取值。
3. **注册日志并启动**：非 PDB 环境下按 SCN 区间注册在线与归档日志；PDB 环境下（不允许 `ADD_LOGFILE`）由 `START_LOGMNR` 自动定位所需日志。
4. **挖掘变更**：调用 `DBMS_LOGMNR.START_LOGMNR(STARTSCN, ENDSCN, OPTIONS => DICT_FROM_ONLINE_CATALOG + COMMITTED_DATA_ONLY)`，查询 `V$LOGMNR_CONTENTS`。
5. **取值与转换**：按表列定义使用 `DBMS_LOGMNR.MINE_VALUE` 提取前后镜像，数值按列 scale 规范化，时间转为 ISO-8601。
6. **事件下发**：转换为通用 CDC 事件（`BinlogEvent`）交给下游，事务以已提交的最大 SCN 作为位点。
7. **状态保存**：位点（`binlogPosition` = 已提交 SCN）随 FlowFile 持久化，任务重启自动续采。

## 连接异常与重连

- 采集连接中断时，组件按 `reconnectIntervalMs` 自动重连，并从安全低水位重放当前窗口；
- 连续失败次数超过 `reconnectMaxAttempts` 后任务失败，不会出现「连接已断开但任务显示成功」；

## 首次全量快照（snapshot）

开启 `snapshot=true` 后，组件首次运行（无历史断点、无 `snapshotDone` 标记）会：

1. 先获取当前 SCN 作为增量起点（保证快照窗口内的变更不丢）；
2. 对同步范围内的表（`tables` 选择的表，或未选择时按 `tableNamePattern` 匹配的表，均为空则整个 schema）做一次性全量读取，按 `INSERT` 事件分批下发；快照读取不使用跨表单事务，单个表/分区读取完成后即释放事务；
3. 再从上述 SCN 启动 LogMiner 增量同步；
4. 全量完成后写入 `snapshotDone` 状态，任务重启有断点或已完成快照时不会重复全量。

> 采用「简单一致性」策略：快照窗口内发生的变更会由 CDC 补放，存在少量重复的可能；对幂等写入或存量基本稳定的场景足够。

> 组件并发数 `parallelism > 1` 时，快照会优先按单列主键把表切分为多个区间并发读取；没有可用单列主键时按整表读取。实际并发线程数不超过 `10`。

## 与其它 CDC 的差异与限制

- **不支持 DDL**：LogMiner 数据挖掘仅发送数据变更（`INSERT/UPDATE/DELETE`），不发送 `ALTER TABLE` 等 DDL。
- **LOB 列**：`CLOB/BLOB/LONG/ROWID` 等类型暂不通过 `MINE_VALUE` 取值（会被忽略并告警），含此类列的表建议仅同步普通列或改用其它方式。
- **UPDATE 未变更列**：需开启 `SUPPLEMENTAL LOG DATA (ALL) COLUMNS`，否则未变更列可能缺失。
- **长事务**：跨越轮询窗口且提交较晚的长事务存在极小概率丢失，建议事务不要长时间持有；存量数据建议先做全量。
- **初始数据**：增量默认只捕获组件启动后的变更，存量数据请开启 `snapshot` 或另行全量同步。

## 故障排除

**问题：数据库未开启归档模式**
- 报错提示未开启 `ARCHIVELOG`，需以 SYSDBA 重启到 MOUNT 后执行 `ALTER DATABASE ARCHIVELOG`。

**问题：权限不足 / `DBMS_LOGMNR` 执行失败**
- 确认采集账号具备 `LOGMINING` 角色与 `SELECT ANY TRANSACTION` 权限，并在访问表所在容器（PDB）中授权。

**问题：PDB 中 `ORA-65040 不允许从可插入数据库内部执行此操作`**
- 新版组件已自动识别 PDB 并跳过 `ADD_LOGFILE`，由 `START_LOGMNR` 自动定位日志；请升级到最新版本。

**问题：`ORA-01289 cannot add duplicate logfile`（常被包装为 `ORA-00604` 递归 SQL + `ORA-06512`）**
- **根容器 / 非 CDB**：同一份重做日志同时以在线文件和归档文件出现，或同一日志组存在多个成员时，LogMiner 会判定日志重复。新版组件已按 `THREAD#/SEQUENCE#` 去重，并在每轮挖掘前清理残留的 LogMiner 会话；请升级到最新版本。
- **PDB（最常见）**：同一份归档日志被归档到多个目标（FRA 与 `LOG_ARCHIVE_DEST_n` 同时生效、Data Guard 备库归档等），同一个 `THREAD#/SEQUENCE#` 对应多个文件。PDB 内不允许 `ADD_LOGFILE`，`START_LOGMNR` 自动注册日志时会把副本重复注册，Oracle 抛出 `ORA-00604 + ORA-01289 + ORA-06512`，重试无法恢复。
  新版组件识别到该错误后会直接让任务失败，并在错误信息中列出重复的 `THREAD#/SEQUENCE#` 和处理方式，不再每秒重试刷日志。
- 现象识别：日志中同一条 `挖掘 SCN 区间 [起始, 结束] 失败` 反复出现，且**起始 SCN 不变、结束 SCN 持续增大**，说明每轮 `START_LOGMNR` 都失败、位点完全没有推进（旧版本会一直重试）；修复多副本后任务会从同一起始 SCN 追平，请确认该 SCN 之后的归档日志仍然保留，否则会转为 `ORA-01291`。
- 处理方式：
  1. **推荐**：清理重复的归档副本（`RMAN> CROSSCHECK ARCHIVELOG ALL; DELETE EXPIRED ARCHIVELOG ALL;`），或修正 `LOG_ARCHIVE_DEST_n` / FRA / Data Guard，确保每个 `THREAD#/SEQUENCE#` 只有一个有效副本；
  2. 若确需在根容器采集：组件会在根容器按 `THREAD#/SEQUENCE#` 去重后再注册日志，但要求采集账号为 common user，且目标表的元数据在根容器字典中可见。PDB 本地用户（如 `DATAY`）在根容器下不可见，不能直接改连根容器；
  3. 若重复来自备库归档，确认主库 `V$ARCHIVED_LOG` 中每份日志只保留一个副本。

**问题：`ORA-01291 missing log file` / 起始 SCN 早于最早可用日志**
- 日志切换瞬间可能短暂出现，组件会自动重试 3 次；持续缺失则直接失败而不是无限重试。
- 如果是任务停止时间过长、位点对应的归档日志已被清理，请补充归档日志并确认 `V$ARCHIVED_LOG` 覆盖位点；或重新初始化同步（必要时重新做快照）。
- 检查归档链路：`V$ARCHIVE_DEST_STATUS` 应为 `VALID`，`V$ARCHIVED_LOG` 应持续新增。若 `log_archive_dest_n` 为空且 `db_recovery_file_dest` 未配置，归档进程会进入 Stuck archiver（alert log 出现 `insufficient local LADs`），在线日志未归档，LogMiner 会报缺少日志；恢复归档目标后执行 `ALTER SYSTEM ARCHIVE LOG CURRENT`。

**问题：UPDATE 事件部分列为空**
- 开启全列补充日志：`ALTER DATABASE ADD SUPPLEMENTAL LOG DATA (ALL) COLUMNS;`。

**问题：任务重启后数据重复或缺失**
- 位点以已提交 SCN 持久化，保持数据源与 schema 配置稳定；长事务场景注意上述限制。

---

*本文档基于 OracleCDCInput 组件 v1.0 版本编写*
