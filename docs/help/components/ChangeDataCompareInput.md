# ChangeDataCompareInput 组件配置文档

## 组件概述

`ChangeDataCompareInput` 是一个变化量比对输入组件：按比对键读取源表与目标表，比较两端数据，并把差异输出为 CDC 风格的 `INSERT` / `UPDATE` / `DELETE` 事件。

它适合“先有目标表存量数据，再周期性比对并补齐变化量”的场景。源端是权威数据，目标端是待比对数据：

- 仅源端存在 → `INSERT`，数据为源端记录；
- 两端主键相同但字段不同 → `UPDATE`，数据为源端记录，`__before` 为目标端旧记录；
- 仅目标端存在 → `DELETE`，数据为目标端旧记录。

> 组件负责**计算并输出数据变化量**，数据变化量本身不直接写目标表，通常下游接 `StreamJdbcOutput`（`model=auto`，按 `_eventType` 分派 INSERT/UPDATE/DELETE）或 `SqlSink` 等写入组件；开启 DDL 比对时，结构变更 DDL 会由组件直接在目标端执行。

## 核心特性

- **双数据源**：源端、目标端各配置一个数据源和表；Schema 直接使用数据源选择器中选中的 Schema；
- **整库表比对**：源表留空时，自动比对源数据源所选 Schema 下所有基表，目标端按同名表匹配；
- **WHERE 过滤**：公共条件同时作用于源端和目标端；
- **空范围跳过**：源端和目标端在过滤范围内记录数都为 0 时直接跳过，不执行全量扫描；
- **CDC 格式输出**：输出 FlowFile 携带 `_eventType`、`_tableMetadata`、`_database`、`_table`、`_timestamp`，`UPDATE` 带 `__before`；
- **本地 DuckDB 比对**：源端、目标端并行装载到当前任务的本地 DuckDB 临时表，再执行 `FULL OUTER JOIN` 计算差异，避免 Java 侧逐行归并；
- **DDL 结构比对与自动执行**：默认关闭；开启后，目标表存在且目标方言受支持时先比较表结构差异，发现差异立即在目标端执行 DDL，再用最新结构继续数据比对；
- **按批输出**：默认每 1000 条变化量输出一个 FlowFile，可通过 `batchSize` 调整；
- **目标表不存在时**：按空表处理，源端全部记录输出 `INSERT`，表元数据使用源端字段并改写为目标库表名。

## 数据源配置

本组件使用两个标准 `DatasourceInfo`：

```json
{
  "sourceId": {
    "type": "mysql",
    "url": "jdbc:mysql://127.0.0.1:3306/source_db",
    "username": "root",
    "password": "password",
    "dbschema": "source_db"
  },
  "targetId": {
    "type": "mysql",
    "url": "jdbc:mysql://127.0.0.1:3307/target_db",
    "username": "root",
    "password": "password",
    "dbschema": "target_db"
  }
}
```

数据源类型由平台按连接信息解析，支持平台已接入的 JDBC 数据源。

Schema 在数据源选择弹窗中选择，保存后写入对应 `DatasourceInfo.dbschema`；组件不再单独配置源/目标 Schema，运行时直接使用该 Schema。数据源选择器要求同时选中 Schema，表选择器会基于该 Schema 列出表。

### 全表比对模式

`sourceTable` 可以留空。留空时：

- 组件读取源数据源所选 Schema 下的所有**基表**（不含视图），按表名排序后逐表比对；
- 每张源表按同名匹配目标数据源 Schema 下的目标表；
- 目标表不存在时，按空表处理并输出源端全部记录为 `INSERT`；
- 此时 `targetTable` 配置会被忽略；如需逐表指定不同目标表，请填写 `sourceTable`；
- 目标端多出的表不会处理，以源端 Schema 下的表为准；
- `where`、`keyColumns`、`compareColumns` 会对所有表生效。建议全表模式下将 `keyColumns` 和 `compareColumns` 留空，让每张表使用自身主键和全部字段；如指定了公共键/字段，所有表都必须满足。

## 配置参数

### 源端 / 目标端

