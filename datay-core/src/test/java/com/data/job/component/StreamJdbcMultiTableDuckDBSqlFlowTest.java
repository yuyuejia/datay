package com.data.job.component;

import com.data.job.ETLFlowTask;
import com.data.metadata.util.DBUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 端到端回归：多表 {@code StreamJdbcInput → DuckDBWrite(不配置表名) → DuckDBSql → StreamJdbcOutput(不配置表名)}。
 *
 * <p>DuckDBWrite 不配置 table 时，应按上游 FlowFile 携带的表名分别建表；
 * DuckDBSql 再从这些表做关联查询，StreamJdbcOutput 不配置 table 时按 DuckDBSql 的输出表名写目标表。
 */
public class StreamJdbcMultiTableDuckDBSqlFlowTest {

    @Test
    @Timeout(180000)
    public void testMultiTableDuckDBWriteWithoutTableName() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");

        File src = new File("target/test-multi-src.duckdb");
        File tgt = new File("target/test-multi-tgt.duckdb");
        deleteIfExists(src);
        deleteIfExists(tgt);

        String srcUrl = "jdbc:duckdb:" + src.getAbsolutePath();
        String tgtUrl = "jdbc:duckdb:" + tgt.getAbsolutePath();

        try (Connection conn = DriverManager.getConnection(srcUrl); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE src_orders (id INTEGER, customer_id INTEGER, amount DECIMAL(18,2))");
            st.execute("CREATE TABLE src_customers (id INTEGER, name VARCHAR)");
            st.execute("INSERT INTO src_orders VALUES (1, 10, 100.50), (2, 10, 200.00), (3, 20, 50.25)");
            st.execute("INSERT INTO src_customers VALUES (10, 'Alice'), (20, 'Bob')");
        }

        String sql = "SELECT c.name AS customer_name, o.id AS order_id, o.amount " +
            "FROM src_orders o JOIN src_customers c ON o.customer_id = c.id ORDER BY o.id";

        String job = "{\n" +
            "  \"units\": [\n" +
            "    {\".id\":\"n1\",\".name\":\"StreamJdbcInput\",\"schema\":\"main\",\"table\":\"src_orders,src_customers\"," +
            "     \"parallelism\":\"1\",\"sourceId\":{\"url\":\"" + srcUrl + "\",\"driver\":\"org.duckdb.DuckDBDriver\"," +
            "\"username\":\"\",\"password\":\"\",\"dbschema\":\"main\"}},\n" +
            "    {\".id\":\"n2\",\".name\":\"DuckDBWrite\",\"model\":\"overwrite\"},\n" +
            "    {\".id\":\"n3\",\".name\":\"DuckDBSql\",\"sql\":\"" + sql.replace("\"", "\\\"") + "\",\"outputTable\":\"joined_orders\"},\n" +
            "    {\".id\":\"n4\",\".name\":\"StreamJdbcOutput\"," +
            "     \"sourceId\":{\"url\":\"" + tgtUrl + "\",\"driver\":\"org.duckdb.DuckDBDriver\"," +
            "\"username\":\"\",\"password\":\"\",\"dbschema\":\"main\"}," +
            "     \"schema\":\"main\",\"table\":\"\",\"model\":\"overwrite\"}\n" +
            "  ],\n" +
            "  \"connections\": [\n" +
            "    {\"sourceId\":\"n1\",\"targetId\":\"n2\",\"sourcePort\":0},\n" +
            "    {\"sourceId\":\"n2\",\"targetId\":\"n3\",\"sourcePort\":0},\n" +
            "    {\"sourceId\":\"n3\",\"targetId\":\"n4\",\"sourcePort\":0}\n" +
            "  ]\n" +
            "}";

        assertDoesNotThrow(() -> new ETLFlowTask().runJob(job));

        List<String> actual = new ArrayList<>();
        try (Connection conn = DBUtils.getConnection(tgtUrl, "", ""); Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT customer_name, order_id, amount FROM joined_orders ORDER BY order_id")) {
            while (rs.next()) {
                actual.add(rs.getString(1) + "|" + rs.getInt(2) + "|" + rs.getBigDecimal(3).setScale(2, java.math.RoundingMode.UNNECESSARY));
            }
            assertEquals(3, actual.size());
            assertEquals("Alice|1|100.50", actual.get(0));
            assertEquals("Alice|2|200.00", actual.get(1));
            assertEquals("Bob|3|50.25", actual.get(2));
        }
    }

    private void deleteIfExists(File file) {
        if (file.exists() && !file.delete()) {
            throw new IllegalStateException("无法删除测试文件: " + file.getAbsolutePath());
        }
    }
}
