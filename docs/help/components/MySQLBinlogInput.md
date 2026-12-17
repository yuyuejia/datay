# MySQLBinlogInput 组件配置文档

## 组件概述

MySQLBinlogInput 是一个基于MySQL二进制日志（Binlog）的数据输入组件，专门用于实时捕获MySQL数据库的数据变更。该组件通过解析MySQL的Binlog日志，能够实时捕获INSERT、UPDATE、DELETE等数据变更操作，是构建实时数据同步、CDC（Change Data Capture）和流式ETL流程的核心组件。

## 核心特性

-  **实时数据变更捕获**: 实时监控MySQL数据库的数据变更
-  **支持多种事件类型**: 支持INSERT、UPDATE、DELETE、DDL等事件
-  **断点续传**: 只在事务提交（XID）或 DDL 之后记录安全位点，避免从事务中间恢复导致缺少 TABLE_MAP
-  **表选择与过滤**: 支持多选表进行同步，也保留基于数据库名和表名的正则表达式过滤
-  **事件合并优化**: 支持相邻相同类型事件的合并处理，提升性能

## 配置参数

### 必需参数

| 参数名 | 类型 | 必填 | 描述 | 示例 |
|--------|------|------|------|------|
| `datasource` | DatasourceInfo | ✅ | MySQL数据源连接信息 | 见数据源配置 |

### 可选参数

| 参数名 | 类型 | 必填 | 描述 | 示例 |
|--------|------|------|------|------|
| `binlogFile` | String | ❌ | 指定从哪个Binlog文件开始采集 | `"mysql-bin.000001"` |
| `binlogPosition` | Long | ❌ | 指定从Binlog文件的哪个位置开始采集 | `12345` |
| `databaseNamePattern` | String | ❌ | 数据库名过滤正则表达式 | `"test_.*"` |
| `tables` | String / Array | ❌ | 多选表配置，逗号分隔字符串或数组；非空时优先于 `tableNamePattern`，为空表示同步库下所有表 | `"user_info,order_main"` |
| `tableNamePattern` | String | ❌ | 表名过滤正则表达式（兼容旧配置，未选择表时生效） | `"user.*"` |
| `serverId` | Long | ❌ | 伪装从库的 server-id，默认 `1000`，多个任务连接同一实例时需保证唯一 | `1001` |
| `snapshot` | Boolean | ❌ | 首次运行（无断点）时先读取历史全量数据，再启动增量同步，默认 `false` | `true` |
| `snapshotFetchSize` | Integer | ❌ | 快照分批大小，默认 `10000` | `5000` |
| `includeEventMeta` | Boolean | ❌ | 是否在增量数据行中追加 `_event_type`（INSERT/UPDATE/DELETE）和 `_timestamp`（Binlog 事件时间，毫秒），默认 `false`；快照行仅追加 `_event_type`；FlowFile 属性始终保留 | `true` |
| `reconnectMaxAttempts` | Integer | ❌ | 连续重连失败的最大次数，超过后任务失败，默认 `5`；`0` 表示不重连 | `5` |
| `reconnectIntervalMs` | Long | ❌ | 两次重连之间的等待时间（毫秒），默认 `3000` | `3000` |

> 开启 `snapshot` 后，快照读取范围与增量同步范围一致：库由 `databaseNamePattern` 控制（为空回退数据源 schema），表优先由 `tables` 控制，未选择表时回退到 `tableNamePattern`，两者都为空表示同步库下所有表；范围外的表不会被读取。

> `tables` 中显式选择的表不存在时，任务会在启动阶段直接失败并列出缺失表名，不会静默跳过。

> DDL 的库过滤优先使用 SQL 中显式限定的库名，未限定时才回退到 `USE` 指定的默认库。例如 `USE hk_test; ALTER TABLE hk_dba.t ...` 会按 `hk_dba` 判断是否匹配 `databaseNamePattern`。

> 快照读取不使用跨表单事务，单个表/分区读取完成后即释放事务。组件并发数 `parallelism > 1` 时，会优先按单列主键把表切分为多个区间并发读取；没有可用单列主键时按整表读取。实际并发线程数不超过 `10`。

> 开启 `includeEventMeta` 后，增量 INSERT/UPDATE/DELETE 数据行会追加 `_event_type` 和 `_timestamp`（使用 Binlog 事件头时间，不额外生成），并同步扩展表元数据供下游自动建表；快照数据不是 Binlog 事件，没有对应事件时间，因此快照行只追加 `_event_type=INSERT`。若源表已有同名字段，则保留源值不覆盖。

## 数据源配置 (DatasourceInfo)

MySQLBinlogInput 使用标准的 DatasourceInfo 对象配置MySQL数据源连接：

```json
{
  "type": "mysql",
  "url": "jdbc:mysql://localhost:3306/testdb",
  "username": "root",
  "password": "password",
  "dbschema": "testdb"
}
```

**重要配置要求**:
- MySQL必须开启Binlog功能
- 需要配置`binlog_format=ROW`模式
- 需要`REPLICATION SLAVE`权限

## 配置示例

### 示例1: 基础配置（从当前位置开始）

```json
{
  ".id": "mysql-binlog-input",
  ".name": "MySQLBinlogInput",
  "datasource": {
    "type": "mysql",
    "url": "jdbc:mysql://127.0.0.1:3306/source_db",
    "username": "binlog_user",
    "password": "password",
    "dbschema": "source_db"
  }
}
```

