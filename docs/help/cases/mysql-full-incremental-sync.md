# MySQL 全量同步与增量同步案例

## 1. 场景说明

本案例用同一套 MySQL 环境演示两种最常用的批量同步方式：

| 同步方式 | 读取范围 | 目标写入策略 | 典型场景 |
| --- | --- | --- | --- |
| 全量同步 | 每次读取整表 | 覆盖写入（OVERWRITE） | 订单当前状态、维表、配置表等需要与源表保持一致的数据 |
| 增量同步 | 首次读取整表，之后只读取增量字段大于上次水位的记录 | 追加写入（`append`） | 订单事件、流水、日志等只追加、不回改的数据 |

两条同步链路：

```text
全量：shop.orders       ── StreamJdbcInput(全量) ──▶ StreamJdbcOutput(OVERWRITE) ──▶ dw.orders
增量：shop.order_events ── StreamJdbcInput(增量) ──▶ StreamJdbcOutput(APPEND)    ──▶ dw.order_events
```

> 增量字段同步只能发现**新增记录**。如果源表会 `UPDATE` / `DELETE`，并且目标端也需要同步这些变更，请改用 CDC 组件，参考 [MySQL CDC 到 MySQL](cases/mysqlCDC-mysql.md)。

> 以下截图为真实系统界面，使用「快速入门」的 DuckDB 数据源演示；MySQL 数据源的操作步骤和配置项完全一致。
> 截图中的表名、字段名（如 `ods_order`、`order_date_key`）为演示数据，按本案例配置时替换为 `shop.orders` / `shop.order_events`、`id` 即可。

![批量任务列表中的全量同步和增量同步示例](../images/批量任务-全量与增量.png)

## 2. 环境与数据准备

### 2.1 创建源表

在源库 `shop` 中创建订单表和订单事件表：

```sql
CREATE DATABASE IF NOT EXISTS shop DEFAULT CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS dw DEFAULT CHARACTER SET utf8mb4;

-- 全量同步示例：订单当前状态
CREATE TABLE shop.orders (
    id          BIGINT PRIMARY KEY AUTO_INCREMENT,
    order_no    VARCHAR(64) NOT NULL,
    customer_id BIGINT,
    amount      DECIMAL(12,2) NOT NULL DEFAULT 0,
    status      VARCHAR(32) NOT NULL DEFAULT 'CREATED',
    created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    update_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_orders_order_no (order_no),
    KEY idx_orders_update_time (update_time)
) ENGINE=InnoDB;

-- 增量同步示例：只追加的订单事件流水
CREATE TABLE shop.order_events (
    id         BIGINT PRIMARY KEY AUTO_INCREMENT,
    order_no   VARCHAR(64) NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    amount     DECIMAL(12,2) NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_order_events_created_at (created_at)
) ENGINE=InnoDB;
```

写入几条测试数据：

```sql
INSERT INTO shop.orders (order_no, customer_id, amount, status)
VALUES ('SO20260001', 1001, 199.00, 'CREATED'),
       ('SO20260002', 1002, 299.00, 'PAID');

INSERT INTO shop.order_events (order_no, event_type, amount)
VALUES ('SO20260001', 'CREATED', 199.00),
       ('SO20260002', 'CREATED', 299.00);
```

### 2.2 注册数据源

在 **数据源管理** 中分别注册：

- 源数据源：MySQL，schema 为 `shop`
- 目标数据源：MySQL 或数仓，schema 为 `dw`

目标表 `dw.orders`、`dw.order_events` 可以由 `StreamJdbcOutput` 根据源表结构自动创建；如果目标库对主键、唯一索引有额外要求，也可以提前手工建表。

## 3. 案例一：全量同步

**适用场景**：每天把源表完整刷新到目标表，要求目标端与源端保持一致。全量同步会先清空目标表，再写入本次读取的全部数据。

> 如果只需要一次性全量迁移，也可以直接使用 **数据同步** 页面，同步类型选「结构和数据」；
> 需要周期调度、后续扩展成增量或 CDC 时，建议使用下面的 ETL 画布。

### 3.1 画布配置

