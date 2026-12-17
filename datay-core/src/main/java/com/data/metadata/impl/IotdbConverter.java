package com.data.metadata.impl;

import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.IotdbJdbcSupport;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Apache IoTDB 2.0 表模型类型转换与 DDL 生成器。
 *
 * <p>表模型以数据库为 schema，以表承载时间列、TAG、ATTRIBUTE 和 FIELD 列：
 * <ul>
 *   <li>时间列必须是 {@code TIMESTAMP} 类型，自动建表时取源表的第一个时间列并放在首列；</li>
 *   <li>IoTDB 没有关系型主键，写表时清空主键标记；相同时间戳重复写入会更新对应字段；</li>
 *   <li>自动建表把除时间列外的列都生成为 {@code FIELD}，不会推断 TAG/ATTRIBUTE。
 *       需要 TAG/ATTRIBUTE 建模时请预先在 IoTDB 中建表（或使用 SqlSink 执行建表 SQL）；</li>
 *   <li>标识符使用双引号，表名在 IoTDB 中会统一显示为小写。</li>
 * </ul>
 */
public class IotdbConverter extends AbstractIotdbConverter {

    @Override
    protected String textType() {
        return TYPE_STRING;
    }

    @Override
    public String generateColumnDDL(ColumnMeta column) {
        return IotdbJdbcSupport.quoteTableIdentifier(column.getName()) + " " + targetType(column);
    }

    @Override
    public String generateTableDDL(TableMeta table) {
        if (table == null || table.columns() == null || table.columns().isEmpty()) {
            throw new IllegalArgumentException("IoTDB 目标表没有字段");
        }
        if (table.getTable() == null || table.getTable().isBlank()) {
            throw new IllegalArgumentException("IoTDB 目标表名不能为空");
        }
        ColumnMeta timeColumn = findTimestampColumn(table);
        if (timeColumn == null) {
            throw new IllegalArgumentException(
                "IoTDB 表模型目标表必须包含 TIMESTAMP 时间列，当前表：" + table.getTable()
            );
        }
        if (table.columns().size() <= 1) {
            throw new IllegalArgumentException(
                "IoTDB 表模型目标表除时间列外至少需要一个字段，当前表：" + table.getTable()
            );
        }

        List<ColumnMeta> columns = new ArrayList<>(table.columns());
        columns.remove(timeColumn);
        columns.add(0, timeColumn);

        StringBuilder ddl = new StringBuilder("CREATE TABLE ");
        ddl.append(qualifiedTableName(table)).append(" (\n");
        for (int i = 0; i < columns.size(); i++) {
            ColumnMeta column = columns.get(i);
            ddl.append("  ").append(IotdbJdbcSupport.quoteTableIdentifier(column.getName()));
            ddl.append(' ').append(targetType(column));
            ddl.append(column == timeColumn ? " TIME" : " FIELD");
            if (i < columns.size() - 1) {
                ddl.append(',');
            }
            ddl.append('\n');
        }
        ddl.append(")");
        return ddl.toString();
    }

    @Override
    public String generateInsertSQL(TableMeta tableMeta) {
        List<ColumnMeta> columns = requireColumns(tableMeta);
        List<String> columnNames = new ArrayList<>();
        for (ColumnMeta column : columns) {
            columnNames.add(IotdbJdbcSupport.quoteTableIdentifier(column.getName()));
        }
        String placeholders = String.join(
            ", ",
            Collections.nCopies(columnNames.size(), "?")
        );
        return (
            "INSERT INTO " +
            qualifiedTableName(tableMeta) +
            " (" +
            String.join(", ", columnNames) +
            ") VALUES (" +
            placeholders +
            ")"
        );
    }

    @Override
    public String generateDeleteSQL(TableMeta tableMeta) {
        ColumnMeta timeColumn = findTimestampColumn(tableMeta);
        if (timeColumn == null) {
            throw new IllegalArgumentException(
                "IoTDB 表没有时间列，无法按时间戳生成 DELETE 语句：" + tableMeta.getTable()
            );
        }
        return (
            "DELETE FROM " +
            qualifiedTableName(tableMeta) +
            " WHERE " +
            IotdbJdbcSupport.quoteTableIdentifier(timeColumn.getName()) +
            " = ?"
        );
    }

    private String qualifiedTableName(TableMeta tableMeta) {
        return IotdbJdbcSupport.qualifiedTable(tableMeta.getSchema(), tableMeta.getTable());
    }

    private String targetType(ColumnMeta column) {
        String type = column.getType();
        return type == null || type.isBlank() ? textType() : mapTargetType(type);
    }

    private static List<ColumnMeta> requireColumns(TableMeta tableMeta) {
        if (tableMeta == null || tableMeta.columns() == null || tableMeta.columns().isEmpty()) {
            throw new IllegalArgumentException("IoTDB 目标表没有字段");
        }
        if (tableMeta.getTable() == null || tableMeta.getTable().isBlank()) {
            throw new IllegalArgumentException("IoTDB 目标表名不能为空");
        }
        return tableMeta.columns();
    }
}
