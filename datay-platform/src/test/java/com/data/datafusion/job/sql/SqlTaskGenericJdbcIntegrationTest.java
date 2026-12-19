package com.data.datafusion.job.sql;

import static org.assertj.core.api.Assertions.assertThat;

import com.alibaba.fastjson2.JSONObject;
import com.data.datafusion.domain.JobInstance;
import com.data.datafusion.job.TaskConstants;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.job.DatasourceInfo;
import com.data.metadata.util.DBUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 通用 JDBC SQL 任务真实库集成测试：验证 SQL 任务上下文保留并恢复 {@code extraParams}
 * （驱动类、外部驱动 Jar、测试查询），能够实际执行 SQL。
 *
 * <p>通过环境变量开启，默认连接已运行的 SQL Server 测试容器：</p>
 * <pre>
 * SQLSERVER_IT_URL='jdbc:sqlserver://127.0.0.1:14333;databaseName=datay_cdc;encrypt=true;trustServerCertificate=true' \
 * SQLSERVER_IT_USER=datay SQLSERVER_IT_PASSWORD='Datay123456!' \
 * mvn -pl datay-platform test -Dtest=SqlTaskGenericJdbcIntegrationTest
 * </pre>
 */
class SqlTaskGenericJdbcIntegrationTest {

    private static final String DRIVER_CLASS = "com.microsoft.sqlserver.jdbc.SQLServerDriver";

    @Test
    @Timeout(120000)
    void executesSqlWithExternalDriverJarFromExtraParams() throws Exception {
        String url = System.getenv("SQLSERVER_IT_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未设置 SQLSERVER_IT_URL，跳过");
        Path driverJar = findDriverJar();
        Assumptions.assumeTrue(driverJar != null, "未找到 SQL Server JDBC 驱动 Jar，跳过");

        String username = envOrDefault("SQLSERVER_IT_USER", "datay");
        String password = envOrDefault("SQLSERVER_IT_PASSWORD", "Datay123456!");
        String table = "datay_sql_task_it_" + System.nanoTime();

        Map<String, String> extraParams = new LinkedHashMap<>();
        extraParams.put("jdbc.driverClass", DRIVER_CLASS);
        extraParams.put("jdbc.driverJar", driverJar.toAbsolutePath().toString());
        extraParams.put("jdbc.testQuery", "SELECT 1");

        DataSourceDTO dto = new DataSourceDTO();
        dto.setType("JDBC");
        dto.setUrl(url);
        dto.setUsername(username);
        dto.setPassword(password);
        dto.setSchemaName("dbo");
        dto.setExtraParams(extraParams);

        JSONObject connection = SqlTaskContextAssembler.buildConnectionContext(dto, null);
        String sql =
            "IF OBJECT_ID(N'dbo." + table + "', N'U') IS NOT NULL DROP TABLE dbo." + table + ";\n" +
            "CREATE TABLE dbo." + table + " (id INT PRIMARY KEY, name NVARCHAR(50));\n" +
            "INSERT INTO dbo." + table + " VALUES (1, N'alpha'), (2, N'beta');\n";

        JSONObject context = new JSONObject();
        context.put("sql", sql);
        context.put("dataSource", connection);

        String jobCode = "generic-jdbc-sql-it-" + System.nanoTime();
        JobInstance instance = new JobInstance();
        instance.setJobCode(jobCode);
        instance.setInstanceCode("instance-" + System.nanoTime());
        instance.setJobName("Generic JDBC SQL IT");
        instance.setType(TaskConstants.TASK_TYPE_SQL);
        instance.setJobContext(context.toJSONString());

        SqlTask task = new SqlTask(instance);
        String status = task.execute();
        assertThat(status).isEqualTo(TaskConstants.TASK_STATUS_SUCCESSFUL);

        DatasourceInfo info = new DatasourceInfo();
        info.setType("JDBC");
        info.setUrl(url);
        info.setUsername(username);
        info.setPassword(password);
        info.setDbschema("dbo");
        info.setExtraParams(extraParams);
        try (Connection db = DBUtils.getConnection(info); Statement stmt = db.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM dbo." + table)) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isEqualTo(2);
            }
            stmt.execute("DROP TABLE dbo." + table);
        } finally {
            DBUtils.closePool(url, username);
        }
    }

    private static Path findDriverJar() {
        String[] candidates = {
            "../drivers/sqlserver/default/mssql-jdbc-12.4.2.jre11.jar",
            "drivers/sqlserver/default/mssql-jdbc-12.4.2.jre11.jar",
            "../datay-core/drivers/sqlserver/default/mssql-jdbc-12.4.2.jre11.jar",
        };
        for (String candidate : candidates) {
            Path path = Paths.get(candidate);
            if (Files.isRegularFile(path)) {
                return path;
            }
        }
        return null;
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