1. 进入 **数据集成 → 新建任务**。
2. 拖入 `StreamJdbcInput`，配置：
   - 数据源：源 MySQL
   - Schema：`shop`
   - 表名：`orders`
   - 同步模式：**全量同步**
3. 拖入 `StreamJdbcOutput`，配置：
   - 数据源：目标库
   - Schema：`dw`
   - 表名：`orders`
   - 写入策略：**覆盖写入（OVERWRITE）**
4. 连接两个节点，保存任务。
5. 先点击 **执行一次**，确认目标表已生成且数据正确。
6. 点击 **上线**，配置 Cron，例如每天凌晨 2 点执行：`0 0 2 * * ?`。

输入节点选择「全量同步」：

![全量同步输入节点配置](../images/全量同步-输入配置.png)

输出节点选择「覆盖写入（OVERWRITE）」：

![全量同步输出节点配置](../images/全量同步-输出配置.png)

节点关键参数：

| 节点 | 参数 | 值 |
| --- | --- | --- |
| `StreamJdbcInput` | `schema` | `shop` |
| `StreamJdbcInput` | `table` | `orders` |
| `StreamJdbcInput` | `incrColumn` | 留空 |
| `StreamJdbcOutput` | `schema` | `dw` |
| `StreamJdbcOutput` | `table` | `orders` |
| `StreamJdbcOutput` | `model` | `overwrite` |

> 大表全量同步可以把输入、输出节点的并行度调大。`StreamJdbcInput` 的并发数大于 1 时，会按单列主键或增量字段自动拆分区间并行读取。

### 3.2 等价的任务配置

下面是一份可直接由 DataY Core 执行的任务 JSON：

```json
{
  "units": [
    {
      ".id": "src_orders",
      ".name": "StreamJdbcInput",
      "sourceId": {
        "url": "jdbc:mysql://127.0.0.1:3306/shop?useSSL=false&serverTimezone=Asia/Shanghai",
        "driver": "com.mysql.cj.jdbc.Driver",
        "username": "root",
        "password": "password",
        "dbschema": "shop"
      },
      "schema": "shop",
      "table": "orders",
      "parallelism": "4"
    },
    {
      ".id": "sink_orders",
      ".name": "StreamJdbcOutput",
      "sourceId": {
        "url": "jdbc:mysql://127.0.0.1:3306/dw?useSSL=false&serverTimezone=Asia/Shanghai",
        "driver": "com.mysql.cj.jdbc.Driver",
        "username": "root",
        "password": "password",
        "dbschema": "dw"
      },
      "schema": "dw",
      "table": "orders",
      "model": "overwrite",
      "parallelism": "4"
    }
  ],
  "connections": [
    {
      "sourceId": "src_orders",
      "targetId": "sink_orders",
      "sourcePort": 0
    }
  ],
  "version": "1.0.0"
}
```

> 平台画布中保存的是数据源 ID；上面的 `sourceId` 连接对象是 DataY Core 直接运行任务时的写法，二者表达的是同一份配置。

### 3.3 验证

```sql
-- 源表与目标表行数应一致
SELECT COUNT(*) FROM shop.orders;
SELECT COUNT(*) FROM dw.orders;

-- 在源表新增、修改、删除数据后再次执行任务
INSERT INTO shop.orders (order_no, customer_id, amount, status)
VALUES ('SO20260003', 1003, 99.00, 'CREATED');

UPDATE shop.orders SET status = 'PAID' WHERE order_no = 'SO20260001';

DELETE FROM shop.orders WHERE order_no = 'SO20260002';
```

再次执行后，`dw.orders` 应与 `shop.orders` 完全一致。因为每次执行都会先清空目标表，所以重复执行的结果是幂等的。

## 4. 案例二：增量同步

**适用场景**：源表只追加、不改历史数据，例如订单事件、操作日志、流水表。增量同步首次执行读取整表，之后每次只读取增量字段大于上次水位的记录，并追加到目标表。

### 4.1 选择增量字段

增量字段应满足：

- 非空、有索引；
- 随新数据写入单调递增；
- 类型优先选择数值或高精度时间，例如自增主键 `id`、`DATETIME(3)` 的 `created_at`。

