# DataY - 轻量、可嵌入、可扩展、高性能、流批一体的数据集成工具

## 项目简介

DataY = DataX + NIFI ,是一个轻量、可嵌入、可扩展、高性能、流批一体的数据集成工具，支持通过JSON配置文件的方式定义任务，支持自动创建目标表。
内置DuckDB引擎和组件,复用DuckDB强大的数据处理能力和性能。 支持DuckLake写入,帮助用户快速构建轻量高性能数据湖。

## 核心特性

- **简单易用**: 通过JSON配置文件定义数据集成任务，无需复杂编码
- **可嵌入**: 可作为库嵌入到其他应用中，提供灵活的数据处理能力
- **可扩展**: 支持组件扩展，满足多样化需求, 支持java脚本组件,自定义数据处理逻辑
- **高性能**: 内置DuckDB引擎，支持SQL进行高效数据处理
- **流批一体**: 支持流处理和批处理任务，可根据场景选择合适的处理模式
- **任务编排**: 支持复杂的数据处理流程编排

## 代码构建

### 环境要求

- Java 17+
- Maven 3.6+

### 构建项目

```bash
mvn clean package
```

## 快速开始

直接下载DataY构建的jar包：[DataY下载地址](https://repo1.maven.org/maven2/io/gitee/yuyuejia/datay/1.0/datay-1.0.1-jar-with-dependencies.jar)

Mysql同步到Mysql任务配置文件示例

```bash
{
  "units": [
    {
      ".id": "c125de36",
      ".name": "StreamJdbcInput",
      "datasource": {
        "url": "jdbc:mysql://127.0.0.1:3306",
        "driver": "com.mysql.jdbc.Driver",
        "username": "root",
        "password": "password",
        "dbschema": "source"
      },
      "table": "table1,table2",
      "incrColumn": "",
      "where": ""
    },
    {
      ".id": "a949c10a",
      ".name": "StreamJdbcOutput",
      "datasource": {
        "url": "jdbc:mysql://127.0.0.1:3306",
        "driver": "com.mysql.jdbc.Driver",
        "username": "root",
        "password": "password",
        "dbschema": "target"
      },
      "schema": "target",
      "table": "",
      "model": "overwrite",
    }
  ],
  "connections": [
    {
      "sourceId": "c125de36",
      "targetId": "a949c10a"
    }
  ]
}

```
运行任务:
```bash
java -jar datay-1.0.1-jar-with-dependencies.jar taskConfig.json
```

## 嵌入JAVA应用示例
pom.xml 引入依赖:
```maven
      <dependency>
        <groupId>io.gitee.yuyuejia</groupId>
        <artifactId>datay</artifactId>
        <version>1.0.1</version>
      </dependency>
```
```java
public class Example {
    public static void main(String[] args) {
        String job = FileUtil.readUtf8String("/Users/code/datay/src/test/task.json");
        ETLFlowTask task = new ETLFlowTask();
        task.runJob(job);
    }
}
```

## 常用场景案例

- [Mysql同步到Mysql](docs/example/mysql-to-mysql.md)
- [Http同步到Mysql](docs/example/http-to-mysql.md)
- [Mysql CDC实时同步到Mysql](docs/example/mysqlCDC-mysql.md)
- [MySQL CDC实时同步到DuckDB](docs/example/mysqlCDC-duckdb.md)
- [MySQL CDC实时同步到DuckLake](docs/example/mysqlCDC-ducklake.md)
- [PostgreSQL CDC实时同步到DuckDB](docs/example/postgresCDC-duckdb.md)
- [PostgreSQL CDC实时同步到DuckLake](docs/example/postgresCDC-ducklake.md)
- [达梦 CDC实时同步到DuckDB](docs/example/dmCDC-duckdb.md)
- [SQL Server CDC实时同步到DuckDB](docs/example/sqlServerCDC-duckdb.md)
- [Mysql同步到Apache Doris](docs/example/mysql-doris.md)
- [Mysql同步到DuckLake](docs/example/mysql-ducklake.md)
- [使用DuckDB SQL进行数据处理](docs/example/mysql-sqlunit-mysql.md)
- [DuckDB 同步到 Apache IoTDB](docs/example/duckdb-to-iotdb.md)
- [决策模型实时决策（Ollama）](docs/example/decision-ollama.json)

## 支持的数据源

- **关系型数据库**: MySQL, Oracle, PostgreSQL, SQL Server, MariaDB, 人大金仓 KingbaseES
- **时序数据库**: TDengine（WebSocket / REST / 原生）, Apache IoTDB（表模型 / 树模型）
- **分析数据库**: DuckDB, Doris, ClickHouse, GreenPlum
- **文件系统**: 本地文件、MinIO对象存储
- **缓存 / KV**: Redis
- **CDC**: MySQL Binlog, PostgreSQL 逻辑复制（WAL / pgoutput）, Oracle LogMiner, 达梦 LogMiner, SQL Server CDC, MongoDB Change Streams

## 核心组件

### 输入组件
- [StreamJdbcInput](docs/component/StreamJdbcInput.md) : JDBC数据源输入
- [DorisArrowFlightInput](../docs/help/components/DorisArrowFlightInput.md) : 通过 Arrow Flight SQL 从 Doris 流式读取数据
- [SqlInput](docs/component/SqlInput.md) : 执行自定义 SQL 查询，支持上游动态 SQL 与动态参数
- [JdbcInput](docs/component/JdbcInput.md) : JDBC数据源输入
- [MySQLBinlogInput](docs/component/MySQLBinlogInput.md) : 读取MySQL Binlog日志,支持增量数据同步
- [PostgresCDCInput](docs/component/PostgresCDCInput.md) : 基于PostgreSQL逻辑复制(WAL/pgoutput)实时捕获数据变更
- [DMCDCInput](docs/component/DMCDCInput.md) : 基于达梦DBMS_LOGMNR归档日志挖掘实时捕获数据变更
- [SQLServerCDCInput](docs/component/SQLServerCDCInput.md) : 基于SQL Server内置CDC实时捕获数据变更
- [RedisInput](docs/component/RedisInput.md) : 按 key 模式扫描 Redis，读取 String/Hash/List/Set/ZSet/Stream

### 处理组件
- [DuckDBSql](docs/component/DuckDBSql.md) : DuckDB SQL处理
- [StreamSqlUnit](docs/component/StreamSqlUnit.md) : 流式SQL处理,使用DuckDB对流式数据进行SQL处理
- [SqlTask](docs/component/SqlTask.md) : 执行对应数据库的SQL任务
- [JavaScriptComponent](../docs/help/components/JavaScriptComponent.md) : JAVA脚本组件,支持在任务中动态编译执行自定义 Java 代码
- [JsScriptComponent](docs/component/JsScriptComponent.md) : JS脚本组件,支持在受限沙箱中执行自定义 JavaScript 处理逻辑
- [LlmComponent](docs/component/LlmComponent.md) : 按行调用 OpenAI 兼容大模型接口
- [DecisionComponent](docs/component/DecisionComponent.md) : 按行调用 Ollama 决策模型接口（/v1/systemone）
- [EvaluateJsonPath](docs/component/EvaluateJsonPath.md) : 按 JSONPath 提取 JSON 数据，数组逐行求值、对象直接求值
- [DataFormatConvert](docs/component/DataFormatConvert.md) : 将 CSV / 文本数据转换为 JSON 数组，支持表头、分隔符与类型推断
- [SplitRecord](docs/component/SplitRecord.md) : 记录拆分组件，将 JSON_ARRAY 数据按元素拆分并按批输出多个 FlowFile，其他格式原样透传

### 输出组件
- [SqlSink](docs/component/SqlSink.md) : 通用 SQL 写入,支持 SQL 模板、动态参数绑定与原子累加
- [StreamJdbcOutput](docs/component/StreamJdbcOutput.md) : JDBC数据源输出
- [DuckDBWrite](docs/component/DuckDBWrite.md) : DuckDB写入
- [DuckLakeWrite](docs/component/DuckLakeWrite.md) : DuckLake写入
- [DorisStreamLoad](docs/component/DorisStreamLoad.md) : Doris流式加载,支持将数据流式加载到Doris数据库
- [RedisOutput](docs/component/RedisOutput.md) : 将上游数据按行写入 Redis，支持多数据结构、TTL 与批量写入

### 路由组件
- [HashRouter](docs/component/hash-router.md) : Hash路由组件,根据指定字段对数据进行Hash路由
- [RandomRouter](docs/component/random-router.md) : 随机路由组件,根据随机数对数据进行路由
- [RandomRouter](docs/component/RandomRouter.md) : 随机路由组件,根据随机数对数据进行路由

### 其他组件
- [HttpListener](docs/component/HttpListener.md) : HTTP监听器,接受HTTP请求并触发数据处理任务
- [GenerateFlowFile](docs/component/GenerateFlowFile.md) : 流程文件生成器,根据配置生成对应的测试数据

## 监控与日志

- 任务增量状态记录,支持增量数据处理
- 支持本地文件状态存储,MinIO分布式状态存储
- 详细的执行日志记录

## 开源协议

`datay-core` 采用 [Apache License 2.0](../LICENSE)，与仓库根目录一致，无独立授权范围。第三方依赖及随附驱动遵循各自许可证。

## 联系方式

插件不断完善中, 如有问题或建议，请通过项目 Issue 或加微信进行反馈, 我们会尽快回复您。支持个性化需求,可以加微信联系我们。

| 作者微信 | 技术交流群 |
| :---: | :---: |
| <img src="docs/images/datay.jpg" width="180" alt="DataY 作者微信"> | <img src="https://datay.yuyuejia.com.cn/download/DataY%E6%8A%80%E6%9C%AF%E4%BA%A4%E6%B5%81%E7%BE%A4.png" width="180" alt="DataY 技术交流群"> |
