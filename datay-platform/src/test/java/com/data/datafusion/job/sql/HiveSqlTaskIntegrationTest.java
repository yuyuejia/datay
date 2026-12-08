package com.data.datafusion.job.sql;

import static org.assertj.core.api.Assertions.assertThat;

import com.alibaba.fastjson2.JSONObject;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.job.DatasourceInfo;
import com.data.metadata.DBType;
import com.data.metadata.util.DBUtils;
import com.data.metadata.util.DriverStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Hive SQL 任务端到端集成测试，默认跳过。
 *
 * <p>启动本地 HiveServer2 并将 {@code hive-jdbc-4.0.1-standalone.jar} 上传到
 * {@code drivers/hive/default/} 后，通过环境变量开启：
 * <pre>
 * HIVE_IT_URL='jdbc:hive2://127.0.0.1:10000/default' \
 * HIVE_IT_USER=hive \
 * HIVE_IT_PASSWORD=hive \
 * mvn -pl datay-platform test -Dtest=HiveSqlTaskIntegrationTest
 * </pre>
 *
 * <p>验证 SQL 任务通过 Hive 数据源执行建库、建表、写入和查询，并回读任务日志中的查询结果。</p>
 */
class HiveSqlTaskIntegrationTest {

    private static final String SCHEMA = "datay_hive_sql_it";
    private static final String TABLE = "sql_task_result";

    private DatasourceInfo info;

    @BeforeEach
    void setUp() {
        String url = System.getenv("HIVE_IT_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未设置 HIVE_IT_URL，跳过 Hive SQL 任务集成测试");
        Assumptions.assumeTrue(
            DriverStore.isDriverInstalled(DBType.HIVE),
            "Hive JDBC 驱动未安装，请先上传 hive-jdbc jar 到 drivers/hive/default/"
        );

        info = new DatasourceInfo();
        info.setType(DBType.HIVE.name());
        info.setUrl(url);
        info.setUsername(envOrDefault("HIVE_IT_USER", "hive"));
        info.setPassword(envOrDefault("HIVE_IT_PASSWORD", "hive"));
        info.setDbschema(SCHEMA);
    }

    @AfterEach
    void tearDown() {
        if (info == null) {
            return;
        }
        try (Connection connection = DBUtils.getConnection(info); Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + SCHEMA + " CASCADE");
        } catch (Exception ignored) {
            // 容器未启动时由 Assumptions 跳过，这里不阻断测试结束
        }
        DBUtils.closePool(info.getUrl(), info.getUsername());
    }

    @Test
    @Timeout(300000)
    void executesDdlInsertAndSelectThroughHiveSqlTask() throws Exception {
        String jobCode = "hive-sql-it-" + System.nanoTime();
        String instanceCode = "instance-" + System.nanoTime();
        String sql = "DROP DATABASE IF EXISTS " + SCHEMA + " CASCADE;\n" +
            "CREATE DATABASE " + SCHEMA + ";\n" +
            "CREATE TABLE " + SCHEMA + "." + TABLE + " (id INT, name STRING) STORED AS PARQUET;\n" +
            "INSERT INTO " + SCHEMA + "." + TABLE + " VALUES (1, 'alpha'), (2, 'beta');\n" +
            "SELECT id, name FROM " + SCHEMA + "." + TABLE + " ORDER BY id;\n";

        JobInstance instance = new JobInstance();
        instance.setJobCode(jobCode);
        instance.setInstanceCode(instanceCode);
        instance.setJobName("Hive SQL IT");
        instance.setType(TaskConstants.TASK_TYPE_SQL);
        instance.setJobContext(jobContext(sql));

        SqlTask task = new SqlTask(instance);
        String status = task.execute();

        assertThat(status).isEqualTo(TaskConstants.TASK_STATUS_SUCCESSFUL);
        assertThat(countRows()).isEqualTo(2);

        Path logFile = Paths.get(System.getProperty("user.dir"), "log", jobCode, instanceCode + ".log");
        assertThat(logFile).exists();
        String log = Files.readString(logFile, StandardCharsets.UTF_8);
        assertThat(log).contains("alpha", "beta");
    }

    private String jobContext(String sql) {
        JSONObject dataSource = new JSONObject();
        dataSource.put("type", DBType.HIVE.name());
        dataSource.put("url", info.getUrl());
        dataSource.put("username", info.getUsername());
        dataSource.put("password", info.getPassword());
        dataSource.put("driver", DBType.HIVE.getDriverClassName());
        dataSource.put("dbschema", SCHEMA);

        JSONObject context = new JSONObject();
        context.put("sql", sql);
        context.put("dataSource", dataSource);
        return context.toJSONString();
    }

    private int countRows() throws Exception {
        try (Connection connection = DBUtils.getConnection(info); Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + SCHEMA + "." + TABLE)) {
            assertThat(rs.next()).isTrue();
            return rs.getInt(1);
        }
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}