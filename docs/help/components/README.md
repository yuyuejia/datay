# ETL 组件介绍

ETL 组件是 DataY Core 数据处理流程中的节点。在 DataY Web 的可视化画布中，
你可以拖拽这些组件、连线编排数据流；在 Core 中，它们对应任务 JSON 里 `units` 的一项。

每个组件通过 `.name` 指定类型、`.id` 指定唯一标识，通过 `connections` 连接上下游。

## 输入组件

| 组件 | 说明 | 文档 |
| --- | --- | --- |
| `StreamJdbcInput` | JDBC 数据源输入，支持多表、增量、流式读取 | [StreamJdbcInput](components/StreamJdbcInput.md) |
| `ChangeDataCompareInput` | 变化量比对输入，按主键比较源表与目标表并输出 CDC 格式的 INSERT/UPDATE/DELETE，支持 DDL 结构比对并自动执行、源表为空时整库全表比对 | [ChangeDataCompareInput](components/ChangeDataCompareInput.md) |
| `FtpInput` | 从 FTP / FTPS 按目录、文件名或正则批量读取 CSV / Excel / Parquet / JSON / 文本文件 | [FtpInput](components/FtpInput.md) |
| `DorisArrowFlightInput` | 通过 Arrow Flight SQL 从 Apache Doris 流式读取数据 | [DorisArrowFlightInput](components/DorisArrowFlightInput.md) |
| `MySQLBinlogInput` | 读取 MySQL Binlog，实时捕获数据变更（CDC） | [MySQLBinlogInput](components/MySQLBinlogInput.md) |
| `PostgresCDCInput` | PostgreSQL 逻辑复制（WAL / pgoutput）实时捕获变更 | [PostgresCDCInput](components/PostgresCDCInput.md) |
| `MongoCDCInput` | MongoDB Change Streams 实时捕获集合变更（需副本集） | [MongoCDCInput](components/MongoCDCInput.md) |
| `OracleCDCInput` | Oracle LogMiner 日志挖掘实时捕获变更（需归档 + 补充日志） | [OracleCDCInput](components/OracleCDCInput.md) |
| `DMCDCInput` | 达梦 DBMS_LOGMNR 归档日志挖掘实时捕获变更（需归档 + 逻辑日志） | [DMCDCInput](components/DMCDCInput.md) |
| `SQLServerCDCInput` | SQL Server 内置 CDC 实时捕获变更（需 SQL Server Agent） | [SQLServerCDCInput](components/SQLServerCDCInput.md) |
| `MqttConsumer` | 订阅 MQTT 主题，实时接收消息并转换为 FlowFile | [MqttConsumer](components/MqttConsumer.md) |
| `RedisInput` | 按 key 模式扫描 Redis，读取 String/Hash/List/Set/ZSet/Stream | [RedisInput](components/RedisInput.md) |
| `MilvusInput` | 从 Milvus collection 分批读取数据（主键游标分页） | [MilvusInput](components/MilvusInput.md) |
| `DocumentInput` | 从文件管理读取文件或目录（TXT / Markdown / HTML），目录递归读取所有支持的文档 | [DocumentInput](components/DocumentInput.md) |

## 处理组件

