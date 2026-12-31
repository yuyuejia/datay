package com.data.job.component.compare;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.IndexMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.TypeConverter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 比对源表、目标表的结构差异，并生成目标端的 ALTER TABLE DDL。
 *
 * <p>当前支持 MySQL 兼容库、PostgreSQL 兼容库、Oracle/达梦、SQL Server。
 * 目标方言决定 DDL 语法；源端可以是其它已登记的数据源类型，字段类型会先按目标方言转换。</p>
 *
 * <p>比对范围：列（新增、修改、可选删除目标端多出的列）和主键（MySQL/Oracle/DM）。
 * 列顺序、索引、表选项、分区暂不参与比对。</p>
 */
final class DdlDiffGenerator {

    private static final Set<String> MYSQL_TYPES = Set.of(
        "MYSQL",
        "MARIADB",
        "TIDB",
        "OCEANBASE",
        "POLARDB"
    );

    private static final Set<String> POSTGRES_TYPES = Set.of(
        "POSTGRESQL",
        "KINGBASE",
        "GREENPLUM",
        "GAUSSDB",
        "YMATRIX"
    );

    private static final Set<String> ORACLE_TYPES = Set.of(
        "ORACLE",
        "DM"
    );

    private static final Pattern DEFAULT_PATTERN = Pattern.compile("(?i)\\bDEFAULT\\b");

    private enum Dialect {
        MYSQL,
        POSTGRES,
        ORACLE,
        SQLSERVER
    }

    private DdlDiffGenerator() {}

    static boolean supports(String sourceDbType, String targetDbType) {
        return detectDialect(targetDbType) != null &&
            sourceDbType != null &&
            DatabaseConverter.getConverter(sourceDbType) != null;
    }

    /**
     * 生成把目标表结构向源表对齐的 DDL 语句。
     */
    static List<String> generate(
        TableMeta sourceMeta,
        TableMeta targetMeta,
        String sourceDbType,
        String targetDbType,
        boolean dropExtraColumns
    ) {
        Dialect dialect = detectDialect(targetDbType);
        if (dialect == null) {
            return new ArrayList<>();
        }
        TypeConverter converter = DatabaseConverter.getConverter(targetDbType);
        if (converter == null) {
            return new ArrayList<>();
        }

        TableMeta sourceConverted = DatabaseConverter.convert(sourceDbType, targetDbType, sourceMeta);
        String tableRef = qualifiedTable(targetMeta, converter, dialect);
        Map<String, ColumnMeta> targetColumns = indexColumns(targetMeta.columns());

        List<String> addColumns = new ArrayList<>();
        List<String> modifyColumns = new ArrayList<>();
        List<String> dropColumns = new ArrayList<>();
        List<String> commentStatements = new ArrayList<>();
        Set<String> sourceColumnNames = new HashSet<>();

        for (ColumnMeta sourceColumn : sourceConverted.columns()) {
            String lowerName = lower(sourceColumn.getName());
            sourceColumnNames.add(lowerName);
            ColumnMeta targetColumn = targetColumns.get(lowerName);
            if (targetColumn == null) {
                String definition = columnDefinition(
                    sourceColumn,
                    sourceColumn.getName(),
                    targetMeta,
                    converter,
                    dialect,
                    false
                );
                addColumns.add(addColumnStatement(tableRef, definition, dialect));
                if (supportsCommentStatement(dialect) && dialect != Dialect.MYSQL && hasText(sourceColumn.getComment())) {
                    commentStatements.add(commentStatement(tableRef, converter, dialect, sourceColumn.getName(), sourceColumn.getComment()));
                }
                continue;
            }

            modifyColumns.addAll(
                modifyColumnStatements(dialect, sourceColumn, targetColumn, targetMeta, converter, tableRef)
            );
            if (
                supportsCommentStatement(dialect) &&
                dialect != Dialect.MYSQL &&
                !normalizeComment(sourceColumn.getComment()).equals(normalizeComment(targetColumn.getComment()))
            ) {
                commentStatements.add(
                    commentStatement(tableRef, converter, dialect, targetColumn.getName(), sourceColumn.getComment())
                );
            }
        }

        if (dropExtraColumns) {
            for (ColumnMeta targetColumn : targetMeta.columns()) {
                if (!sourceColumnNames.contains(lower(targetColumn.getName()))) {
                    dropColumns.add(dropColumnStatement(tableRef, converter, dialect, targetColumn.getName()));
                }
            }
        }

        String dropPrimaryKey = null;
        String addPrimaryKey = null;
        if (supportsPrimaryKeyAlter(sourceDbType, targetDbType)) {
            List<String> sourcePrimaryKeys = primaryKeyColumns(sourceConverted);
            List<String> targetPrimaryKeys = primaryKeyColumns(targetMeta);
            List<String> mappedSourcePrimaryKeys = mapToTargetNames(sourcePrimaryKeys, targetColumns);
            if (!equalsIgnoreCase(mappedSourcePrimaryKeys, targetPrimaryKeys)) {
                if (!targetPrimaryKeys.isEmpty()) {
                    dropPrimaryKey = "ALTER TABLE " + tableRef + " DROP PRIMARY KEY";
                }
                if (!mappedSourcePrimaryKeys.isEmpty()) {
                    addPrimaryKey = "ALTER TABLE " + tableRef + " ADD PRIMARY KEY (" +
                        joinQuoted(mappedSourcePrimaryKeys, converter, dialect) + ")";
                }
            }
        }

        List<String> statements = new ArrayList<>();
        if (dropPrimaryKey != null) {
            statements.add(dropPrimaryKey);
        }
        statements.addAll(addColumns);
        statements.addAll(modifyColumns);
        statements.addAll(dropColumns);
        if (addPrimaryKey != null) {
            statements.add(addPrimaryKey);
        }
        statements.addAll(commentStatements);
        return statements;
    }

