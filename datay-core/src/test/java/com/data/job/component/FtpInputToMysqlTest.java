package com.data.job.component;

import com.data.job.ETLFlowTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockftpserver.fake.FakeFtpServer;
import org.mockftpserver.fake.UserAccount;
import org.mockftpserver.fake.filesystem.DirectoryEntry;
import org.mockftpserver.fake.filesystem.FileEntry;
import org.mockftpserver.fake.filesystem.UnixFakeFileSystem;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端验证：FTP 目录中的多个 CSV 文件 -> FtpInput 正则批量读取 -> MySQL。
 *
 * <p>依赖本机 MySQL（127.0.0.1:3306），可通过系统属性覆盖连接信息。
 * FTP 服务由 MockFtpServer 在本地随机端口启动，无需外部 FTP 环境。</p>
 */
public class FtpInputToMysqlTest {

    private static final String MYSQL_URL = System.getProperty("mysql.url",
        "jdbc:mysql://127.0.0.1:3306/test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai");
    private static final String MYSQL_USER = System.getProperty("mysql.username", "root");
    private static final String MYSQL_PASSWORD = System.getProperty("mysql.password", "1234qwer");
    private static final String DBSCHEMA = System.getProperty("mysql.dbschema", "test");

    private FakeFtpServer ftpServer;
    private UnixFakeFileSystem fileSystem;
    private int ftpPort;
    private String dynamicDateDir;

    @BeforeEach
    public void startFtpServer() throws Exception {
        ftpServer = new FakeFtpServer();
        ftpServer.setServerControlPort(0);
        ftpServer.addUserAccount(new UserAccount("etl", "secret", "/"));

        fileSystem = new UnixFakeFileSystem();
        fileSystem.add(new DirectoryEntry("/orders"));
        fileSystem.add(new FileEntry("/orders/orders_20260101.csv",
            "id,order_no,amount,created_at\n"
                + "101,SO-001,12.50,2026-01-01 09:00:00\n"
                + "102,SO-002,20.75,2026-01-01 10:30:00\n"));
        fileSystem.add(new FileEntry("/orders/orders_20260102.csv",
            "id,order_no,amount,created_at\n"
                + "103,SO-003,15.00,2026-01-02 09:15:00\n"
                + "104,SO-004,30.25,2026-01-02 11:45:00\n"));
        // 文本文件：按行解析为 content 字段
        fileSystem.add(new FileEntry("/orders/notes.txt", "first line\nsecond line\nthird line\n"));
        // 非 CSV 文件不应被 CSV 正则匹配
        fileSystem.add(new FileEntry("/orders/readme.txt", "ignore me"));

        // 动态日期目录：用于验证 remoteDir 中的 #{NOW...} 参数
        dynamicDateDir = "/orders/" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        fileSystem.add(new DirectoryEntry(dynamicDateDir));
        fileSystem.add(new FileEntry(dynamicDateDir + "/orders_dynamic.csv",
            "id,order_no,amount,created_at\n"
                + "201,SO-DYN-001,88.88,2026-01-03 08:00:00\n"));

        ftpServer.setFileSystem(fileSystem);
        ftpServer.start();
        ftpPort = ftpServer.getServerControlPort();
    }

    @AfterEach
    public void stopFtpServer() {
        if (ftpServer != null) {
            ftpServer.stop();
        }
    }

