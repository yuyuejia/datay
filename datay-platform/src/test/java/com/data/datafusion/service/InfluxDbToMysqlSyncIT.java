package com.data.datafusion.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.datafusion.repository.DataSyncRepository;
import com.data.datafusion.repository.DataSyncTableConfigRepository;
import com.data.datafusion.repository.ETLEdgeRepository;
import com.data.datafusion.repository.ETLNodeRepository;
import com.data.datafusion.repository.ETLTaskDirectoryRepository;
import com.data.datafusion.repository.ETLTaskRepository;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.DataSyncDTO;
import com.data.datafusion.service.dto.DataSyncTableConfigDTO;
import com.data.datafusion.service.dto.ETLEdgeDTO;
import com.data.datafusion.service.dto.ETLNodeDTO;
import com.data.datafusion.service.dto.ETLTaskDTO;
import com.data.datafusion.service.etl.ETLNodeTranslatorRegistry;
import com.data.datafusion.service.mapper.DataSyncMapper;
import com.data.datafusion.service.mapper.DataSyncTableConfigMapper;
import com.data.datafusion.service.mapper.ETLEdgeMapperImpl;
import com.data.datafusion.service.mapper.ETLNodeMapperImpl;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import com.data.status.StatusStorageStrategy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * InfluxDB 3.x -> MySQL 真实同步链路集成测试。
 *
 * <p>默认不执行；本地启动 InfluxDB 3 Core 与 MySQL 后，通过环境变量开启：</p>
 * <pre>
 * DATAY_RUN_INFLUX_MYSQL_IT=1 \
 * INFLUXDB_URL=http://127.0.0.1:18086 \
 * INFLUXDB_TOKEN=... \
 * MYSQL_URL='jdbc:mysql://127.0.0.1:13306/target_db?useSSL=false&amp;allowPublicKeyRetrieval=true&amp;serverTimezone=UTC' \
 * MYSQL_USER=root MYSQL_PASSWORD=root \
 * mvn -pl datay-platform -am -Dtest=InfluxDbToMysqlSyncIT -Dsurefire.failIfNoSpecifiedTests=false test
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "DATAY_RUN_INFLUX_MYSQL_IT", matches = "1")
class InfluxDbToMysqlSyncIT {

    private static final String INFLUX_URL = env("INFLUXDB_URL", "http://127.0.0.1:18086");
    private static final String INFLUX_TOKEN = env("INFLUXDB_TOKEN", "");
    private static final String MYSQL_URL = env(
        "MYSQL_URL",
        "jdbc:mysql://127.0.0.1:13306/target_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
    );
    private static final String MYSQL_USER = env("MYSQL_USER", "root");
    private static final String MYSQL_PASSWORD = envAllowBlank("MYSQL_PASSWORD", "root");
    private static final String TARGET_SCHEMA = "target_db";

