package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.ZoneId;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * MySQL 全量同步日期时间字段的时区回归测试。
 *
 * <p>源库/目标库会话时区为 +08:00，JDBC URL 指定 {@code serverTimezone=Asia/Shanghai}，
 * 而 JVM 默认时区为 UTC（常见于容器环境）。验证 {@code DATETIME} 与 {@code TIMESTAMP}
 * 同步后均保持源库墙上时间，不因 JVM 时区产生 8 小时偏移。</p>
 */
public class MysqlTimeZoneSyncIntegrationTest {

    private static final String SRC_URL =
        "jdbc:mysql://127.0.0.1:3306/test?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=true";
    private static final String SRC_USER = "root";
    private static final String SRC_PASSWORD = "1234qwer";
    private static final String DST_URL =
        "jdbc:mysql://127.0.0.1:13306/test?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=true";
    private static final String DST_USER = "root";
    private static final String DST_PASSWORD = "Datay@12345";

    private static final String TABLE = "datay_mysql_tz_sync_temp";
    private static final String DDL = "CREATE TABLE `" + TABLE + "` (" +
        "`ID` int(10) unsigned NOT NULL COMMENT '单位ID'," +
        "`CompanyName` varchar(250) DEFAULT NULL COMMENT '单位名称'," +
        "`CreateTime` datetime DEFAULT NULL COMMENT '创建时间'," +
        "`UpdateTime` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间'," +
        "PRIMARY KEY (`ID`)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";

    @Test
    @Timeout(180000)
    public void syncPreservesDatetimeAndTimestampWhenJvmTimezoneDiffersFromServer() throws Exception {
        assumeTrue(canConnect(SRC_URL, SRC_USER, SRC_PASSWORD), "源 MySQL 3306 不可用，跳过");
        assumeTrue(canConnect(DST_URL, DST_USER, DST_PASSWORD), "目标 MySQL 13306 不可用，跳过");

        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            assertEquals("UTC", ZoneId.systemDefault().getId());
            closePools();

            execute(SRC_URL, SRC_USER, SRC_PASSWORD, "DROP TABLE IF EXISTS `" + TABLE + "`");
            execute(SRC_URL, SRC_USER, SRC_PASSWORD, DDL);
            execute(
                SRC_URL,
                SRC_USER,
                SRC_PASSWORD,
                "INSERT INTO `" + TABLE + "` (`ID`, `CompanyName`, `CreateTime`, `UpdateTime`) " +
                    "VALUES (1, 'A', '2024-03-15 12:34:56', '2024-03-15 12:34:56')"
            );
            execute(DST_URL, DST_USER, DST_PASSWORD, "DROP TABLE IF EXISTS `" + TABLE + "`");
            execute(DST_URL, DST_USER, DST_PASSWORD, DDL);

            String sourceConfig = "\"type\":\"mysql\",\"url\":\"" + SRC_URL +
                "\",\"driver\":\"com.mysql.cj.jdbc.Driver\",\"username\":\"" + SRC_USER +
                "\",\"password\":\"" + SRC_PASSWORD + "\",\"dbschema\":\"test\"";
            String targetConfig = "\"type\":\"mysql\",\"url\":\"" + DST_URL +
                "\",\"driver\":\"com.mysql.cj.jdbc.Driver\",\"username\":\"" + DST_USER +
                "\",\"password\":\"" + DST_PASSWORD + "\",\"dbschema\":\"test\"";
            String job = """
                {
                  "units": [
                    { ".id": "source", ".name": "StreamJdbcInput", "sourceId": {%s}, "schema": "test", "table": "%s" },
                    { ".id": "sink", ".name": "StreamJdbcOutput", "sourceId": {%s}, "schema": "test", "table": "%s", "model": "overwrite" }
                  ],
                  "connections": [ { "sourceId": "source", "targetId": "sink", "sourcePort": 0 } ],
                  "version": "1.0.0"
                }
                """.formatted(sourceConfig, TABLE, targetConfig, TABLE);

            new ETLFlowTask().runJob(job);

            assertEquals("2024-03-15 12:34:56|2024-03-15 12:34:56", rowValues(SRC_URL, SRC_USER, SRC_PASSWORD));
            assertEquals("2024-03-15 12:34:56|2024-03-15 12:34:56", rowValues(DST_URL, DST_USER, DST_PASSWORD));
        } finally {
            TimeZone.setDefault(original);
            closePools();
            dropQuietly(SRC_URL, SRC_USER, SRC_PASSWORD);
            dropQuietly(DST_URL, DST_USER, DST_PASSWORD);
        }
    }

    private static boolean canConnect(String url, String user, String password) {
        try (Connection conn = DriverManager.getConnection(url, user, password)) {
            return conn.isValid(3);
        } catch (Exception e) {
            return false;
        }
    }

    private static String rowValues(String url, String user, String password) throws SQLException {
        try (
            Connection conn = DriverManager.getConnection(url, user, password);
            Statement st = conn.createStatement();
            ResultSet rs = st.executeQuery("SELECT CreateTime, UpdateTime FROM `" + TABLE + "` WHERE ID=1")
        ) {
            if (!rs.next()) {
                return "<no row>";
            }
            return rs.getString(1) + "|" + rs.getString(2);
        }
    }

    private static void execute(String url, String user, String password, String sql) throws SQLException {
        try (Connection conn = DriverManager.getConnection(url, user, password);
             Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private static void dropQuietly(String url, String user, String password) {
        try {
            execute(url, user, password, "DROP TABLE IF EXISTS `" + TABLE + "`");
        } catch (Exception ignored) {
            // 清理失败不影响测试结果
        }
    }

    private static void closePools() {
        DBUtils.closePool(SRC_URL, SRC_USER);
        DBUtils.closePool(DST_URL, DST_USER);
    }
}
