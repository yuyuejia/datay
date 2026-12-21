package com.data.metadata.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.datasource.provider.MysqlDataSourceProvider;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DBUtilsTableExistsTest {

    @Test
    void tableExistsEscapesWildcardsAndRejectsUnderscoreCollision() throws Exception {
        List<String[]> captured = new ArrayList<>();
        Connection connection = connectionReturning(captured, List.of("t_relevant_rg2pkg"));

        assertFalse(
            new MysqlDataSourceProvider().tableExists(
                connection,
                "iuap_apcom_ruleengine",
                "t_relevant_rg_pkg"
            )
        );
        assertEquals(1, captured.size());
        // catalog=schema(MySQL)、schemaPattern=null、tablePattern 已转义下划线
        assertEquals("iuap_apcom_ruleengine", captured.get(0)[0]);
        assertNull(captured.get(0)[1]);
        assertEquals("t\\_relevant\\_rg\\_pkg", captured.get(0)[2]);
    }

    @Test
    void tableExistsMatchesExactTableName() throws Exception {
        Connection connection = connectionReturning(
            new ArrayList<>(),
            List.of("t_relevant_rg2pkg", "t_relevant_rg_pkg")
        );

        assertTrue(
            new MysqlDataSourceProvider().tableExists(
                connection,
                "iuap_apcom_ruleengine",
                "t_relevant_rg_pkg"
            )
        );
    }

    @Test
    void utilsTableExistsEscapesSchemaAndTablePatterns() throws Exception {
        List<String[]> captured = new ArrayList<>();
        Connection connection = connectionReturning(captured, List.of("t_relevant_rg_pkg"));

        assertTrue(DBUtils.tableExists(connection, null, "demo_db", "t_relevant_rg_pkg"));
        assertEquals(1, captured.size());
        assertEquals("demo\\_db", captured.get(0)[1]);
        assertEquals("t\\_relevant\\_rg\\_pkg", captured.get(0)[2]);
    }

    private static Connection connectionReturning(List<String[]> captured, List<String> rows) {
        ResultSet resultSet = resultSet(rows);
        DatabaseMetaData metaData = (DatabaseMetaData) Proxy.newProxyInstance(
            DBUtilsTableExistsTest.class.getClassLoader(),
            new Class<?>[] { DatabaseMetaData.class },
            (proxy, method, args) -> {
                if ("getTables".equals(method.getName())) {
                    captured.add(new String[] { (String) args[0], (String) args[1], (String) args[2] });
                    return resultSet;
                }
                if ("getSearchStringEscape".equals(method.getName())) {
                    return "\\";
                }
                return defaultValue(method.getReturnType());
            }
        );
        return (Connection) Proxy.newProxyInstance(
            DBUtilsTableExistsTest.class.getClassLoader(),
            new Class<?>[] { Connection.class },
            (proxy, method, args) -> {
                if ("getMetaData".equals(method.getName())) {
                    return metaData;
                }
                return defaultValue(method.getReturnType());
            }
        );
    }

    private static ResultSet resultSet(List<String> tableNames) {
        int[] index = { -1 };
        return (ResultSet) Proxy.newProxyInstance(
            DBUtilsTableExistsTest.class.getClassLoader(),
            new Class<?>[] { ResultSet.class },
            (proxy, method, args) -> {
                if ("next".equals(method.getName())) {
                    index[0]++;
                    return index[0] < tableNames.size();
                }
                if ("getString".equals(method.getName()) && args != null && args.length == 1
                    && "TABLE_NAME".equals(args[0])) {
                    return tableNames.get(index[0]);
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
