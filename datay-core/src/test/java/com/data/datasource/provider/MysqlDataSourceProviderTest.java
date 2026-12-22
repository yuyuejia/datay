package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.IndexMeta;
import com.data.metadata.TableMeta;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MysqlDataSourceProviderTest {

    @Test
    void tableListIncludesViews() throws Exception {
        List<String> requestedTypes = new ArrayList<>();
        Connection connection = connectionCapturingTableTypes(requestedTypes);

        List<TableMeta> tables = new MysqlDataSourceProvider().getTables(connection, "demo", null, null);

        assertTrue(tables.isEmpty());
        assertTrue(requestedTypes.contains("TABLE"), "表清单应包含普通表，实际类型: " + requestedTypes);
        assertTrue(requestedTypes.contains("VIEW"), "表清单应包含视图，实际类型: " + requestedTypes);
    }

    @Test
    void quotesSchemaAndTableContainingHyphen() {
        MysqlDataSourceProvider provider = new MysqlDataSourceProvider();

        assertEquals("`ry-vue`.wln_shop_orders", provider.quoteSourceSchemaName("ry-vue") + ".wln_shop_orders");
        assertEquals("`order-items`", provider.quoteSourceTableName("order-items"));
        assertEquals(
            "`ry-vue`.wln_shop_orders",
            provider.qualifiedSourceTableName(new DatasourceInfo(), "ry-vue", "wln_shop_orders")
        );
        assertEquals(
            "`ry-vue`.wln_shop_orders",
            provider.qualifiedTableName(new DatasourceInfo(), "ry-vue", "wln_shop_orders")
        );
        assertEquals(
            "apptenant.`test-bys`",
            provider.qualifiedSourceTableName(new DatasourceInfo(), "apptenant", "test-bys")
        );
        // 普通标识符保持原有裸写形式，避免改变既有 SQL
        assertEquals("demo.orders", provider.qualifiedSourceTableName(new DatasourceInfo(), "demo", "orders"));
    }

    @Test
    void normalizesYearDateValueToYearNumber() {
        MysqlDataSourceProvider provider = new MysqlDataSourceProvider();
        ColumnMeta year = new ColumnMeta("c_year", "YEAR");

        assertEquals(2024, provider.normalizeReadValue(year, java.sql.Date.valueOf("2024-01-01")));
        assertEquals(2024, provider.normalizeReadValue(year, java.sql.Timestamp.valueOf("2024-01-01 00:00:00")));
        assertEquals(2024, provider.normalizeReadValue(year, 2024));
        assertNull(provider.normalizeReadValue(year, null));
        // 非 YEAR 列保持不变
        assertEquals("2024", provider.normalizeReadValue(new ColumnMeta("c", "VARCHAR"), "2024"));
    }

    @Test
    void readsTimestampAndDatetimeAsLocalDateTime() throws Exception {
        MysqlDataSourceProvider provider = new MysqlDataSourceProvider();
        LocalDateTime timestamp = LocalDateTime.of(2024, 3, 15, 12, 34, 56);
        LocalDateTime datetime = LocalDateTime.of(2024, 3, 15, 8, 0, 0);

        assertEquals(
            timestamp,
            provider.readSourceValue(localDateTimeResultSet(timestamp), 1, Types.TIMESTAMP, "TIMESTAMP", null)
        );
        assertEquals(
            datetime,
            provider.readSourceValue(localDateTimeResultSet(datetime), 1, Types.TIMESTAMP, "DATETIME", null)
        );
        assertEquals(
            timestamp,
            provider.readQueryValue(localDateTimeResultSet(timestamp), 1, Types.TIMESTAMP, "TIMESTAMP")
        );
        assertEquals(
            "2024-03-15 08:00:00",
            provider.readSourceValue(fallbackResultSet("2024-03-15 08:00:00"), 1, Types.DATE, "DATE", null)
        );
    }

    @Test
    void fallsBackWhenDriverDoesNotSupportLocalDateTime() throws Exception {
        MysqlDataSourceProvider provider = new MysqlDataSourceProvider();
        ResultSet unsupported = (ResultSet) Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] { ResultSet.class },
            (proxy, method, args) -> {
                if ("getObject".equals(method.getName()) && args != null && args.length == 2) {
                    throw new SQLFeatureNotSupportedException("unsupported");
                }
                if ("getObject".equals(method.getName())) {
                    return "2024-03-15 12:34:56.0";
                }
                throw new UnsupportedOperationException(method.getName());
            }
        );

        assertEquals(
            "2024-03-15 12:34:56.0",
            provider.readSourceValue(unsupported, 1, Types.TIMESTAMP, "TIMESTAMP", null)
        );
        assertEquals(
            "2024-03-15 12:34:56.0",
            provider.readQueryValue(unsupported, 1, Types.TIMESTAMP, "TIMESTAMP")
        );
    }

    @Test
    void filtersUnsupportedMysqlIndexTypesWhenReadingIndexes() throws Exception {
        List<Map<String, Object>> rows = List.of(
            indexRow("COLUMNAR", 1, "c1", null, "SE_SPECIFIC"),
            indexRow("COLUMNAR", 1, "c2", null, "SE_SPECIFIC"),
            indexRow("idx_btree", 1, "c1", null, "BTREE"),
            indexRow("uk_prefix", 0, "c3", 10, "BTREE"),
            indexRow("ft_text", 1, "c4", null, "FULLTEXT"),
            indexRow("sp_geo", 1, "c5", null, "SPATIAL")
        );
        Connection connection = connectionReturningQueryRows(rows, new ArrayList<>(), new ArrayList<>());

        List<IndexMeta> indexes = MysqlDataSourceProvider.readTableIndexes(connection, "demo", "t_test");

        assertEquals(
            List.of("idx_btree", "uk_prefix", "ft_text", "sp_geo"),
            indexes.stream().map(IndexMeta::getName).toList()
        );
        IndexMeta unique = indexes.stream().filter(i -> "uk_prefix".equals(i.getName())).findFirst().orElseThrow();
        assertTrue(unique.isUnique());
        assertEquals(10, unique.getColumnPrefixes().get("c3"));
        assertEquals("FULLTEXT", indexes.get(2).getType());
        assertEquals("SPATIAL", indexes.get(3).getType());
    }

    /**
     * 构造只用于捕获 {@link DatabaseMetaData#getTables} 类型参数的 JDBC 代理，返回空结果集。
     */
    private static Connection connectionCapturingTableTypes(List<String> requestedTypes) {
        ResultSet emptyResultSet = (ResultSet) Proxy.newProxyInstance(
            MysqlDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { ResultSet.class },
            (proxy, method, args) -> {
                if ("next".equals(method.getName())) {
                    return false;
                }
                return defaultValue(method.getReturnType());
            }
        );
        DatabaseMetaData metaData = (DatabaseMetaData) Proxy.newProxyInstance(
            MysqlDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { DatabaseMetaData.class },
            (proxy, method, args) -> {
                if ("getTables".equals(method.getName())) {
                    Collections.addAll(requestedTypes, (String[]) args[3]);
                    return emptyResultSet;
                }
                return defaultValue(method.getReturnType());
            }
        );
        return (Connection) Proxy.newProxyInstance(
            MysqlDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { Connection.class },
            (proxy, method, args) -> {
                if ("getMetaData".equals(method.getName())) {
                    return metaData;
                }
                return defaultValue(method.getReturnType());
            }
        );
    }

    private static ResultSet localDateTimeResultSet(LocalDateTime value) {
        return (ResultSet) Proxy.newProxyInstance(
            MysqlDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { ResultSet.class },
            (proxy, method, args) -> {
                if ("getObject".equals(method.getName()) && args != null && args.length == 2) {
                    if (LocalDateTime.class.equals(args[1])) {
                        return value;
                    }
                }
                throw new UnsupportedOperationException(method.getName());
            }
        );
    }

    private static ResultSet fallbackResultSet(Object value) {
        return (ResultSet) Proxy.newProxyInstance(
            MysqlDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { ResultSet.class },
            (proxy, method, args) -> {
                if ("getObject".equals(method.getName()) && args != null && args.length == 1) {
                    return value;
                }
                throw new UnsupportedOperationException(method.getName());
            }
        );
    }

    private static Map<String, Object> indexRow(
        String indexName,
        int nonUnique,
        String columnName,
        Integer subPart,
        String indexType
    ) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("INDEX_NAME", indexName);
        row.put("NON_UNIQUE", nonUnique);
        row.put("COLUMN_NAME", columnName);
        row.put("SUB_PART", subPart);
        row.put("INDEX_TYPE", indexType);
        return row;
    }

    private static Connection connectionReturningQueryRows(
        List<Map<String, Object>> rows,
        List<String> capturedSql,
        List<List<String>> capturedParams
    ) {
        return (Connection) Proxy.newProxyInstance(
            MysqlDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { Connection.class },
            (proxy, method, args) -> {
                if ("prepareStatement".equals(method.getName())) {
                    String sql = (String) args[0];
                    capturedSql.add(sql);
                    List<String> bound = new ArrayList<>();
                    capturedParams.add(bound);
                    return (PreparedStatement) Proxy.newProxyInstance(
                        MysqlDataSourceProviderTest.class.getClassLoader(),
                        new Class<?>[] { PreparedStatement.class },
                        (psProxy, psMethod, psArgs) -> {
                            if ("setString".equals(psMethod.getName())) {
                                bound.add((String) psArgs[1]);
                                return null;
                            }
                            if ("executeQuery".equals(psMethod.getName())) {
                                return resultSet(rows);
                            }
                            if ("close".equals(psMethod.getName())) {
                                return null;
                            }
                            return defaultValue(psMethod.getReturnType());
                        }
                    );
                }
                return defaultValue(method.getReturnType());
            }
        );
    }

    private static ResultSet resultSet(List<Map<String, Object>> rows) {
        int[] index = { -1 };
        boolean[] wasNull = { false };
        return (ResultSet) Proxy.newProxyInstance(
            MysqlDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { ResultSet.class },
            (proxy, method, args) -> {
                if ("next".equals(method.getName())) {
                    index[0]++;
                    return index[0] < rows.size();
                }
                if ("getString".equals(method.getName()) && args != null && args.length == 1 && args[0] instanceof String) {
                    Object value = rows.get(index[0]).get(args[0]);
                    wasNull[0] = value == null;
                    return value == null ? null : value.toString();
                }
                if ("getInt".equals(method.getName()) && args != null && args.length == 1 && args[0] instanceof String) {
                    Object value = rows.get(index[0]).get(args[0]);
                    wasNull[0] = value == null;
                    return value == null ? 0 : ((Number) value).intValue();
                }
                if ("wasNull".equals(method.getName())) {
                    return wasNull[0];
                }
                if ("close".equals(method.getName())) {
                    return null;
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