| 参数名 | 类型 | 必填 | 描述 |
|---|---|---|---|
| `sourceId` | DatasourceInfo | ✅ | 源端数据源，Schema 使用数据源选择器中选择的 Schema |
| `sourceTable` | String | ❌ | 源端表名；为空时比对源数据源所选 Schema 下所有基表 |
| `targetId` | DatasourceInfo | ✅ | 目标端数据源，Schema 使用数据源选择器中选择的 Schema |
| `targetTable` | String | ❌ | 目标端表名；为空时与源表同名；源表为空时本项忽略，按同名表匹配 |

### 比对配置

| 参数名 | 类型 | 必填 | 描述 |
|---|---|---|---|
| `keyColumns` | String | ❌ | 比对键/唯一键字段，多个用英文逗号分隔；为空时使用源表主键，源表取不到主键时尝试使用目标表主键 |
| `compareColumns` | String | ❌ | 需要比对的字段，多个用英文逗号分隔；为空时比对源表全部字段；主键字段会自动包含 |
| `where` | String | ❌ | 公共 WHERE 条件，同时作用于源端和目标端 |

> 字段名是**源端字段名**；目标端按同名字段（忽略大小写）匹配。`compareColumns` 为空时，源表所有字段都必须存在于目标表，否则组件报错，提示先同步表结构或显式配置比对字段。

> 字段名和 WHERE 条件以源表为准。全表比对模式（`sourceTable` 为空）下，`keyColumns`、`compareColumns` 和 `where` 会同时作用于所有表；如果各表主键/字段不同，建议将 `keyColumns`、`compareColumns` 留空，`where` 仅在条件对所有表都适用时填写。

> WHERE 只写条件即可，写了开头的 `WHERE` 关键字也会被自动去掉；条件末尾的分号会被忽略。

### 高级配置

| 参数名 | 类型 | 必填 | 默认值 | 描述 |
|---|---|---|---|---|
| `batchSize` | Integer | ❌ | `1000` | 每个输出 FlowFile 承载的最大变化量条数 |
| `includeEventMeta` | Boolean | ❌ | `false` | 是否在数据行中追加 `_event_type`、`_timestamp`，并同步扩展表元数据 |
| `compareDdl` | Boolean | ❌ | `false` | 是否比对源/目标表结构；默认关闭，开启后发现差异时立即在目标端执行 DDL，然后继续数据比对 |
| `dropExtraColumns` | Boolean | ❌ | `false` | 目标端存在但源端不存在的字段是否生成并执行 `DROP COLUMN`；默认关闭，避免误删 |

## 输出格式

每个 FlowFile 对应一种事件类型，可包含多条同类型记录：

```json
{
  "_eventType": "UPDATE",
  "_database": "target_db",
  "_table": "orders",
  "_tableMetadata": { "...": "目标表元数据（按目标端字段名）" },
  "_timestamp": 1767225600000,
  "data": [
    {
      "id": 2,
      "name": "new-name",
      "__before": {
        "id": 2,
        "name": "old-name"
      }
    }
  ]
}
```

- `_eventType`：`INSERT` / `UPDATE` / `DELETE`；
- `_database`、`_table`、`_tableMetadata`：**目标端**库、表和字段结构；
- `_timestamp`：本次比对时间（毫秒）；开启 `includeEventMeta` 后，数据行中的 `_timestamp` 也是该时间；
- `UPDATE`：数据是源端后镜像，`__before` 是目标端前镜像；
- `DELETE`：数据是目标端前镜像；
- 开启 `includeEventMeta` 后，数据行额外包含 `_event_type` 和 `_timestamp`；`__before` 内不追加事件元数据。若源表本身已有同名字段，保留业务字段，不覆盖。

## 空范围跳过规则

组件分别对源端、目标端执行带 WHERE 的 `COUNT(*)`：

- 源端记录数 = 0 且目标端记录数 = 0：**跳过数据比对**；若 `compareDdl=true` 且目标表存在，仍会先执行 DDL 结构比对和必要的 DDL；
- 源端 = 0、目标端 > 0：不全量跳过，而是继续比对，目标端多出的记录输出 `DELETE`（否则无法把源端已删除的数据同步下去）；
- 源端 > 0、目标端 = 0：输出源端全部记录为 `INSERT`；
- 目标表不存在：不执行 DDL 比对，目标端按 0 条空表处理。

## 比对算法

源端、目标端筛选范围内的数据由两个线程**同时读取**，分别通过各自独立的 DuckDB 连接和 Appender 写入当前任务本地 DuckDB 的两个临时表，两端都装载完成后，再在 DuckDB 中用 SQL 计算差异：