| 组件 | 说明 | 文档 |
| --- | --- | --- |
| `StreamSqlUnit` | 流式 SQL 处理，使用 DuckDB 对流式数据做 SQL 转换 | [StreamSqlUnit](components/StreamSqlUnit.md) |
| `DataTransform` | 数据转换，预置类型转换 / 过滤 / 字符串 / 数学 / 日期等规则 | [DataTransform](components/DataTransform.md) |
| `DataFormatConvert` | 数据格式转换，将 CSV / 文本数据转换为 JSON 数组 | [DataFormatConvert](components/DataFormatConvert.md) |
| `SplitRecord` | 记录拆分，将 `JSON_ARRAY` 按元素拆分并按批输出多个 FlowFile，其他格式原样透传 | [SplitRecord](components/SplitRecord.md) |
| `GlobalVariable` | 设置任务级全局变量，供下游组件通过 `${变量名}` 引用，常用于传递 HTTP token | [GlobalVariable](components/GlobalVariable.md) |
| `DataQualityCheck` | 数据质量检核，支持表级/字段级规则，不达标时任务失败 | [DataQualityCheck](components/DataQualityCheck.md) |
| `JDBCLookup` | 跨库关联查询，支持同一数据源下多表顺序回填与链式 lookup | [JDBCLookup](components/JDBCLookup.md) |
| `Join` | 多表关联，按配置生成 DuckDB Join SQL | [Join](components/Join.md) |
| `RouteOnAttribute` | 属性路由，按 FlowFile 属性名 / 属性值 / 数据项与连线标签匹配自动分流，未匹配走 `other` 兜底 | [RouteOnAttribute](components/RouteOnAttribute.md) |
| `TextSplitter` | 将文本切分为 chunk，生成确定性 chunk_id 与元数据 | [TextSplitter](components/TextSplitter.md) |
| `EmbeddingComponent` | 按批调用 OpenAI 兼容 Embedding 接口，生成向量字段 | [EmbeddingComponent](components/EmbeddingComponent.md) |
| `JavaScriptComponent` | JAVA 脚本组件，运行时动态编译执行自定义 Java 代码处理数据、属性与表元数据 | [JavaScriptComponent](components/JavaScriptComponent.md) |
| `JsScriptComponent` | JS 脚本组件，在受限沙箱中执行自定义 JavaScript 处理数据、属性与表元数据 | [JsScriptComponent](components/JsScriptComponent.md) |

## 输出组件

| 组件 | 说明 | 文档 |
| --- | --- | --- |
| `SqlSink` | 通用 SQL 写入，支持 SQL 模板、动态参数绑定与原子累加 | [SqlSink](components/SqlSink.md) |
| `StreamJdbcOutput` | JDBC 数据源输出，支持 append / update / replace / overwrite 等模式 | [StreamJdbcOutput](components/StreamJdbcOutput.md) |
| `DorisStreamLoad` | 通过 Stream Load 协议把数据写入 Apache Doris | [DorisStreamLoad](components/DorisStreamLoad.md) |
| `KafkaProducer` | 将上游数据逐条发送到 Kafka 主题，支持消息 key、指定分区与压缩 | [KafkaProducer](components/KafkaProducer.md) |
| `RedisOutput` | 将上游数据按行写入 Redis，支持多数据结构、TTL 与批量写入 | [RedisOutput](components/RedisOutput.md) |
| `MilvusOutput` | 将上游数据按批写入 Milvus collection（append / upsert / overwrite） | [MilvusOutput](components/MilvusOutput.md) |

## 其他组件

| 组件 | 说明 | 文档 |
| --- | --- | --- |
| `HttpListener` | HTTP 监听器，接收请求并触发数据处理任务 | [HttpListener](components/HttpListener.md) |
| `LlmComponent` | 按行调用大模型，兼容 OpenAI Chat Completions 协议 | [LlmComponent](components/LlmComponent.md) |
| `DecisionComponent` | 按行调用 Ollama 决策模型（`/v1/systemone`），一次请求对一组命名问题作答 | [DecisionComponent](components/DecisionComponent.md) |

## 其他内置组件

以下组件在引擎中内置可用，文档仍在完善中：

- **输入**：`JdbcInput`
- **处理**：`DuckDBSql`、`SqlTask`
- **输出**：`DuckDBWrite`、`DuckLakeWrite`
- **路由**：`HashRouter`、`RandomRouter`
- **其他**：`GenerateFlowFile`

## 组件与场景案例

想知道组件在真实任务里怎么组合使用，可以参考 [场景案例](cases/README.md)，
例如 [MySQL CDC 实时同步到 DuckLake](cases/mysqlCDC-ducklake.md)。

## 下一步

- [数据集成与同步](guide/integration.md)：在画布中使用组件
- [场景案例](cases/README.md)：组件的真实组合示例