本案例使用 `shop.order_events.id` 作为增量字段。

> 增量查询使用 `增量字段 > 上次水位`，如果多条记录共享同一个最大值，或者任务运行期间有迟到数据写入，边界数据可能被漏掉。对实时性要求高、存在更新和删除的场景，建议使用 CDC。

### 4.2 画布配置

1. 进入 **数据集成 → 新建任务**。
2. 拖入 `StreamJdbcInput`，配置：
   - 数据源：源 MySQL
   - Schema：`shop`
   - 表名：`order_events`
   - 同步模式：**增量同步**
   - 增量字段：`id`
3. 拖入 `StreamJdbcOutput`，配置：
   - 数据源：目标库
   - Schema：`dw`
   - 表名：`order_events`
   - 写入策略：**追加写入（INSERT）**（配置值 `append`）
4. 连接两个节点，保存任务。
5. 点击 **执行一次**：首次没有增量水位，会读取整表；执行完成后会记录本次读取到的最大 `id`。
6. 再次点击 **执行一次**：只读取 `id` 大于上次水位的记录。
7. 点击 **上线**，配置 Cron，例如每 5 分钟执行：`0 0/5 * * * ?`。

输入节点选择「增量同步」，并指定增量字段：

![增量同步输入节点配置](../images/增量同步-输入配置.png)

输出节点选择「追加写入（INSERT）」：

![增量同步输出节点配置](../images/增量同步-输出配置.png)

节点关键参数：

| 节点 | 参数 | 值 |
| --- | --- | --- |
| `StreamJdbcInput` | `schema` | `shop` |
| `StreamJdbcInput` | `table` | `order_events` |
| `StreamJdbcInput` | `incrColumn` | `{"order_events": "id"}` |
| `StreamJdbcOutput` | `schema` | `dw` |
| `StreamJdbcOutput` | `table` | `order_events` |
| `StreamJdbcOutput` | `model` | `append` |

### 4.3 等价的任务配置

```json
{
  "units": [
    {
      ".id": "src_order_events",
      ".name": "StreamJdbcInput",
      "sourceId": {
        "url": "jdbc:mysql://127.0.0.1:3306/shop?useSSL=false&serverTimezone=Asia/Shanghai",
        "driver": "com.mysql.cj.jdbc.Driver",
        "username": "root",
        "password": "password",
        "dbschema": "shop"
      },
      "schema": "shop",
      "table": "order_events",
      "incrColumn": "{\"order_events\": \"id\"}",
      "parallelism": "1"
    },
    {
      ".id": "sink_order_events",
      ".name": "StreamJdbcOutput",
      "sourceId": {
        "url": "jdbc:mysql://127.0.0.1:3306/dw?useSSL=false&serverTimezone=Asia/Shanghai",
        "driver": "com.mysql.cj.jdbc.Driver",
        "username": "root",
        "password": "password",
        "dbschema": "dw"
      },
      "schema": "dw",
      "table": "order_events",
      "model": "append",
      "parallelism": "1"
    }
  ],
  "connections": [
    {
      "sourceId": "src_order_events",
      "targetId": "sink_order_events",
      "sourcePort": 0
    }
  ],
  "version": "1.0.0"
}
```

单表同步时，`incrColumn` 也可以简写为字段名：

```json
"incrColumn": "id"
```

多表增量同步时使用 JSON 映射，为每张表分别指定增量字段：

```json
"table": "order_events,order_items",
"incrColumn": "{\"order_events\": \"id\", \"order_items\": \"id\"}"
```

### 4.4 执行过程

1. **首次执行**：任务状态中没有该表的增量水位，`StreamJdbcInput` 读取整表。
2. **记录水位**：每批数据读取完成后，组件记录本批数据中增量字段的最大值。
3. **后续执行**：查询条件自动变为 `WHERE id > 上次最大值`，只读取新增记录。
4. **状态保存**：水位按「节点 ID + 表名」持久化，任务重启后从上次位置继续。

本案例的水位状态项为：

```text
src_order_events.lastIncrValue.order_events
```

