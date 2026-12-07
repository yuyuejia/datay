package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.TableMeta;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class TrinoDataSourceProviderTest {

    @Test
    void usesExplicitCatalogForTableList() throws Exception {
        List<String> requestedCatalogs = new ArrayList<>();
        Connection connection = connectionCapturingTables(requestedCatalogs, new ArrayList<>(), "hive");

        new TrinoDataSourceProvider().getTables(connection, "iceberg", "analytics", null, null);

        assertEquals(List.of("iceberg"), requestedCatalogs);
    }

    @Test
    void fallsBackToCurrentCatalogForTableList() throws Exception {
        List<String> requestedCatalogs = new ArrayList<>();
        Connection connection = connectionCapturingTables(requestedCatalogs, new ArrayList<>(), "hive");

        new TrinoDataSourceProvider().getTables(connection, "analytics", null, null);

        assertEquals(List.of("hive"), requestedCatalogs, "未显式传入 catalog 时应使用连接当前 catalog");
    }

    @Test
    void tableListIncludesMaterializedViews() throws Exception {
        List<String> requestedTypes = new ArrayList<>();
        Connection connection = connectionCapturingTables(new ArrayList<>(), requestedTypes, "hive");

        List<TableMeta> tables = new TrinoDataSourceProvider().getTables(connection, "analytics", null, null);

        assertTrue(tables.isEmpty());
        assertTrue(requestedTypes.contains("TABLE"), "表清单应包含普通表，实际类型: " + requestedTypes);
        assertTrue(requestedTypes.contains("VIEW"), "表清单应包含视图，实际类型: " + requestedTypes);
        assertTrue(requestedTypes.contains("MATERIALIZED VIEW"), "表清单应包含物化视图，实际类型: " + requestedTypes);
    }

    @Test
    void descriptorDeclaresUploadedDriverAndCatalogUrl() {
        TrinoDataSourceProvider provider = new TrinoDataSourceProvider();

        assertEquals("TRINO", provider.typeName());
        assertTrue(provider.supportsUrl("jdbc:trino://localhost:8080/hive"));
        assertEquals("8080", provider.descriptors().get(0).getDefaultPort());
        assertFalse(provider.descriptors().get(0).isDriverPreinstalled());
    }

    private static Connection connectionCapturingTables(
        List<String> requestedCatalogs,
        List<String> requestedTypes,
        String currentCatalog
    ) {
        ResultSet emptyResultSet = (ResultSet) Proxy.newProxyInstance(
            TrinoDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { ResultSet.class },
            (proxy, method, args) -> {
                if ("next".equals(method.getName())) {
                    return false;
                }
                return defaultValue(method.getReturnType());
            }
        );
        DatabaseMetaData metaData = (DatabaseMetaData) Proxy.newProxyInstance(
            TrinoDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { DatabaseMetaData.class },
            (proxy, method, args) -> {
                if ("getTables".equals(method.getName())) {
                    requestedCatalogs.add((String) args[0]);
                    Collections.addAll(requestedTypes, (String[]) args[3]);
                    return emptyResultSet;
                }
                return defaultValue(method.getReturnType());
            }
        );
        return (Connection) Proxy.newProxyInstance(
            TrinoDataSourceProviderTest.class.getClassLoader(),
            new Class<?>[] { Connection.class },
            (proxy, method, args) -> {
                if ("getMetaData".equals(method.getName())) {
                    return metaData;
                }
                if ("getCatalog".equals(method.getName())) {
                    return currentCatalog;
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