```text
源端查询结果 ──Appender──> cmp_l_xxx
                                   ╲
                                    FULL OUTER JOIN（按主键）
                                   ╱
目标端查询结果 ──Appender──> cmp_r_xxx
```

DuckDB 中的差异 SQL 核心逻辑与平台数据比对一致：

```sql
SELECT CASE
         WHEN r.__present IS NULL THEN 'INSERT'
         WHEN l.__present IS NULL THEN 'DELETE'
         WHEN l.c2 IS DISTINCT FROM r.c2 ... THEN 'UPDATE'
         ELSE 'SAME'
       END AS __diff,
       l.c0, l.c1, l.c2, ...,
       r.c0, r.c1, r.c2, ...
FROM cmp_l_xxx l
FULL OUTER JOIN cmp_r_xxx r
  ON l.c0 IS NOT DISTINCT FROM r.c0
WHERE l.__present IS NULL
   OR r.__present IS NULL
   OR l.c2 IS DISTINCT FROM r.c2 ...;
```

实现细节：

- 两端分别按各自字段类型转换为 DuckDB 类型，使用相同的列名和列顺序；两端都是日期/时间类型时统一为 TIMESTAMP，避免 DATE/TIMESTAMP 差异产生假差异；
- 源端、目标端装载任务并行执行，各自使用独立的源/目标 JDBC 连接和 DuckDB 连接，等待两端全部完成后才进入差异查询；
- 任一端装载失败都会收集异常并等待另一端结束后统一抛出，临时表在 `finally` 中清理；
- 使用 `__present` 列标记行存在性，`FULL OUTER JOIN` 一次得到 INSERT / UPDATE / DELETE；
- 临时表名带随机后缀，任务结束（包括异常）后在 `finally` 中 `DROP TABLE IF EXISTS` 清理；
- 比对键不是两端主键时，会在加载后做一次重复键校验；如果键本来就是两端主键，则跳过重复校验；
- 差异结果通过 JDBC 流式读取，按 `batchSize` 继续输出 CDC 事件；
- DuckDB 负责 Join、过滤和类型转换，JVM 内存只保留当前批输出的变化量，临时空间使用任务本地 DuckDB 文件。

适合：大表、跨库字段类型有差异、希望复用 DuckDB 完整外连接能力、或者希望比较过程由 DuckDB 统一处理的场景。

> 该算法仍然需要把两端筛选范围内的比对字段完整读取一遍，只是把比对计算从 Java 侧移到了本地 DuckDB；如果两端数据量都极大，需要关注本地磁盘的临时空间。

## DDL 比对

组件在数据比对之前会先做一次表结构比对，前提是目标表已存在且 `compareDdl=true`（该开关默认关闭）。发现结构差异时，组件会立即在目标端执行 DDL，然后重新读取目标端表结构并继续本次数据内容比对。

### 支持的数据库方言

目标端支持以下方言族：

- **MySQL 兼容**：MySQL / MariaDB / TiDB / OceanBase / PolarDB；
- **PostgreSQL 兼容**：PostgreSQL / Kingbase / Greenplum / GaussDB / YMatrix；
- **Oracle / 达梦**：Oracle / DM；
- **SQL Server**。

源端可以是平台已登记的数据源类型，字段会先按目标方言转换；跨方言时，列默认值、注释、自增等属性由目标转换器尽力转换，可能不完全等价。目标方言不受支持时，组件会跳过 DDL 比对并继续数据比对。

目标表不存在时不生成 DDL，仍按空表处理并输出源端全部记录为 `INSERT`。

### 比对范围与方言差异

- **列**：新增列、修改列、可选删除目标端多出的列（`dropExtraColumns=true`）；
- **MySQL 兼容**：比较类型、长度/精度、可空性、默认值、自增、字符集/排序规则、列注释；支持主键变化；
- **PostgreSQL 兼容**：比较类型、可空性、默认值、列注释；修改使用 `ALTER COLUMN TYPE`、`SET/DROP NOT NULL`、`SET/DROP DEFAULT` 分步执行；暂不调整主键约束；
- **Oracle / 达梦**：比较类型、可空性、列注释；修改使用 `MODIFY (...)`，支持主键变化；默认值暂不参与比对；
- **SQL Server**：比较类型、可空性；修改使用 `ALTER COLUMN`；列默认值、列注释和主键变化暂不参与比对；
- 暂不比较：列顺序、索引、表选项、分区等。

