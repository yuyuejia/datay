package com.data.metadata.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.data.metadata.TableMeta;
import java.lang.reflect.Proxy;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/**
 * 验证结果集元数据使用 SQL 列别名（如 {@code no AS car_no}），
 * 避免下游拿到的字段名仍是原始列名 {@code no}。
 */
class DBUtilsResultColumnAliasTest {

    @Test
    void usesColumnLabelWhenAliasPresent() throws SQLException {
        ResultSetMetaData metaData = metaData("no", "car_no");

        TableMeta tableMeta = DBUtils.getTableMetaFromResultSet(metaData);

        assertEquals(1, tableMeta.columns().size());
        assertEquals("car_no", tableMeta.columns().get(0).getName());
        assertEquals("car_no", DBUtils.getResultColumnName(metaData, 1));
    }

    @Test
    void fallsBackToColumnNameWhenLabelMissing() throws SQLException {
        ResultSetMetaData metaData = metaData("no", "  ");

        TableMeta tableMeta = DBUtils.getTableMetaFromResultSet(metaData);

        assertEquals("no", tableMeta.columns().get(0).getName());
        assertEquals("no", DBUtils.getResultColumnName(metaData, 1));
    }

    private static ResultSetMetaData metaData(String columnName, String columnLabel) {
        return (ResultSetMetaData) Proxy.newProxyInstance(
            DBUtilsResultColumnAliasTest.class.getClassLoader(),
            new Class<?>[] { ResultSetMetaData.class },
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getColumnCount":
                        return 1;
                    case "getColumnName":
                        return columnName;
                    case "getColumnLabel":
                        return columnLabel;
                    case "getColumnTypeName":
                        return "VARCHAR";
                    case "getPrecision":
                        return 64;
                    case "getScale":
                        return 0;
                    case "isNullable":
                        return ResultSetMetaData.columnNullable;
                    case "toString":
                        return "FakeResultSetMetaData";
                    default:
                        throw new UnsupportedOperationException(method.getName());
                }
            }
        );
    }
}