状态管理弹窗按节点分组展示，行内只显示 `lastIncrValue.order_events`，前面的 `src_order_events` 是节点 ID。

### 4.5 验证

```sql
-- 首次执行后，目标表应包含源表的全部事件
SELECT COUNT(*) FROM shop.order_events;
SELECT COUNT(*) FROM dw.order_events;

-- 新增 3 条事件后再次执行任务
INSERT INTO shop.order_events (order_no, event_type, amount)
VALUES ('SO20260001', 'PAID', 199.00),
       ('SO20260002', 'PAID', 299.00),
       ('SO20260003', 'CREATED', 99.00);

-- 目标表应只多出这 3 条
SELECT * FROM dw.order_events ORDER BY id DESC LIMIT 3;
```

在没有新增数据的情况下重复执行，任务不会向目标表追加记录。

## 5. 状态管理与重跑

### 5.1 查看和修改增量水位

进入 **批量任务** 列表，在任务行点击 **更多 → 状态**，可以看到按节点分组的 `lastIncrValue.<表名>` 状态项，支持直接修改或删除：

![增量同步水位状态管理](../images/增量同步-状态管理.png)

上图是增量任务实际执行一次后产生的 `lastIncrValue` 水位。

### 5.2 重新执行一次全量

需要让增量任务从头读取时：

1. 先清空目标表，避免追加重复数据；
2. 进入 **批量任务 → 更多 → 状态**，删除对应的 `lastIncrValue` 状态项，或点击 **清空状态**；
3. 再次执行任务，`StreamJdbcInput` 会因为没有水位而读取整表。

### 5.3 注意事项

- **不要用增量输入搭配覆盖输出**：`overwrite` 每次都会清空目标表，增量数据会被覆盖掉。增量同步应使用 `append`。
- **修改增量字段后要清状态**：水位是按字段值比较的，换字段后旧水位没有意义，应清空状态并重新全量。
- **追加模式不幂等**：状态被重置或任务重跑时，同一批数据可能被再次追加。重跑前应先清空目标表，或按主键做去重。
- **更新写入依赖主键**：如果希望源表更新后覆盖目标端旧记录，可以把输出策略改为 `update`（按主键 UPSERT），并确保目标表有主键；否则继续使用 `append` 保留追加历史。
- **更新和删除不会被捕获**：增量字段只能识别新增记录；需要同步 `UPDATE` / `DELETE` 时请使用 CDC。
- **分离部署注意状态存储**：master / worker 分离部署时必须使用 MinIO 状态存储，否则 master 无法读取 worker 的增量水位。

## 6. 常见问题

| 问题 | 原因 | 处理方式 |
| --- | --- | --- |
| 增量任务执行后没有新数据 | 水位已经推进，源表没有更大的增量值 | 对比源表最大值和状态中的水位；确认新数据已提交 |
| 目标表出现重复数据 | 追加模式重复执行，或重置状态后再次全量 | 清空目标表后重跑，或按主键去重 |
| 源表更新后目标表没变化 | 增量字段只读取新记录 | 使用 `update_time` + 更新写入（UPSERT），或改用 CDC |
| 全量任务执行时目标表被清空时间较长 | `overwrite` 先清空再写入 | 放到业务低峰期执行，并适当调大并行度 |
| 大表全量读取慢 | 单线程读取 | 调大 `StreamJdbcInput` 并行度，并确认分区字段有索引 |
| 时间字段出现时区偏差 | JVM、数据库、JDBC 连接时区不一致 | 在 JDBC URL 中统一设置 `serverTimezone=Asia/Shanghai` |

## 7. 相关文档

- [StreamJdbcInput 组件](components/StreamJdbcInput.md)
- [StreamJdbcOutput 组件](components/StreamJdbcOutput.md)
- [MySQL 同步到 MySQL](cases/mysql-to-mysql.md)
- [全库大数据量全量同步](cases/mysql-bigtable-mysql.md)
- [MySQL CDC 到 MySQL](cases/mysqlCDC-mysql.md)

---

通过以上两个案例，可以根据数据特征选择同步方式：需要与源表保持一致的快照数据使用全量覆盖；只追加的流水数据使用增量追加。
