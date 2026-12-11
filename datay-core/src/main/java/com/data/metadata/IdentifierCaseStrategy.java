package com.data.metadata;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 数据迁移自动建表时表名/字段名的大小写策略。
 *
 * <p>策略只负责名称大小写转换；是否对标识符加引号由 {@link TableMeta#isQuoteIdentifiers()}
 * 标记控制，避免影响非数据迁移场景的既有建表行为。</p>
 */
public enum IdentifierCaseStrategy {
    /** 与源表保持一致（默认）。 */
    SOURCE,
    /** 全部大写。 */
    UPPER,
    /** 全部小写。 */
    LOWER;

    /**
     * 解析配置值。空值或无法识别的值按默认策略 {@link #SOURCE} 处理。
     */
    public static IdentifierCaseStrategy from(String value) {
        if (value == null || value.isBlank()) {
            return SOURCE;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return SOURCE;
        }
    }

    /**
     * 按策略转换单个标识符。{@link #SOURCE} 保持原值。
     */
    public String apply(String identifier) {
        if (identifier == null) {
            return null;
        }
        return switch (this) {
            case UPPER -> identifier.toUpperCase(Locale.ROOT);
            case LOWER -> identifier.toLowerCase(Locale.ROOT);
            default -> identifier;
        };
    }

    /**
     * 将策略应用到表名与所有字段名。是否加引号由调用方通过
     * {@link TableMeta#setQuoteIdentifiers(boolean)} 决定。
     */
    public void apply(TableMeta table) {
        if (table == null) {
            return;
        }
        table.setTable(apply(table.getTable()));
        if (table.columns() != null) {
            for (ColumnMeta column : table.columns()) {
                column.setName(apply(column.getName()));
            }
        }
        if (table.getIndexes() != null) {
            for (IndexMeta index : table.getIndexes()) {
                if (index == null) {
                    continue;
                }
                if (index.getName() != null) {
                    index.setName(apply(index.getName()));
                }
                if (index.getColumns() != null) {
                    List<String> columns = new ArrayList<>(index.getColumns().size());
                    for (String column : index.getColumns()) {
                        columns.add(apply(column));
                    }
                    index.setColumns(columns);
                }
            }
        }
    }
}