    @Test
    @Timeout(180000)
    public void testBatchFtpCsvToMysqlAppend() throws Exception {
        String targetTable = "ftp_orders_sync_verify";
        prepareTable(targetTable);

        ETLFlowTask runner = new ETLFlowTask();
        runner.runJob(buildJob(targetTable));

        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) AS cnt FROM " + targetTable)) {
                rs.next();
                assertEquals(4, rs.getInt("cnt"), "两个 FTP CSV 文件应同步 4 行到 MySQL");
            }
            try (ResultSet rs = stmt.executeQuery(
                "SELECT order_no, amount, created_at FROM " + targetTable + " WHERE id = 104")) {
                assertTrue(rs.next(), "id=104 应存在");
                assertEquals("SO-004", rs.getString("order_no"));
                assertEquals(new BigDecimal("30.25"), rs.getBigDecimal("amount"));
                assertTrue(rs.getTimestamp("created_at") != null);
            }
            try (ResultSet rs = stmt.executeQuery("SELECT SUM(amount) AS total FROM " + targetTable)) {
                rs.next();
                assertEquals(new BigDecimal("78.50"), rs.getBigDecimal("total"));
            }
            try (ResultSet rs = stmt.executeQuery(
                "SELECT COUNT(*) AS cnt FROM " + targetTable + " WHERE order_no LIKE 'SO-%'")) {
                rs.next();
                assertEquals(4, rs.getInt("cnt"));
            }
        }
    }

    @Test
    @Timeout(180000)
    public void testBatchFtpCsvToMysqlAutoCreate() throws Exception {
        String targetTable = "ftp_orders_autocreate_verify";
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS " + targetTable);
        }

        ETLFlowTask runner = new ETLFlowTask();
        runner.runJob(buildJob(targetTable));

        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) AS cnt FROM " + targetTable)) {
                rs.next();
                assertEquals(4, rs.getInt("cnt"));
            }
            try (ResultSet rs = stmt.executeQuery(
                "SELECT order_no FROM " + targetTable + " WHERE id = 103")) {
                assertTrue(rs.next());
                assertEquals("SO-003", rs.getString("order_no"));
            }
        }
    }

    @Test
    @Timeout(180000)
    public void testTextFileToMysql() throws Exception {
        String targetTable = "ftp_text_verify";
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS " + targetTable);
            stmt.execute("CREATE TABLE " + targetTable + " (content TEXT)");
        }

        ETLFlowTask runner = new ETLFlowTask();
        runner.runJob(buildJob(targetTable, "/orders", "^notes\\.txt$"));

        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SELECT content FROM " + targetTable + " ORDER BY content")) {
                java.util.List<String> contents = new java.util.ArrayList<>();
                while (rs.next()) {
                    contents.add(rs.getString("content"));
                }
                assertEquals(java.util.List.of("first line", "second line", "third line"), contents);
            }
        }
    }

    @Test
    @Timeout(180000)
    public void testDynamicDateDirectoryToMysql() throws Exception {
        String targetTable = "ftp_orders_dynamic_verify";
        prepareTable(targetTable);

        ETLFlowTask runner = new ETLFlowTask();
        runner.runJob(buildJob(targetTable, "/orders/#{NOW + 0d, yyyyMMdd}", "^orders_dynamic\\.csv$"));

        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) AS cnt FROM " + targetTable)) {
                rs.next();
                assertEquals(1, rs.getInt("cnt"), "动态日期目录中应同步 1 行");
            }
            try (ResultSet rs = stmt.executeQuery(
                "SELECT order_no, amount FROM " + targetTable + " WHERE id = 201")) {
                assertTrue(rs.next());
                assertEquals("SO-DYN-001", rs.getString("order_no"));
                assertEquals(new BigDecimal("88.88"), rs.getBigDecimal("amount"));
            }
        }
    }

    private String buildJob(String targetTable) {
        return buildJob(targetTable, "/orders", "^orders_.*\\.csv$");
    }

    private String buildJob(String targetTable, String remoteDir, String fileRegex) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"units\": [\n");
        sb.append("    {\n");
        sb.append("      \".id\": \"FtpInput\",\n");
        sb.append("      \".name\": \"FtpInput\",\n");
        sb.append("      \"protocol\": \"FTP\",\n");
        sb.append("      \"host\": \"127.0.0.1\",\n");
        sb.append("      \"port\": ").append(ftpPort).append(",\n");
        sb.append("      \"username\": \"etl\",\n");
        sb.append("      \"password\": \"secret\",\n");
        sb.append("      \"remoteDir\": \"").append(escapeJson(remoteDir)).append("\",\n");
        sb.append("      \"matchMode\": \"REGEX\",\n");
        sb.append("      \"fileRegex\": \"").append(escapeJson(fileRegex)).append("\",\n");
        sb.append("      \"fileFormat\": \"auto\",\n");
        sb.append("      \"csvHasHeader\": true,\n");
        sb.append("      \"batchSize\": 2\n");
        sb.append("    },\n");
        sb.append("    {\n");
        sb.append("      \".id\": \"StreamJdbcOutput\",\n");
        sb.append("      \".name\": \"StreamJdbcOutput\",\n");
        sb.append("      \"datasource\": {\n");
        sb.append("        \"type\": \"MYSQL\",\n");
        sb.append("        \"url\": \"").append(MYSQL_URL).append("\",\n");
        sb.append("        \"driver\": \"com.mysql.cj.jdbc.Driver\",\n");
        sb.append("        \"username\": \"").append(MYSQL_USER).append("\",\n");
        sb.append("        \"password\": \"").append(MYSQL_PASSWORD).append("\",\n");
        sb.append("        \"dbschema\": \"").append(DBSCHEMA).append("\"\n");
        sb.append("      },\n");
        sb.append("      \"table\": \"").append(targetTable).append("\",\n");
        sb.append("      \"schema\": \"").append(DBSCHEMA).append("\",\n");
        sb.append("      \"model\": \"append\"\n");
        sb.append("    }\n");
        sb.append("  ],\n");
        sb.append("  \"connections\": [\n");
        sb.append("    { \"sourceId\": \"FtpInput\", \"targetId\": \"StreamJdbcOutput\" }\n");
        sb.append("  ]\n");
        sb.append("}");
        return sb.toString();
    }

    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private void prepareTable(String targetTable) throws Exception {
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS " + targetTable);
            stmt.execute("CREATE TABLE " + targetTable + " ("
                + "id BIGINT PRIMARY KEY, "
                + "order_no VARCHAR(64), "
                + "amount DECIMAL(12,2), "
                + "created_at DATETIME"
                + ")");
        }
    }

    private Connection getConnection() throws Exception {
        Class.forName("com.mysql.cj.jdbc.Driver");
        return DriverManager.getConnection(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
    }
}