    @Test
    @Timeout(180000)
    void fullSyncAndDataOnlyAutoCreateFromInfluxDb3ToMysql() throws Exception {
        String database = "sync_test_" + System.currentTimeMillis();
        seedInfluxDb(database);
        dropMysqlTables();

        DataSourceDTO source = influxSource(database);
        DataSourceDTO target = mysqlTarget();
        DataSyncService service = serviceFor(source, target);

        DataSyncDTO sync = syncTask("FULL_SYNC", database);
        service.syncTablesDDL(sync);
        assertColumnTypes();

        String jobJson = service.generateETLJobJson(sync);
        JSONObject job = JSONObject.parseObject(jobJson);
        JSONArray units = job.getJSONArray("units");
        List<String> inputNames = new ArrayList<>();
        List<String> measurements = new ArrayList<>();
        for (int i = 0; i < units.size(); i++) {
            JSONObject unit = units.getJSONObject(i);
            inputNames.add(unit.getString(".name"));
            if ("InfluxDBInput".equals(unit.getString(".name"))) {
                measurements.add(unit.getString("measurement"));
                assertEquals("", unit.getString("start"), "全量同步不应附加默认 -30d 时间窗口");
                assertNotNull(unit.getJSONObject("sourceId"), "输入节点应携带连接信息");
            }
        }
        assertEquals(List.of("InfluxDBInput", "InfluxDBInput", "StreamJdbcOutput"), inputNames);
        assertEquals(List.of("cpu", "mem"), measurements);
        assertEquals(2, job.getJSONArray("connections").size());
        JSONObject output = units.getJSONObject(units.size() - 1);
        assertEquals("overwrite", output.getString("model"));

        runJob(jobJson);

        assertEquals(2, count("cpu"));
        assertEquals(1, count("mem"));
        assertCpuRows();
        assertMemRows();

        // 再次执行 FULL_SYNC（overwrite）不应重复写入
        runJob(jobJson);
        assertEquals(2, count("cpu"));
        assertEquals(1, count("mem"));

        // DATA_ONLY：仅同步数据，生成的任务关闭自动建表；目标表需预先存在
        dropMysqlTables();
        DataSyncDTO dataOnly = syncTask("DATA_ONLY", database);
        service.syncTablesDDL(dataOnly);
        String dataOnlyJob = service.generateETLJobJson(dataOnly);
        JSONArray dataOnlyUnits = JSONObject.parseObject(dataOnlyJob).getJSONArray("units");
        JSONObject dataOnlyOutput = dataOnlyUnits.getJSONObject(dataOnlyUnits.size() - 1);
        assertEquals(Boolean.FALSE, dataOnlyOutput.getBoolean("createIfTableNotExists"));
        runJob(dataOnlyJob);
        assertEquals(2, count("cpu"));
        assertEquals(1, count("mem"));
        assertCpuRows();
        assertMemRows();
        assertColumnTypes();

        // 未选择表：按数据源 Schema 自动发现全部 measurement，完成 DDL 与全量数据同步
        dropMysqlTables();
        DataSyncDTO allTables = syncTask("FULL_SYNC", database);
        allTables.setSelectedTables(new ArrayList<>());
        service.syncTablesDDL(allTables);
        assertColumnTypes();
        String allTablesJob = service.generateETLJobJson(allTables);
        runJob(allTablesJob);
        assertEquals(2, count("cpu"));
        assertEquals(1, count("mem"));
        assertCpuRows();
        assertMemRows();
    }