    private static List<String> modifyColumnStatements(
        Dialect dialect,
        ColumnMeta sourceColumn,
        ColumnMeta targetColumn,
        TableMeta targetTable,
        TypeConverter converter,
        String tableRef
    ) {
        List<String> statements = new ArrayList<>();
        switch (dialect) {
            case MYSQL: {
                String sourceDefinition = compareDefinition(sourceColumn, targetTable, converter);
                String targetDefinition = compareDefinition(targetColumn, targetTable, converter);
                boolean definitionChanged = !sourceDefinition.equals(targetDefinition);
                boolean commentChanged =
                    !normalizeComment(sourceColumn.getComment()).equals(normalizeComment(targetColumn.getComment()));
                if (definitionChanged || commentChanged) {
                    String definition = columnDefinition(
                        sourceColumn,
                        targetColumn.getName(),
                        targetTable,
                        converter,
                        dialect,
                        true
                    );
                    statements.add("ALTER TABLE " + tableRef + " MODIFY COLUMN " + definition);
                }
                break;
            }
            case ORACLE: {
                String sourceDefinition = compareDefinition(sourceColumn, targetTable, converter);
                String targetDefinition = compareDefinition(targetColumn, targetTable, converter);
                if (!sourceDefinition.equals(targetDefinition)) {
                    String definition = oracleModifyDefinition(sourceColumn, targetColumn, targetTable, converter, dialect);
                    statements.add("ALTER TABLE " + tableRef + " MODIFY (" + definition + ")");
                }
                break;
            }
            case POSTGRES: {
                String sourceType = typeExpression(sourceColumn, targetTable, converter);
                String targetType = typeExpression(targetColumn, targetTable, converter);
                if (!normalizeType(sourceType).equals(normalizeType(targetType))) {
                    statements.add(
                        "ALTER TABLE " + tableRef + " ALTER COLUMN " + quoteColumn(targetColumn.getName(), converter, dialect) +
                        " TYPE " + sourceType
                    );
                }
                if (sourceColumn.isNullable() != targetColumn.isNullable()) {
                    statements.add(
                        "ALTER TABLE " + tableRef + " ALTER COLUMN " + quoteColumn(targetColumn.getName(), converter, dialect) +
                        (sourceColumn.isNullable() ? " DROP NOT NULL" : " SET NOT NULL")
                    );
                }
                String sourceDefault = defaultExpression(sourceColumn, targetTable, converter);
                String targetDefault = defaultExpression(targetColumn, targetTable, converter);
                if (!Objects.equals(normalizeDefault(sourceDefault), normalizeDefault(targetDefault))) {
                    statements.add(
                        "ALTER TABLE " + tableRef + " ALTER COLUMN " + quoteColumn(targetColumn.getName(), converter, dialect) +
                        (sourceDefault == null || sourceDefault.isBlank() ? " DROP DEFAULT" : " SET DEFAULT " + sourceDefault)
                    );
                }
                break;
            }
            case SQLSERVER: {
                String sourceType = typeExpression(sourceColumn, targetTable, converter);
                String targetType = typeExpression(targetColumn, targetTable, converter);
                boolean typeChanged = !normalizeType(sourceType).equals(normalizeType(targetType));
                boolean nullableChanged = sourceColumn.isNullable() != targetColumn.isNullable();
                if (typeChanged || nullableChanged) {
                    statements.add(
                        "ALTER TABLE " + tableRef + " ALTER COLUMN " + quoteColumn(targetColumn.getName(), converter, dialect) +
                        " " + sourceType + (sourceColumn.isNullable() ? " NULL" : " NOT NULL")
                    );
                }
                break;
            }
            default:
                break;
        }
        return statements;
    }

