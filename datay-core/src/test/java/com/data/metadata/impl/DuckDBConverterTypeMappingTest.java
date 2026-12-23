package com.data.metadata.impl;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * DuckDB 目标类型映射的回归测试。
 */
public class DuckDBConverterTypeMappingTest {

    @Test
    public void testInfluxStringMapsToVarchar() {
        // InfluxDB tag 列使用公共类型 STRING，DuckDB 目标应映射为 VARCHAR（不能走未注册类型的兜底分支）
        ColumnMeta stringColumn = DatabaseConverter.convert(
            "INFLUXDB",
            "duckdb",
            new ColumnMeta("tagKey", "STRING")
        );
        assertEquals("VARCHAR", stringColumn.getType());
    }

    @Test
    public void testOracleDateToDuckDBPreservesTime() {
        // Oracle DATE 含时分秒，映射到 DuckDB 时使用 TIMESTAMP 保留时间
        ColumnMeta oracleDate = DatabaseConverter.convert("oracle", "duckdb", new ColumnMeta("d", "DATE"));
        assertEquals("TIMESTAMP", oracleDate.getType());

        // 其他数据库的 DATE 语义仍映射为 DuckDB DATE
        ColumnMeta mysqlDate = DatabaseConverter.convert("mysql", "duckdb", new ColumnMeta("d", "DATE"));
        assertEquals("DATE", mysqlDate.getType());
    }
}