    /**
     * 批量任务（ETL 设计器任务）链路：两个 InfluxDBInput + StreamJdbcOutput，
     * 验证数据源 ID 展开、表名映射与任务执行。
     */
    @Test
    @Timeout(180000)
    void batchTaskSyncFromInfluxDb3ToMysql() throws Exception {
        String database = "batch_test_" + System.currentTimeMillis();
        seedInfluxDb(database);
        dropMysqlTables();

        DataSourceDTO source = influxSource(database);
        DataSourceDTO target = mysqlTarget();
        ETLTaskService etlTaskService = etlTaskServiceFor(source, target);

        ETLTaskDTO task = new ETLTaskDTO();
        task.setTaskName("influx-to-mysql-batch");
        task.setType("BATCH");
        task.setStatus("ONLINE");
        List<ETLNodeDTO> nodes = new ArrayList<>();
        nodes.add(
            etlNode(
                "in-cpu",
                "InfluxDBInput",
                Map.of(
                    "sourceId",
                    "src-influx",
                    "schema",
                    database,
                    "measurement",
                    "cpu",
                    "start",
                    "2024-01-01T00:00:00Z",
                    "batchSize",
                    "1000"
                )
            )
        );
        nodes.add(
            etlNode(
                "in-mem",
                "InfluxDBInput",
                Map.of(
                    "sourceId",
                    "src-influx",
                    "schema",
                    database,
                    "measurement",
                    "mem",
                    "start",
                    "2024-01-01T00:00:00Z",
                    "batchSize",
                    "1000"
                )
            )
        );
        nodes.add(
            etlNode(
                "out-mysql",
                "StreamJdbcOutput",
                Map.of(
                    "sourceId",
                    "tgt-mysql",
                    "schema",
                    TARGET_SCHEMA,
                    "table",
                    "",
                    "model",
                    "overwrite",
                    "namingStrategy",
                    "SOURCE",
                    "header_map",
                    new ArrayList<>(),
                    "tableMapping",
                    Map.of("cpu", "cpu_batch")
                )
            )
        );
        task.setNodes(nodes);
        List<ETLEdgeDTO> edges = new ArrayList<>();
        edges.add(etlEdge("e1", "in-cpu", "out-mysql"));
        edges.add(etlEdge("e2", "in-mem", "out-mysql"));
        task.setEdges(edges);

        String jobJson = etlTaskService.generateETLJobJson(task);
        JSONObject job = JSONObject.parseObject(jobJson);
        JSONArray units = job.getJSONArray("units");
        assertEquals(3, units.size());
        assertEquals(2, job.getJSONArray("connections").size());
        JSONObject cpuInput = units.getJSONObject(0);
        assertEquals("InfluxDBInput", cpuInput.getString(".name"));
        assertEquals("cpu", cpuInput.getString("measurement"));
        JSONObject influxDatasource = cpuInput.getJSONObject("sourceId");
        assertNotNull(influxDatasource, "批量任务节点应把数据源 ID 展开为连接信息");
        assertEquals("INFLUXDB", influxDatasource.getString("type"));
        assertEquals("3.x", influxDatasource.getString("version"));
        assertEquals(database, influxDatasource.getString("dbschema"));
        JSONObject output = units.getJSONObject(2);
        assertEquals("StreamJdbcOutput", output.getString(".name"));
        assertEquals("overwrite", output.getString("model"));
        assertEquals("cpu_batch", output.getJSONObject("tableMapping").getString("cpu"));
        assertNotNull(output.getJSONObject("sourceId"));

        runJob(jobJson);

        assertEquals(2, count("cpu_batch"));
        assertEquals(1, count("mem"));
        assertCpuRows("cpu_batch");
        assertMemRows("mem");
        assertTrue(columnTypes("cpu").isEmpty(), "表名映射后不应再创建原表名 cpu");
    }

