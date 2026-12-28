package com.data.metadata.impl;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.TableMeta;
import java.util.ArrayList;
import java.util.List;

/**
 * SQLite 类型/DDL 转换器。
 *
 * <p>SQLite 类型体系宽松（类型亲和性），常用类型映射与 MySQL 一致，因此继承 {@link MysqlConverter}
 * 复用字段类型映射与写 SQL 生成；仅覆写建表 DDL —— SQLite 不支持列/表 {@code COMMENT} 语法。
 */
public class SqliteConverter extends MysqlConverter {

    static {
        DatabaseConverter.register(DBType.SQLITE.name(), new SqliteConverter());
    }

    /**
     * SQLite 不沿用 MySQL 的 ENUM 空串、零日期等参数归一化规则。
     */
    @Override
    public Object normalizeParameterValue(ColumnMeta column, Object value) {
        return value;
    }

    /**
     * SQLite 列定义不支持 MySQL 的 {@code CHARACTER SET / COLLATE} 子句。
     */
    @Override
    protected boolean supportsColumnCharacterSet() {
        return false;
    }

    @Override
    public String generateTableDDL(TableMeta table) {
        StringBuilder ddl = new StringBuilder("CREATE TABLE ");
        if (table.getSchema() != null && !table.getSchema().trim().isEmpty()) {
            ddl.append(table.getSchema()).append(".");
        }
        ddl.append(table.isQuoteIdentifiers() ? quoteIdentifier(table.getTable()) : table.getTable().toLowerCase(java.util.Locale.ROOT)).append(" (\n");

        List<String> parts = new ArrayList<>();
        List<String> primaryKeys = new ArrayList<>();
        for (ColumnMeta column : table.columns()) {
            parts.add("  " + generateColumnDDL(table, column));
            if (column.isPrimaryKey()) {
                primaryKeys.add(quoteIdentifier(column.getName()));
            }
        }
        if (!primaryKeys.isEmpty()) {
            parts.add("  PRIMARY KEY (" + String.join(", ", primaryKeys) + ")");
        }
        ddl.append(String.join(",\n", parts));
        ddl.append("\n)");
        return ddl.toString();
    }
}