    private static String addColumnStatement(String tableRef, String definition, Dialect dialect) {
        switch (dialect) {
            case MYSQL:
            case POSTGRES:
                return "ALTER TABLE " + tableRef + " ADD COLUMN " + definition;
            case ORACLE:
                return "ALTER TABLE " + tableRef + " ADD (" + definition + ")";
            case SQLSERVER:
                return "ALTER TABLE " + tableRef + " ADD " + definition;
            default:
                return "ALTER TABLE " + tableRef + " ADD COLUMN " + definition;
        }
    }

    private static String dropColumnStatement(
        String tableRef,
        TypeConverter converter,
        Dialect dialect,
        String columnName
    ) {
        return "ALTER TABLE " + tableRef + " DROP COLUMN " + quoteColumn(columnName, converter, dialect);
    }

    private static String commentStatement(
        String tableRef,
        TypeConverter converter,
        Dialect dialect,
        String columnName,
        String comment
    ) {
        String target = tableRef + "." + quoteColumn(columnName, converter, dialect);
        if (!hasText(comment)) {
            return "COMMENT ON COLUMN " + target + (dialect == Dialect.POSTGRES ? " IS NULL" : " IS ''");
        }
        return "COMMENT ON COLUMN " + target + " IS '" + comment.replace("'", "''") + "'";
    }

    private static String compareDefinition(ColumnMeta column, TableMeta targetTable, TypeConverter converter) {
        return converter.generateColumnDDL(targetTable, copyColumn(column, "cmp_col")).trim();
    }

    private static String typeExpression(ColumnMeta column, TableMeta targetTable, TypeConverter converter) {
        ColumnMeta copy = copyColumn(column, "cmp_col");
        copy.setNullable(true);
        copy.setDefaultValue(null);
        copy.setDefaultDefinition(null);
        copy.setPrimaryKey(false);
        copy.setAutoIncrement(false);
        copy.setComment(null);
        String ddl = converter.generateColumnDDL(targetTable, copy).trim();
        return stripColumnName(ddl);
    }

    private static String defaultExpression(ColumnMeta column, TableMeta targetTable, TypeConverter converter) {
        ColumnMeta copy = copyColumn(column, "cmp_col");
        String ddl = converter.generateColumnDDL(targetTable, copy);
        Matcher matcher = DEFAULT_PATTERN.matcher(ddl);
        if (!matcher.find()) {
            return null;
        }
        return ddl.substring(matcher.end()).trim();
    }

