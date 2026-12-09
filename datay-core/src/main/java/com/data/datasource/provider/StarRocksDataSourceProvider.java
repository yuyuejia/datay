package com.data.datasource.provider;

import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.metadata.ColumnMeta;
import com.data.metadata.DBType;
import com.data.metadata.TableMeta;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * StarRocks 数据源 Provider。
 *
 * <p>StarRocks 使用 MySQL 协议与驱动，库表元数据行为与 MySQL 一致，因此复用
 * {@link MysqlDataSourceProvider}，仅将类型声明为 {@link DBType#STARROCKS}。</p>
 */
@DataSourceRegister("starrocks")
public class StarRocksDataSourceProvider extends MysqlDataSourceProvider {

    /** StarRocks 建表语句中的主键/唯一键定义，例如 {@code PRIMARY KEY(`id`)}。 */
    private static final Pattern KEY_PATTERN = Pattern.compile(
        "(?i)\\b(?:PRIMARY|UNIQUE)\\s+KEY\\s*\\(([^)]*)\\)"
    );

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return descriptorOf(DBType.STARROCKS);
    }

    /**
     * StarRocks 通过 MySQL 协议读取表结构时不会返回主键元数据（{@code DatabaseMetaData.getPrimaryKeys}
     * 为空）。数据迁移需要单列主键做分区并发读取，这里从 {@code SHOW CREATE TABLE} 中解析
     * {@code PRIMARY KEY} / {@code UNIQUE KEY} 列并回填为主键标记。
     */
    @Override
    public TableMeta getTableMeta(Connection conn, String schema, String table) throws SQLException {
        TableMeta tableMeta = super.getTableMeta(conn, schema, table);
        if (tableMeta != null && !hasPrimaryKey(tableMeta)) {
            applyKeyFromCreateTable(conn, schema, table, tableMeta);
        }
        return tableMeta;
    }

    private static boolean hasPrimaryKey(TableMeta tableMeta) {
        for (ColumnMeta column : tableMeta.columns()) {
            if (column.isPrimaryKey()) {
                return true;
            }
        }
        return false;
    }

    private static void applyKeyFromCreateTable(Connection conn, String schema, String table, TableMeta tableMeta) {
        String qualified = (schema == null || schema.isBlank() ? "" : quoteIdentifier(schema) + ".") + quoteIdentifier(table);
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SHOW CREATE TABLE " + qualified)) {
            if (rs.next()) {
                applyKeyFromDdl(tableMeta, rs.getString(2));
            }
        } catch (SQLException | RuntimeException e) {
            // 读取建表语句失败不影响普通字段元数据，主键只能依赖驱动返回值
        }
    }

    /**
     * 从 StarRocks 建表语句中解析主键列并标记为表主键。无主键定义时保持不变。
     */
    static void applyKeyFromDdl(TableMeta tableMeta, String ddl) {
        if (tableMeta == null || ddl == null || ddl.isEmpty()) {
            return;
        }
        Matcher matcher = KEY_PATTERN.matcher(ddl);
        if (!matcher.find()) {
            return;
        }
        Set<String> keyNames = new HashSet<>();
        for (String part : matcher.group(1).split(",")) {
            String name = part.trim().replace("`", "").replace("\"", "").trim();
            if (!name.isEmpty()) {
                keyNames.add(name.toLowerCase(Locale.ROOT));
            }
        }
        if (keyNames.isEmpty()) {
            return;
        }
        for (ColumnMeta column : tableMeta.columns()) {
            if (column.getName() != null) {
                column.setPrimaryKey(keyNames.contains(column.getName().toLowerCase(Locale.ROOT)));
            }
        }
    }

    private static String quoteIdentifier(String identifier) {
        return "`" + identifier.replace("`", "``") + "`";
    }
}
