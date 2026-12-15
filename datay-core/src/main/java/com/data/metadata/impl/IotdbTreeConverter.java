package com.data.metadata.impl;

import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.IotdbJdbcSupport;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Apache IoTDB 树模型类型转换与 DDL 生成器。
 *
 * <p>树模型没有关系型表，Provider 把“数据库 → 设备 → 测量点”映射为
 * “schema → 表 → 列”，因此这里的一个 {@link TableMeta} 实际表示一个设备路径：
 * <ul>
 *   <li>schema 为数据库路径（如 {@code root.sg}），table 为设备相对路径（如 {@code d1}）；</li>
 *   <li>时间列固定使用 IoTDB 的 {@code time} 标识，INSERT/DELETE 中不写成具体测量点；</li>
 *   <li>自动建表使用 {@code CREATE ALIGNED TIMESERIES} 一次性创建设备下全部测量点；</li>
 *   <li>路径和测量点标识符使用反引号引用（仅特殊字符时加引号）。</li>
 * </ul>
 *
 * <p>IoTDB 树模型查询结果的列名是完整时间序列路径，写入时目标列名是测量点短名。
 * 使用通用 ETL 组件在树模型与其他数据库之间同步时，需要通过字段映射显式对齐列名。</p>
 */
public class IotdbTreeConverter extends AbstractIotdbConverter {

    @Override
    protected String textType() {
        return TYPE_TEXT;
    }

    @Override
    public String generateColumnDDL(ColumnMeta column) {
        return IotdbJdbcSupport.quoteTreeIdentifier(column.getName()) + " " + targetType(column);
    }

    @Override
    public String generateTableDDL(TableMeta table) {
        if (table == null || table.columns() == null || table.columns().isEmpty()) {
            throw new IllegalArgumentException("IoTDB 目标设备没有测量点");
        }
        String device = devicePath(table);
        if (device.isBlank()) {
            throw new IllegalArgumentException("IoTDB 树模型目标设备路径不能为空");
        }
        ColumnMeta timeColumn = findTimestampColumn(table);
        if (timeColumn == null) {
            throw new IllegalArgumentException(
                "IoTDB 树模型目标表必须包含 TIMESTAMP 时间列，当前表：" + table.getTable()
            );
        }
        List<ColumnMeta> measurements = new ArrayList<>();
        for (ColumnMeta column : table.columns()) {
            if (column != timeColumn) {
                measurements.add(column);
            }
        }
        if (measurements.isEmpty()) {
            throw new IllegalArgumentException(
                "IoTDB 树模型目标设备至少需要一个测量点，当前表：" + table.getTable()
            );
        }

        StringBuilder ddl = new StringBuilder("CREATE ALIGNED TIMESERIES ");
        ddl.append(IotdbJdbcSupport.quoteTreePath(device)).append('(');
        for (int i = 0; i < measurements.size(); i++) {
            if (i > 0) {
                ddl.append(", ");
            }
            ddl.append(generateColumnDDL(measurements.get(i)));
        }
        ddl.append(')');
        return ddl.toString();
    }

    @Override
    public String generateInsertSQL(TableMeta tableMeta) {
        List<ColumnMeta> columns = requireColumns(tableMeta);
        ColumnMeta timeColumn = findTimestampColumn(tableMeta);
        if (timeColumn == null) {
            throw new IllegalArgumentException(
                "IoTDB 树模型目标表必须包含 TIMESTAMP 时间列，当前表：" + tableMeta.getTable()
            );
        }
        if (columns.size() <= 1) {
            throw new IllegalArgumentException(
                "IoTDB 树模型目标设备至少需要一个测量点，当前表：" + tableMeta.getTable()
            );
        }

        List<String> columnNames = new ArrayList<>();
        for (ColumnMeta column : columns) {
            // 树模型 INSERT 的时间列固定为 time/timestamp，查询结果统一显示为 Time；
            // 保持列顺序与 TableMeta 一致，确保调用方的参数绑定顺序不变。
            columnNames.add(
                column == timeColumn ? "time" : IotdbJdbcSupport.quoteTreeIdentifier(column.getName())
            );
        }
        String placeholders = String.join(", ", Collections.nCopies(columnNames.size(), "?"));
        return (
            "INSERT INTO " +
            IotdbJdbcSupport.quoteTreePath(devicePath(tableMeta)) +
            " (" +
            String.join(", ", columnNames) +
            ") VALUES (" +
            placeholders +
            ")"
        );
    }

    @Override
    public String generateDeleteSQL(TableMeta tableMeta) {
        if (findTimestampColumn(tableMeta) == null) {
            throw new IllegalArgumentException(
                "IoTDB 树模型设备没有时间列，无法按时间戳生成 DELETE 语句：" + tableMeta.getTable()
            );
        }
        return (
            "DELETE FROM " +
            IotdbJdbcSupport.quoteTreePath(devicePath(tableMeta)) +
            ".** WHERE time = ?"
        );
    }

    private String devicePath(TableMeta tableMeta) {
        return IotdbJdbcSupport.treeDevicePath(tableMeta.getSchema(), tableMeta.getTable());
    }

    private String targetType(ColumnMeta column) {
        String type = column.getType();
        return type == null || type.isBlank() ? textType() : mapTargetType(type);
    }

    private static List<ColumnMeta> requireColumns(TableMeta tableMeta) {
        if (tableMeta == null || tableMeta.columns() == null || tableMeta.columns().isEmpty()) {
            throw new IllegalArgumentException("IoTDB 目标设备没有测量点");
        }
        if (tableMeta.getTable() == null || tableMeta.getTable().isBlank()) {
            throw new IllegalArgumentException("IoTDB 树模型目标设备路径不能为空");
        }
        return tableMeta.columns();
    }
}