    private static String stripColumnName(String columnDdl) {
        String ddl = columnDdl == null ? "" : columnDdl.trim();
        if (ddl.isEmpty()) {
            return ddl;
        }
        int index;
        char first = ddl.charAt(0);
        if (first == '"' || first == '`') {
            index = ddl.indexOf(first, 1);
            if (index < 0) {
                return ddl;
            }
            index++;
        } else if (first == '[') {
            index = ddl.indexOf(']', 1);
            if (index < 0) {
                return ddl;
            }
            index++;
        } else {
            index = firstWhitespace(ddl);
            if (index < 0) {
                return "";
            }
        }
        String expression = ddl.substring(index).trim();
        if (expression.endsWith(" NULL")) {
            expression = expression.substring(0, expression.length() - 5).trim();
        }
        return expression;
    }

    private static int firstWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static String columnDefinition(
        ColumnMeta sourceColumn,
        String columnName,
        TableMeta targetTable,
        TypeConverter converter,
        Dialect dialect,
        boolean forceComment
    ) {
        ColumnMeta copy = copyColumn(sourceColumn, columnName);
        String ddl = converter.generateColumnDDL(targetTable, copy);
        if (dialect == Dialect.MYSQL) {
            String comment = sourceColumn.getComment();
            if (forceComment || hasText(comment)) {
                ddl = ddl + " COMMENT '" + (comment == null ? "" : comment.replace("'", "''")) + "'";
            }
        }
        return ddl;
    }

    private static String oracleModifyDefinition(
        ColumnMeta sourceColumn,
        ColumnMeta targetColumn,
        TableMeta targetTable,
        TypeConverter converter,
        Dialect dialect
    ) {
        String type = typeExpression(sourceColumn, targetTable, converter);
        StringBuilder definition = new StringBuilder()
            .append(quoteColumn(targetColumn.getName(), converter, dialect))
            .append(' ')
            .append(type);
        // Oracle 在列已经是 NOT NULL 时再次 MODIFY ... NOT NULL 会报 ORA-01442；
        // 只有两端可空性不同的时候才显式写 NULL / NOT NULL。
        if (sourceColumn.isNullable() != targetColumn.isNullable()) {
            definition.append(sourceColumn.isNullable() ? " NULL" : " NOT NULL");
        }
        return definition.toString();
    }

    private static String qualifiedTable(TableMeta targetTable, TypeConverter converter, Dialect dialect) {
        String schema = targetTable.getSchema();
        String table = targetTable.getTable();
        if (dialect == Dialect.SQLSERVER) {
            String actualSchema = schema == null || schema.isBlank() ? "dbo" : schema;
            return bracket(actualSchema) + "." + bracket(table);
        }
        String quotedTable = converter.quoteIdentifier(table);
        if (schema == null || schema.isBlank()) {
            return quotedTable;
        }
        return converter.quoteIdentifier(schema) + "." + quotedTable;
    }

    private static String quoteColumn(String columnName, TypeConverter converter, Dialect dialect) {
        return dialect == Dialect.SQLSERVER ? bracket(columnName) : converter.quoteIdentifier(columnName);
    }

    private static String bracket(String identifier) {
        return "[" + (identifier == null ? "" : identifier.replace("]", "]]")) + "]";
    }

    private static List<String> primaryKeyColumns(TableMeta tableMeta) {
        if (tableMeta.getIndexes() != null) {
            for (IndexMeta index : tableMeta.getIndexes()) {
                if (index != null && "PRIMARY".equalsIgnoreCase(index.getName()) &&
                    index.getColumns() != null && !index.getColumns().isEmpty()) {
                    return new ArrayList<>(index.getColumns());
                }
            }
        }
        List<String> primaryKeys = new ArrayList<>();
        for (ColumnMeta column : tableMeta.columns()) {
            if (column.isPrimaryKey()) {
                primaryKeys.add(column.getName());
            }
        }
        return primaryKeys;
    }