    /**
     * 增量同步链路：InfluxDBInput 按 time 增量读取，水位随任务状态持久化；
     * 第二次执行只追加水位之后的新数据点，不重复写入已同步数据。
     */
    @Test
    @Timeout(180000)
    void incrementalBatchTaskSyncFromInfluxDb3ToMysql() throws Exception {
        String database = "incr_test_" + System.currentTimeMillis();
        seedInfluxDb(database);
        dropMysqlTables();

        DataSourceDTO source = influxSource(database);
        DataSourceDTO target = mysqlTarget();
        DataSyncService dataSyncService = serviceFor(source, target);
        dataSyncService.syncTablesDDL(syncTask("FULL_SYNC", database));
        ETLTaskService etlTaskService = etlTaskServiceFor(source, target);

        ETLTaskDTO task = new ETLTaskDTO();
        task.setTaskName("influx-to-mysql-incremental");
        task.setType("BATCH");
        task.setStatus("ONLINE");
        List<ETLNodeDTO> nodes = new ArrayList<>();
        nodes.add(
            etlNode(
                "in-cpu",
                "InfluxDBInput",
                Map.of(
                    "sourceId",
                    "src-influx",
                    "schema",
                    database,
                    "measurement",
                    "cpu",
                    "syncMode",
                    "incremental",
                    "incrColumn",
                    "time",
                    "batchSize",
                    "1000"
                )
            )
        );
        nodes.add(
            etlNode(
                "in-mem",
                "InfluxDBInput",
                Map.of(
                    "sourceId",
                    "src-influx",
                    "schema",
                    database,
                    "measurement",
                    "mem",
                    "syncMode",
                    "incremental",
                    "batchSize",
                    "1000"
                )
            )
        );
        nodes.add(
            etlNode(
                "out-mysql",
                "StreamJdbcOutput",
                Map.of(
                    "sourceId",
                    "tgt-mysql",
                    "schema",
                    TARGET_SCHEMA,
                    "table",
                    "",
                    "model",
                    "append",
                    "namingStrategy",
                    "SOURCE",
                    "header_map",
                    new ArrayList<>()
                )
            )
        );
        task.setNodes(nodes);
        List<ETLEdgeDTO> edges = new ArrayList<>();
        edges.add(etlEdge("e1", "in-cpu", "out-mysql"));
        edges.add(etlEdge("e2", "in-mem", "out-mysql"));
        task.setEdges(edges);

        String jobJson = etlTaskService.generateETLJobJson(task);
        String jobCode = "it-incr-" + System.nanoTime();
        InMemoryStatusStorage statusStorage = new InMemoryStatusStorage();

        runJob(jobJson, jobCode, statusStorage);
        assertEquals(2, count("cpu"));
        assertEquals(1, count("mem"));

        // 再次执行无新数据：append 模式不应重复写入
        runJob(jobJson, jobCode, statusStorage);
        assertEquals(2, count("cpu"));
        assertEquals(1, count("mem"));

        // 写入晚于水位的新数据点，增量执行只追加新点
        writeInfluxDb(
            database,
            String.join(
                "\n",
                "cpu,host=s3,region=north usage=3.5,active=true 1704067320000000000",
                "mem,host=s2 free=2048i,ratio=0.5 1704067260000000000"
            )
        );
        runJob(jobJson, jobCode, statusStorage);
        assertEquals(3, count("cpu"));
        assertEquals(2, count("mem"));

        Map<String, Object> persisted;
        try (
            Connection conn = DBUtils.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT `host`, `usage`, `time` FROM " +
                TARGET_SCHEMA +
                ".cpu WHERE `host` = 's3'"
            )
        ) {
            assertTrue(rs.next());
            assertEquals("s3", rs.getString("host"));
            assertEquals(3.5d, rs.getDouble("usage"));
            assertEquals("2024-01-01 00:02:00", rs.getString("time"));
        }
        persisted = statusStorage.snapshot(jobCode);
        assertNotNull(persisted);
        assertTrue(
            persisted.entrySet().stream().anyMatch(
                entry -> entry.getKey().endsWith(".lastIncrValue.cpu") && "2024-01-01T00:02:00Z".equals(entry.getValue())
            ),
            "应持久化 cpu 的最新水位: " + persisted
        );
        assertTrue(
            persisted.entrySet().stream().anyMatch(
                entry -> entry.getKey().endsWith(".lastIncrValue.mem") && "2024-01-01T00:01:00Z".equals(entry.getValue())
            ),
            "应持久化 mem 的最新水位: " + persisted
        );
    }

    /**
     * 验证「初始同步最近 1d 数据，后续增量同步」：
     * 首次执行按 start=-1d 过滤并持久化水位，后续执行忽略初始时间窗口，
     * 仅同步水位之后的新数据，不重复、不回补水位之前的数据。
     */
    @Test
    @Timeout(180000)
    void incrementalSyncFromLastOneDayThenContinueFromWatermark() throws Exception {
        String database = "incr_1d_test_" + System.currentTimeMillis();
        createInfluxDb(database);
        Instant recent = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        Instant old = Instant.now().minus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        writeInfluxDb(
            database,
            String.join(
                "\n",
                "cpu,host=old usage=10.5 " + epochNanos(old),
                "cpu,host=recent usage=20.5 " + epochNanos(recent),
                "mem,host=old free=100i,ratio=0.1 " + epochNanos(old),
                "mem,host=recent free=200i,ratio=0.2 " + epochNanos(recent)
            )
        );
        dropMysqlTables();

        DataSourceDTO source = influxSource(database);
        DataSourceDTO target = mysqlTarget();
        DataSyncService dataSyncService = serviceFor(source, target);
        dataSyncService.syncTablesDDL(syncTask("FULL_SYNC", database));
        ETLTaskService etlTaskService = etlTaskServiceFor(source, target);

        ETLTaskDTO task = new ETLTaskDTO();
        task.setTaskName("influx-to-mysql-incremental-1d");
        task.setType("BATCH");
        task.setStatus("ONLINE");
        List<ETLNodeDTO> nodes = new ArrayList<>();
        nodes.add(
            etlNode(
                "in-cpu",
                "InfluxDBInput",
                Map.of(
                    "sourceId",
                    "src-influx",
                    "schema",
                    database,
                    "measurement",
                    "cpu",
                    "syncMode",
                    "incremental",
                    "incrColumn",
                    "time",
                    "start",
                    "-1d",
                    "batchSize",
                    "1000"
                )
            )
        );
        nodes.add(
            etlNode(
                "out-mysql",
                "StreamJdbcOutput",
                Map.of(
                    "sourceId",
                    "tgt-mysql",
                    "schema",
                    TARGET_SCHEMA,
                    "table",
                    "",
                    "model",
                    "append",
                    "namingStrategy",
                    "SOURCE",
                    "header_map",
                    new ArrayList<>()
                )
            )
        );
        task.setNodes(nodes);
        task.setEdges(List.of(etlEdge("e1", "in-cpu", "out-mysql")));

        String jobJson = etlTaskService.generateETLJobJson(task);
        String jobCode = "it-incr-1d-" + System.nanoTime();
        InMemoryStatusStorage statusStorage = new InMemoryStatusStorage();

        // 首次执行：只读取最近 1d 的 recent 数据，排除 2d 前的 old 数据
        runJob(jobJson, jobCode, statusStorage);
        assertEquals(1, count("cpu"));
        try (
            Connection conn = DBUtils.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT `host`, `usage` FROM " + TARGET_SCHEMA + ".cpu ORDER BY `time`"
            )
        ) {
            assertTrue(rs.next());
            assertEquals("recent", rs.getString("host"));
            assertEquals(20.5d, rs.getDouble("usage"));
            assertTrue(!rs.next(), "首次同步不应包含 1d 之前的数据");
        }
        Map<String, Object> persisted = statusStorage.snapshot(jobCode);
        assertNotNull(persisted);
        assertTrue(
            persisted.entrySet().stream().anyMatch(
                entry -> entry.getKey().endsWith(".lastIncrValue.cpu") && recent.toString().equals(entry.getValue())
            ),
            "首次执行后应持久化 recent 水位 " + recent + ": " + persisted
        );

        // 后续增量：写入水位之前（仍在 1d 窗口内）的 late 和水位之后的新数据 fresh
        Instant late = recent.minus(10, ChronoUnit.MINUTES);
        Instant fresh = recent.plus(30, ChronoUnit.MINUTES);
        writeInfluxDb(
            database,
            String.join(
                "\n",
                "cpu,host=late usage=15.5 " + epochNanos(late),
                "cpu,host=fresh usage=30.5 " + epochNanos(fresh)
            )
        );
        runJob(jobJson, jobCode, statusStorage);

        // 第二次执行：只追加 fresh，不重复 recent，也不回补水位之前的 late
        assertEquals(2, count("cpu"));
        try (
            Connection conn = DBUtils.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT `host`, `usage` FROM " + TARGET_SCHEMA + ".cpu ORDER BY `time`"
            )
        ) {
            assertTrue(rs.next());
            assertEquals("recent", rs.getString("host"));
            assertEquals(20.5d, rs.getDouble("usage"));
            assertTrue(rs.next());
            assertEquals("fresh", rs.getString("host"));
            assertEquals(30.5d, rs.getDouble("usage"));
            assertTrue(!rs.next(), "后续增量不应回补水位于水位之前的数据");
        }
        persisted = statusStorage.snapshot(jobCode);
        assertTrue(
            persisted.entrySet().stream().anyMatch(
                entry -> entry.getKey().endsWith(".lastIncrValue.cpu") && fresh.toString().equals(entry.getValue())
            ),
            "第二次执行后水位应推进到 fresh " + fresh + ": " + persisted
        );

        // 无新数据再次执行：不重复写入，水位不变
        runJob(jobJson, jobCode, statusStorage);
        assertEquals(2, count("cpu"));
        Map<String, Object> finalStatus = statusStorage.snapshot(jobCode);
        assertTrue(
            finalStatus.entrySet().stream().anyMatch(
                entry -> entry.getKey().endsWith(".lastIncrValue.cpu") && fresh.toString().equals(entry.getValue())
            ),
            "无新数据时水位应保持不变: " + finalStatus
        );
    }

    private static void assertColumnTypes() throws Exception {
        Map<String, String> cpuTypes = columnTypes("cpu");
        assertEquals("varchar", cpuTypes.get("host"), "InfluxDB 3 的 Dictionary tag 应转换为字符串列");
        assertEquals("varchar", cpuTypes.get("region"));
        assertEquals("datetime", cpuTypes.get("time"));
        assertEquals("double", cpuTypes.get("usage"));
        assertEquals("bigint", cpuTypes.get("count"));
        assertEquals("tinyint", cpuTypes.get("active"));
        Map<String, String> memTypes = columnTypes("mem");
        assertEquals("varchar", memTypes.get("host"));
        assertEquals("datetime", memTypes.get("time"));
        assertEquals("bigint", memTypes.get("free"));
        assertEquals("double", memTypes.get("ratio"));
    }

    private static void seedInfluxDb(String database) throws Exception {
        createInfluxDb(database);
        String lines = String.join(
            "\n",
            "cpu,host=s1,region=east usage=1.5,active=true,note=\"ok\" 1704067200123456789",
            "cpu,host=s2,region=west usage=2,count=42i,active=false 1704067260000000000",
            "mem,host=s1 free=1024i,ratio=0.25 1704067200000000000"
        );
        writeInfluxDb(database, lines);
    }

    private static void createInfluxDb(String database) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        HttpRequest.Builder createRequest = HttpRequest
            .newBuilder(URI.create(INFLUX_URL + "/api/v3/configure/database"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"db\":\"" + database + "\"}"));
        if (!INFLUX_TOKEN.isBlank()) {
            createRequest.header("Authorization", "Bearer " + INFLUX_TOKEN);
        }
        HttpResponse<String> create = client.send(createRequest.build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(
            create.statusCode() < 400 || create.statusCode() == 409,
            "创建 InfluxDB 数据库失败: " + create.statusCode() + " " + create.body()
        );
    }

    private static long epochNanos(Instant instant) {
        return instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
    }

    private static void writeInfluxDb(String database, String lines) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        HttpRequest.Builder writeRequest = HttpRequest
            .newBuilder(URI.create(INFLUX_URL + "/api/v3/write_lp?db=" + database + "&precision=nanosecond"))
            .header("Content-Type", "text/plain; charset=utf-8")
            .POST(HttpRequest.BodyPublishers.ofString(lines));
        if (!INFLUX_TOKEN.isBlank()) {
            writeRequest.header("Authorization", "Bearer " + INFLUX_TOKEN);
        }
        HttpResponse<String> write = client.send(writeRequest.build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(write.statusCode() < 400, "写入 InfluxDB 测试数据失败: " + write.statusCode() + " " + write.body());
    }

    private static DataSourceDTO influxSource(String database) {
        DataSourceDTO source = new DataSourceDTO();
        source.setId("src-influx");
        source.setName("influx3");
        source.setType("INFLUXDB");
        source.setVersion("3.x");
        source.setUrl(INFLUX_URL);
        source.setSchemaName(database);
        Map<String, String> extra = new HashMap<>();
        extra.put("influx.token", INFLUX_TOKEN);
        source.setExtraParams(extra);
        return source;
    }

    private static DataSourceDTO mysqlTarget() {
        DataSourceDTO target = new DataSourceDTO();
        target.setId("tgt-mysql");
        target.setName("mysql");
        target.setType("MYSQL");
        target.setUrl(MYSQL_URL);
        target.setUsername(MYSQL_USER);
        target.setPassword(MYSQL_PASSWORD);
        target.setSchemaName(TARGET_SCHEMA);
        return target;
    }

    private static ETLTaskService etlTaskServiceFor(DataSourceDTO source, DataSourceDTO target) {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("src-influx")).thenReturn(Optional.of(source));
        when(dataSourceService.findOne("tgt-mysql")).thenReturn(Optional.of(target));
        return new ETLTaskService(
            mock(ETLTaskRepository.class),
            mock(ETLTaskDirectoryRepository.class),
            mock(ETLNodeRepository.class),
            mock(ETLEdgeRepository.class),
            null,
            new ETLNodeMapperImpl(),
            new ETLEdgeMapperImpl(),
            mock(JobService.class),
            dataSourceService,
            new ETLNodeTranslatorRegistry(Collections.emptyList())
        );
    }

    private static ETLNodeDTO etlNode(String code, String type, Map<String, Object> config) {
        ETLNodeDTO node = new ETLNodeDTO();
        node.setCode(code);
        node.setLabel(code);
        node.setType(type);
        node.setConfig(new JSONObject(config).toJSONString());
        return node;
    }

    private static ETLEdgeDTO etlEdge(String code, String source, String target) {
        ETLEdgeDTO edge = new ETLEdgeDTO();
        edge.setCode(code);
        edge.setSource(source);
        edge.setTarget(target);
        return edge;
    }

    private static DataSyncService serviceFor(DataSourceDTO source, DataSourceDTO target) {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne("src-influx")).thenReturn(Optional.of(source));
        when(dataSourceService.findOne("tgt-mysql")).thenReturn(Optional.of(target));
        return new DataSyncService(
            mock(DataSyncRepository.class),
            dataSourceService,
            mock(DataSyncTableConfigMapper.class),
            mock(DataSyncMapper.class),
            mock(DataSyncTableConfigRepository.class),
            mock(JobService.class),
            mock(MaterializeOptionsService.class)
        );
    }

    private static DataSyncDTO syncTask(String type, String database) {
        DataSyncDTO sync = new DataSyncDTO();
        sync.setJobName("influx-to-mysql-" + type);
        sync.setType(type);
        sync.setNamingStrategy("SOURCE");
        sync.setReadParallelism(1);
        sync.setWriteParallelism(1);
        sync.setSource("src-influx");
        sync.setTarget("tgt-mysql");
        List<DataSyncTableConfigDTO> tables = new ArrayList<>();
        tables.add(tableConfig(database, "cpu"));
        tables.add(tableConfig(database, "mem"));
        sync.setSelectedTables(tables);
        return sync;
    }

    private static DataSyncTableConfigDTO tableConfig(String sourceSchema, String table) {
        DataSyncTableConfigDTO config = new DataSyncTableConfigDTO();
        config.setSrcSchemaName(sourceSchema);
        config.setSrcTableName(table);
        config.setDesSchemaName(TARGET_SCHEMA);
        config.setDesTableName(table);
        return config;
    }

    private static void runJob(String jobJson) throws Exception {
        runJob(jobJson, "it-" + System.nanoTime(), new InMemoryStatusStorage());
    }

    private static void runJob(String jobJson, String jobCode, StatusStorageStrategy statusStorage) throws Exception {
        ETLFlowTask task = new ETLFlowTask();
        task.getContext().setJobCode(jobCode);
        task.setStatusStorageStrategy(statusStorage);
        task.runJob(jobJson);
    }

    private static void dropMysqlTables() throws Exception {
        try (Connection conn = DBUtils.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD); Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + TARGET_SCHEMA + ".cpu");
            st.execute("DROP TABLE IF EXISTS " + TARGET_SCHEMA + ".cpu_batch");
            st.execute("DROP TABLE IF EXISTS " + TARGET_SCHEMA + ".mem");
        }
    }

    private static Map<String, String> columnTypes(String table) throws Exception {
        Map<String, String> result = new HashMap<>();
        try (
            Connection conn = DBUtils.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT COLUMN_NAME, DATA_TYPE FROM information_schema.COLUMNS " +
                "WHERE TABLE_SCHEMA = '" + TARGET_SCHEMA + "' AND TABLE_NAME = '" + table + "'"
            )
        ) {
            while (rs.next()) {
                result.put(rs.getString(1).toLowerCase(), rs.getString(2).toLowerCase());
            }
        }
        return result;
    }

    private static int count(String table) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + TARGET_SCHEMA + "." + table)
        ) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private static void assertCpuRows() throws Exception {
        assertCpuRows("cpu");
    }

    private static void assertCpuRows(String table) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT `host`, `region`, `time`, `usage`, `active`, `count`, `note` FROM " +
                TARGET_SCHEMA +
                "." +
                table +
                " ORDER BY `time`"
            )
        ) {
            assertTrue(rs.next());
            assertEquals("s1", rs.getString("host"));
            assertEquals("east", rs.getString("region"));
            assertEquals("2024-01-01 00:00:00", rs.getString("time"));
            assertEquals(1.5d, rs.getDouble("usage"));
            assertEquals(true, rs.getBoolean("active"));
            assertEquals(null, rs.getObject("count"));
            assertEquals("ok", rs.getString("note"));
            assertTrue(rs.next());
            assertEquals("s2", rs.getString("host"));
            assertEquals("west", rs.getString("region"));
            assertEquals("2024-01-01 00:01:00", rs.getString("time"));
            assertEquals(2.0d, rs.getDouble("usage"));
            assertEquals(false, rs.getBoolean("active"));
            assertEquals(42L, rs.getLong("count"));
            assertEquals(null, rs.getString("note"));
        }
    }

    private static void assertMemRows() throws Exception {
        assertMemRows("mem");
    }

    private static void assertMemRows(String table) throws Exception {
        try (
            Connection conn = DBUtils.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery(
                "SELECT `host`, `time`, `free`, `ratio` FROM " + TARGET_SCHEMA + "." + table + " ORDER BY `time`"
            )
        ) {
            assertTrue(rs.next());
            assertEquals("s1", rs.getString("host"));
            assertEquals("2024-01-01 00:00:00", rs.getString("time"));
            assertEquals(1024L, rs.getLong("free"));
            assertEquals(0.25d, rs.getDouble("ratio"));
        }
    }

    private static String env(String key, String defaultValue) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    /** 允许显式传入空字符串（例如 MySQL root 空密码），仅在变量未设置时使用默认值。 */
    private static String envAllowBlank(String key, String defaultValue) {
        String value = System.getenv(key);
        return value == null ? defaultValue : value;
    }

    private static class InMemoryStatusStorage implements StatusStorageStrategy {

        private final Map<String, Map<String, Object>> store = new HashMap<>();

        @Override
        public synchronized boolean saveStatus(Map<String, Object> status, String jobCode) {
            store.put(jobCode, new HashMap<>(status));
            return true;
        }

        @Override
        public synchronized Map<String, Object> loadStatus(String jobCode) {
            Map<String, Object> status = store.get(jobCode);
            return status == null ? null : new HashMap<>(status);
        }

        @Override
        public synchronized boolean deleteStatus(String jobCode) {
            store.remove(jobCode);
            return true;
        }

        @Override
        public synchronized List<String> listJobCodes() {
            return new ArrayList<>(store.keySet());
        }

        public synchronized Map<String, Object> snapshot(String jobCode) {
            Map<String, Object> status = store.get(jobCode);
            return status == null ? null : new HashMap<>(status);
        }

        @Override
        public String getStrategyName() {
            return "InMemory";
        }
    }
}