### DDL 执行与数据比对

DDL 按目标端方言生成，表名和 Schema 指向目标端，由组件使用目标端 JDBC 连接直接执行；不再输出 QUERY 类型的 DDL FlowFile，避免下游重复执行。每条 DDL 会记录在组件日志中。

语句顺序为：

```text
DROP PRIMARY KEY（MySQL / Oracle / DM，如需变更主键）
  → ADD COLUMN
  → MODIFY COLUMN（或 PostgreSQL / SQL Server 的 ALTER COLUMN）
  → DROP COLUMN（仅 dropExtraColumns=true）
  → ADD PRIMARY KEY（MySQL / Oracle / DM，如需变更主键）
  → COMMENT ON COLUMN（MySQL 使用列定义内 COMMENT）
```

DDL 执行完成后，组件会重新读取目标端元数据，再按最新结构执行数据比对；同一个 FlowFile 流中只会有数据变化量事件。若 DDL 执行失败，本次任务失败。

目标数据库自身不允许的结构变更会导致执行失败，例如 Oracle 在列已有数据时修改数值精度/标度可能返回 `ORA-01440`，这类情况需要先清理/转换数据或由人工处理。

> **DDL 差异不会跳过数据比对。** 与之前“先输出 DDL、下次再比对数据”的方式不同，现在一次运行即可完成“比对结构 → 执行 DDL → 比对数据”。如果 DDL 修改了主键或字段类型，数据比对会基于执行后的目标结构和数据继续计算；对于 DDL 无法自动补齐的差异（如 PostgreSQL/SQL Server 主键约束、SQL Server 默认值/注释），需要人工处理或使用目标数据库的原生工具。

## 使用示例

```json
{
  "units": [
    {
      ".id": "compare_orders",
      ".name": "ChangeDataCompareInput",
      "sourceId": {
        "type": "mysql",
        "url": "jdbc:mysql://127.0.0.1:3306/source_db",
        "username": "root",
        "password": "password",
        "dbschema": "source_db"
      },
      "sourceTable": "orders",
      "targetId": {
        "type": "mysql",
        "url": "jdbc:mysql://127.0.0.1:3307/target_db",
        "username": "root",
        "password": "password",
        "dbschema": "target_db"
      },
      "targetTable": "orders",
      "where": "updated_at >= '2026-01-01'",
      "batchSize": 1000
    },
    {
      ".id": "write_orders",
      ".name": "StreamJdbcOutput",
      "sourceId": {
        "type": "mysql",
        "url": "jdbc:mysql://127.0.0.1:3307/target_db",
        "username": "root",
        "password": "password",
        "dbschema": "target_db"
      },
      "schema": "target_db",
      "model": "auto"
    }
  ],
  "connections": [
    {
      "sourceId": "compare_orders",
      "targetId": "write_orders",
      "sourcePort": 0
    }
  ],
  "version": "1.0.0"
}
```

## 注意事项

1. **一致性**：源端、目标端分别建立自己的查询连接，没有跨库一致性快照。建议在低写入窗口执行，或配合 CDC/增量同步使用。组件适合周期性比对兜底，不替代 CDC 实时同步。
2. **主键要求**：流式归并依赖比对键的唯一性；如果表没有主键，请配置 `keyColumns`，且字段在两端都必须存在且唯一。
3. **目标表结构**：默认要求源表所有比对字段在目标表存在；可开启 `compareDdl` 让组件先比对并执行 DDL，或通过 `compareColumns` 显式指定参与比对的字段。
4. **全表模式**：源表为空时只比对 Schema 下的基表（不含视图），目标表按同名匹配；`targetTable` 会被忽略。建议各表使用自身主键，避免配置全局比对键/字段导致部分表不满足。
5. **字段类型**：数字会按数值比较（如 `1` 与 `1.00` 视为相同），时间/日期按对应 JDBC 值归一化后比较；跨库时间类型、时区语义不一致时仍需保证两端存储的值语义一致。
6. **输出顺序**：组件按事件类型分批输出；收尾时按 `DELETE` → `INSERT` → `UPDATE` 刷新缓存。下游写入组件需要支持幂等或按主键定位。