    private static List<String> mapToTargetNames(List<String> sourceNames, Map<String, ColumnMeta> targetColumns) {
        List<String> mapped = new ArrayList<>(sourceNames.size());
        for (String sourceName : sourceNames) {
            ColumnMeta targetColumn = targetColumns.get(lower(sourceName));
            mapped.add(targetColumn == null ? sourceName : targetColumn.getName());
        }
        return mapped;
    }

    private static boolean equalsIgnoreCase(List<String> left, List<String> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            if (!left.get(i).equalsIgnoreCase(right.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static String joinQuoted(List<String> columns, TypeConverter converter, Dialect dialect) {
        List<String> quoted = new ArrayList<>(columns.size());
        for (String column : columns) {
            quoted.add(quoteColumn(column, converter, dialect));
        }
        return String.join(", ", quoted);
    }

    private static Map<String, ColumnMeta> indexColumns(List<ColumnMeta> columns) {
        Map<String, ColumnMeta> lookup = new LinkedHashMap<>();
        for (ColumnMeta column : columns) {
            if (column.getName() != null) {
                lookup.put(lower(column.getName()), column);
            }
        }
        return lookup;
    }

    private static String normalizeComment(String comment) {
        return comment == null ? "" : comment;
    }

    private static String normalizeType(String type) {
        return type == null ? "" : type.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static String normalizeDefault(String defaultValue) {
        if (defaultValue == null) {
            return null;
        }
        String value = defaultValue.trim();
        return value.isEmpty() ? null : value;
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isEmpty();
    }

    private static boolean isMysqlType(String dbType) {
        return dbType != null && MYSQL_TYPES.contains(dbType.trim().toUpperCase(Locale.ROOT));
    }

    private static boolean supportsCommentStatement(Dialect dialect) {
        return dialect == Dialect.MYSQL || dialect == Dialect.POSTGRES || dialect == Dialect.ORACLE;
    }

    private static boolean supportsPrimaryKeyAlter(String sourceDbType, String targetDbType) {
        Dialect targetDialect = detectDialect(targetDbType);
        if (targetDialect == null) {
            return false;
        }
        return (targetDialect == Dialect.MYSQL && isMysqlType(sourceDbType)) ||
            (targetDialect == Dialect.ORACLE && isOracleType(sourceDbType));
    }

    private static boolean isOracleType(String dbType) {
        return dbType != null && ORACLE_TYPES.contains(dbType.trim().toUpperCase(Locale.ROOT));
    }

    private static Dialect detectDialect(String targetDbType) {
        if (targetDbType == null) {
            return null;
        }
        String normalized = targetDbType.trim().toUpperCase(Locale.ROOT);
        if (MYSQL_TYPES.contains(normalized)) {
            return Dialect.MYSQL;
        }
        if (POSTGRES_TYPES.contains(normalized)) {
            return Dialect.POSTGRES;
        }
        if (ORACLE_TYPES.contains(normalized)) {
            return Dialect.ORACLE;
        }
        if ("SQLSERVER".equals(normalized)) {
            return Dialect.SQLSERVER;
        }
        return null;
    }

    private static ColumnMeta copyColumn(ColumnMeta source, String name) {
        ColumnMeta copy = new ColumnMeta(
            name,
            source.getType(),
            source.getLength(),
            source.getPrecision(),
            source.getScale()
        );
        copy.setComment(source.getComment());
        copy.setDefaultValue(source.getDefaultValue());
        copy.setNullable(source.isNullable());
        copy.setTypeDefinition(source.getTypeDefinition());
        copy.setDefaultDefinition(source.getDefaultDefinition());
        copy.setPrimaryKey(source.isPrimaryKey());
        copy.setAutoIncrement(source.isAutoIncrement());
        copy.setExtra(source.getExtra());
        copy.setCharacterSet(source.getCharacterSet());
        copy.setCollation(source.getCollation());
        return copy;
    }
}
