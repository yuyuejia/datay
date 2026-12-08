package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HiveTableWriterTest {

    @Test
    void supportsOnlyInsertAppendAndOverwrite() {
        assertTrue(HiveTableWriter.INSTANCE.supports("INSERT"));
        assertTrue(HiveTableWriter.INSTANCE.supports("append"));
        assertTrue(HiveTableWriter.INSTANCE.supports("OVERWRITE"));
        assertTrue(!HiveTableWriter.INSTANCE.supports("UPDATE"));
        assertTrue(!HiveTableWriter.INSTANCE.supports("DELETE"));
        assertTrue(!HiveTableWriter.INSTANCE.supports(null));
    }

    @Test
    void writesMultiRowInsertInSingleStatement() throws SQLException {
        FakeJdbc jdbc = new FakeJdbc();
        JSONArray records = new JSONArray();
        records.add(record(1, "Ada"));
        records.add(record(2, "Bob"));

        String mode = HiveTableWriter.INSTANCE.write(jdbc.connection(), table(), records, "INSERT", null);

        assertTrue(mode.contains("Hive"));
        assertEquals(1, jdbc.preparedSqls.size());
        assertEquals(
            "INSERT INTO TABLE `default`.`students` VALUES (?, ?), (?, ?)",
            jdbc.preparedSqls.get(0)
        );
        assertEquals(List.of(1, "Ada", 2, "Bob"), jdbc.parameters);
        assertEquals(1, jdbc.preparedExecutions);
    }

    @Test
    void overwriteUsesOverwriteForFirstChunkAndInsertForFollowingChunks() throws SQLException {
        FakeJdbc jdbc = new FakeJdbc();
        JSONArray records = new JSONArray();
        for (int i = 0; i < 501; i++) {
            records.add(record(i, "name-" + i));
        }

        HiveTableWriter.INSTANCE.write(jdbc.connection(), table(), records, "OVERWRITE", null);

        assertEquals(2, jdbc.preparedSqls.size());
        assertTrue(jdbc.preparedSqls.get(0).startsWith("INSERT OVERWRITE TABLE `default`.`students`"));
        assertTrue(jdbc.preparedSqls.get(1).startsWith("INSERT INTO TABLE `default`.`students`"));
        assertEquals(2, jdbc.preparedExecutions);
    }

    @Test
    void emptyOverwriteTruncatesExistingTable() throws SQLException {
        FakeJdbc jdbc = new FakeJdbc();

        HiveTableWriter.INSTANCE.write(jdbc.connection(), table(), new JSONArray(), "OVERWRITE", null);

        assertEquals(List.of("TRUNCATE TABLE `default`.`students`"), jdbc.statementUpdates);
        assertEquals(0, jdbc.preparedSqls.size());
    }

    @Test
    void writesMappedColumnsInTargetOrder() throws SQLException {
        FakeJdbc jdbc = new FakeJdbc();
        JSONArray records = new JSONArray();
        JSONObject record = new JSONObject();
        record.put("src_id", 7);
        record.put("src_name", "Grace");
        record.put("unused", "x");
        records.add(record);
        Map<String, String> mapping = new LinkedHashMap<>();
        mapping.put("id", "src_id");
        mapping.put("name", "src_name");

        HiveTableWriter.INSTANCE.write(jdbc.connection(), table(), records, "APPEND", mapping);

        assertEquals("INSERT INTO TABLE `default`.`students` VALUES (?, ?)", jdbc.preparedSqls.get(0));
        assertEquals(List.of(7, "Grace"), jdbc.parameters);
    }

    @Test
    void bindsNullForUnmappedTargetColumns() throws SQLException {
        FakeJdbc jdbc = new FakeJdbc();
        JSONArray records = new JSONArray();
        JSONObject record = new JSONObject();
        record.put("src_id", 7);
        record.put("src_name", "Grace");
        records.add(record);
        Map<String, String> mapping = new LinkedHashMap<>();
        mapping.put("id", "src_id");
        mapping.put("name", "src_name");

        HiveTableWriter.INSTANCE.write(jdbc.connection(), tableWithAge(), records, "APPEND", mapping);

        assertEquals("INSERT INTO TABLE `default`.`students` VALUES (?, ?, ?)", jdbc.preparedSqls.get(0));
        assertEquals(Arrays.asList(7, "Grace", null), jdbc.parameters);
    }

    @Test
    void rejectsUnsupportedWriteMode() {
        FakeJdbc jdbc = new FakeJdbc();

        assertThrows(
            SQLException.class,
            () -> HiveTableWriter.INSTANCE.write(jdbc.connection(), table(), new JSONArray(), "UPDATE", null)
        );
    }

    private static JSONObject record(int id, String name) {
        JSONObject record = new JSONObject();
        record.put("id", id);
        record.put("name", name);
        return record;
    }

    private static TableMeta table() {
        TableMeta table = new TableMeta("students");
        table.setSchema("default");
        table.addColumn(new ColumnMeta("id", "INT"));
        table.addColumn(new ColumnMeta("name", "STRING"));
        return table;
    }

    private static TableMeta tableWithAge() {
        TableMeta table = table();
        table.addColumn(new ColumnMeta("age", "INT"));
        return table;
    }

    /**
     * 轻量 JDBC 代理：记录 SQL、参数与执行次数，避免引入 Mockito。
     */
    private static final class FakeJdbc {

        private final List<String> preparedSqls = new ArrayList<>();
        private final List<Object> parameters = new ArrayList<>();
        private final List<String> statementUpdates = new ArrayList<>();
        private int preparedExecutions;

        private Connection connection() {
            return (Connection) Proxy.newProxyInstance(
                HiveTableWriterTest.class.getClassLoader(),
                new Class<?>[] { Connection.class },
                (proxy, method, args) -> {
                    if ("prepareStatement".equals(method.getName())) {
                        return preparedStatement((String) args[0]);
                    }
                    if ("createStatement".equals(method.getName())) {
                        return statement();
                    }
                    return defaultValue(method.getReturnType());
                }
            );
        }

        private PreparedStatement preparedStatement(String sql) {
            preparedSqls.add(sql);
            return (PreparedStatement) Proxy.newProxyInstance(
                HiveTableWriterTest.class.getClassLoader(),
                new Class<?>[] { PreparedStatement.class },
                (proxy, method, args) -> {
                    if ("setNull".equals(method.getName())) {
                        parameters.add(null);
                        return null;
                    }
                    if (method.getName().startsWith("set") && args != null && args.length == 2) {
                        parameters.add(args[1]);
                        return null;
                    }
                    if ("executeUpdate".equals(method.getName())) {
                        preparedExecutions++;
                        return 1;
                    }
                    return defaultValue(method.getReturnType());
                }
            );
        }

        private Statement statement() {
            return (Statement) Proxy.newProxyInstance(
                HiveTableWriterTest.class.getClassLoader(),
                new Class<?>[] { Statement.class },
                (proxy, method, args) -> {
                    if ("executeUpdate".equals(method.getName()) && args != null && args.length == 1) {
                        statementUpdates.add((String) args[0]);
                        return 0;
                    }
                    return defaultValue(method.getReturnType());
                }
            );
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) {
                return false;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            return null;
        }
    }
}