### 示例2: 指定起始位置

```json
{
  ".id": "mysql-binlog-input",
  ".name": "MySQLBinlogInput",
  "datasource": {
    "type": "mysql",
    "url": "jdbc:mysql://localhost:3306/testdb",
    "username": "root",
    "password": "password",
    "dbschema": "testdb"
  },
  "binlogFile": "mysql-bin.000123",
  "binlogPosition": 456789
}
```

### 示例3: 表级过滤配置

```json
{
  ".id": "mysql-binlog-input",
  ".name": "MySQLBinlogInput",
  "datasource": {
    "type": "mysql",
    "url": "jdbc:mysql://localhost:3306/production",
    "username": "binlog_user",
    "password": "password",
    "dbschema": "production"
  },
  "databaseNamePattern": "prod_.*",
  "tables": "user_info,order_main"
}
```

### 示例4: 旧配置兼容（表名正则）

```json
{
  ".id": "mysql-binlog-input",
  ".name": "MySQLBinlogInput",
  "databaseNamePattern": "production",
  "tableNamePattern": "user_.*|order_.*"
}
```

> 同时配置 `tables` 和 `tableNamePattern` 时，以 `tables` 为准。

## 工作原理

### Binlog采集流程

1. **连接MySQL**: 使用配置的数据源信息连接MySQL服务器
2. **Binlog订阅**: 订阅MySQL的Binlog流
3. **事件解析**: 实时解析Binlog事件，转换为标准事件格式
4. **事件过滤**: 根据配置的数据库和表名模式进行过滤
5. **事件处理**: 将事件发送到下游组件或进行合并优化
6. **状态保存**: 只记录事务提交（XID）或 DDL 之后的安全位点，支持断点续传。
   行事件本身处于事务中间，不会作为恢复位点。

### 事件合并机制

为了提高处理效率，组件实现了事件合并机制：

- **合并条件**: 相邻的相同类型事件（INSERT/UPDATE/DELETE）
- **合并范围**: 同一数据库、同一表、相同操作类型
- **最大合并数**: 10,000条记录
- **自动刷新**: 达到最大合并数或事件类型变化时自动刷新

### 连接异常与重连

- **初始连接失败**或**同步过程中通信中断**时，组件不会直接结束任务，而是按
  `reconnectIntervalMs` 的间隔自动重连；重连后回到最近的事务边界（XID/DDL 位点）继续采集，
  避免从事务中间恢复导致缺少 TABLE_MAP。
- 连续失败次数超过 `reconnectMaxAttempts`（默认 `5`）后，组件抛出异常，ETL 任务状态变为
  `FAILED`，不会出现“连接已断开但任务显示成功”的情况。
- 手动停止任务属于正常停止，不会触发重连。
- 单次连接稳定运行超过 10 秒后，下一次断线会重新累计连续失败次数，避免长期运行中的偶发
  断线直接耗尽重试次数。

> 任务级重试（Job 的 `retryCount`）与组件级重连是两层机制：组件重连耗尽后任务先变为
> `FAILED`，是否再次整体重试仍由任务的重试配置决定。

> **大事务与中途停止**：如果事务执行到一半任务被停止，重启后会从最近的事务边界重新读取该事务。
> 目标端已经写入的部分 INSERT 可能再次下发并触发主键冲突；当前行为是让任务失败（可见错误），
> 而不是静默跳过剩余数据。需要自动恢复时，目标端应具备幂等写入能力或人工处理后重新初始化。

## 性能优化建议

### 1. MySQL服务器配置

```sql
-- 确保开启Binlog
SET GLOBAL log_bin = ON;

-- 设置ROW模式（必需）
SET GLOBAL binlog_format = 'ROW';

-- 设置Binlog保留时间
SET GLOBAL binlog_expire_logs_seconds = 2592000; -- 30天

-- 授予必要的权限
GRANT REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO 'binlog_user'@'%';
```

## 使用场景

### 1. 实时数据同步

将MySQL的数据变更实时同步到其他数据存储系统（如Elasticsearch、Redis、数据仓库等）。

### 2. 微服务数据变更通知

在微服务架构中，通过Binlog捕获数据变更，发布到消息队列供其他服务消费。

## 故障排除

### 常见问题及解决方案

**问题1: 连接MySQL失败**
- 检查MySQL服务器是否正常运行
- 验证用户名密码是否正确
- 确认网络连接是否通畅

**问题2: 权限不足**
- 确保用户具有`REPLICATION SLAVE`和`REPLICATION CLIENT`权限
- 确认Binlog功能已开启

**问题3: 位点对应的 Binlog 文件已被清理**
- 任务会按 `reconnectMaxAttempts` 重连，仍无法找到 Binlog 文件时任务失败，不会静默卡住。
- 处理方式：增大 `binlog_expire_logs_seconds` 保留时间；必要时重新初始化同步（重新做快照）。

**问题4: 提示缺少 TABLE_MAP / 位点不在事务边界**
- 通常来自旧版本状态文件保存了事务中间的位点，或手工把位点改到了行事件中间。
- 新版本只保存 XID/DDL 之后的事务边界；如果遇到此错误，请回退到上一个事务边界，或清理状态重新初始化。
- 大事务中途停止后重启会从最近事务边界重放，目标端重复 INSERT 可能报主键冲突，属于当前可接受的可见失败行为。

---

*本文档基于 MySQLBinlogInput 组件 v1.0 版本编写*
