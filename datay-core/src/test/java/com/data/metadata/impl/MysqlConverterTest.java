package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import com.data.metadata.DatabaseConverter;
import com.data.metadata.IndexMeta;
import com.data.metadata.TableMeta;
import java.util.List;
import org.junit.jupiter.api.Test;

class MysqlConverterTest {

    private final MysqlConverter converter = new MysqlConverter();

    @Test
    void mapsSqlServerPhysicalTypes() {
        assertEquals("DECIMAL", converter.toTargetColumnType(new ColumnMeta("c", "smallmoney")).getType());
        assertEquals("DATETIME", converter.toTargetColumnType(new ColumnMeta("c", "datetime2")).getType());
        assertEquals("DATETIME", converter.toTargetColumnType(new ColumnMeta("c", "smalldatetime")).getType());
        assertEquals("VARCHAR", converter.toTargetColumnType(new ColumnMeta("c", "datetimeoffset")).getType());
        assertEquals("CHAR", converter.toTargetColumnType(new ColumnMeta("c", "uniqueidentifier")).getType());
        assertEquals("LONGTEXT", converter.toTargetColumnType(new ColumnMeta("c", "ntext")).getType());
        assertEquals("LONGBLOB", converter.toTargetColumnType(new ColumnMeta("c", "image")).getType());
        assertEquals("FLOAT", converter.toTargetColumnType(new ColumnMeta("c", "real")).getType());
        assertEquals("DOUBLE", converter.toTargetColumnType(new ColumnMeta("c", "float")).getType());
        assertEquals("TINYINT", converter.toTargetColumnType(new ColumnMeta("c", "bit")).getType());
    }

    @Test
    void longStringAndBinaryColumnsBecomeLongTypes() {
        ColumnMeta varcharMax = new ColumnMeta("c", "VARCHAR");
        varcharMax.setLength(2147483647);
        assertEquals("LONGTEXT", converter.toTargetColumnType(varcharMax).getType());

        ColumnMeta varbinaryMax = new ColumnMeta("c", "VARBINARY");
        varbinaryMax.setLength(2147483647);
        assertEquals("LONGBLOB", converter.toTargetColumnType(varbinaryMax).getType());
    }

    @Test
    void duckDbUnboundedVarcharFallsBackToLongText() {
        ColumnMeta varchar = new ColumnMeta("c", "VARCHAR");
        varchar.setLength(Integer.MAX_VALUE);
        varchar.setPrecision(Integer.MAX_VALUE);

        // 不带源库上下文时保持既有行为：超长 VARCHAR 仍按 LONGTEXT 处理
        assertEquals("LONGTEXT", converter.toTargetColumnType(varchar).getType());

        // DuckDB 的 VARCHAR 不携带长度，不能截断为 VARCHAR(255)，应保留完整数据能力
        ColumnMeta converted = converter.toTargetColumnType(varchar, "duckdb");
        assertEquals("LONGTEXT", converted.getType());

        // 走统一的 DatabaseConverter 入口时也必须保持数据安全
        ColumnMeta viaDatabaseConverter = DatabaseConverter.convert("duckdb", "mysql", varchar);
        assertEquals("LONGTEXT", viaDatabaseConverter.getType());

        // DuckDB JDBC 对无界 VARCHAR 实际返回 COLUMN_SIZE=0，同样不能截断
        ColumnMeta zeroLength = new ColumnMeta("c", "VARCHAR");
        zeroLength.setLength(0);
        ColumnMeta zeroConverted = DatabaseConverter.convert("duckdb", "mysql", zeroLength);
        assertEquals("LONGTEXT", zeroConverted.getType());

        TableMeta table = new TableMeta("t_varchar");
        table.addColumn(viaDatabaseConverter);
        assertTrue(
            DatabaseConverter.generateTableDDL("mysql", table).contains("`c` LONGTEXT"),
            DatabaseConverter.generateTableDDL("mysql", table)
        );
    }

    @Test
    void preservesColumnAndIndexNameCaseByDefault() {
        TableMeta table = new TableMeta("t_case");
        ColumnMeta id = new ColumnMeta("OrderId", "BIGINT");
        id.setPrimaryKey(true);
        table.addColumn(id);
        ColumnMeta used = new ColumnMeta("iUsed", "TINYINT", 3, 0, 0);
        table.addColumn(used);
        IndexMeta index = new IndexMeta("IX_Order_iUsed");
        index.addColumn("iUsed");
        table.setIndexes(List.of(index));

        String ddl = converter.generateTableDDL(table);
        assertTrue(ddl.contains("`OrderId` BIGINT"), ddl);
        assertTrue(ddl.contains("`iUsed` TINYINT"), ddl);
        assertTrue(ddl.contains("PRIMARY KEY (`OrderId`)"), ddl);
        assertTrue(ddl.contains("KEY `IX_Order_iUsed` (`iUsed`)"), ddl);
    }

    @Test
    void quotesMysqlSchemaContainingHyphenInDdlAndDml() {
        TableMeta table = new TableMeta("wln_shop_orders");
        table.setSchema("ry-vue");
        table.addColumn(new ColumnMeta("id", "BIGINT"));

        String ddl = converter.generateTableDDL(table);
        assertTrue(ddl.contains("CREATE TABLE `ry-vue`.wln_shop_orders"), ddl);
        assertTrue(converter.generateInsertSQL(table).contains("INSERT INTO `ry-vue`.wln_shop_orders"), ddl);
        assertTrue(converter.generateReplaceSQL(table).contains("REPLACE INTO `ry-vue`.wln_shop_orders"), ddl);
        assertTrue(converter.generateDeleteSQL(table).contains("DELETE FROM `ry-vue`.wln_shop_orders"), ddl);
    }

    @Test
    void preservesMysqlNumericDisplayWidthPrecisionAndScale() {
        ColumnMeta tinyFlag = new ColumnMeta("enabled", "TINYINT");
        tinyFlag.setLength(3);
        tinyFlag.setTypeDefinition("tinyint(1)");
        assertEquals("`enabled` tinyint(1)", converter.generateColumnDDL(tinyFlag));

        ColumnMeta floatCol = new ColumnMeta("amount", "FLOAT");
        floatCol.setPrecision(12);
        floatCol.setScale(2);
        floatCol.setTypeDefinition("float(10,2)");
        assertEquals("`amount` float(10,2)", converter.generateColumnDDL(floatCol));

        ColumnMeta unsignedInt = new ColumnMeta("seq", "INT");
        unsignedInt.setTypeDefinition("int(10) unsigned");
        assertEquals("`seq` int(10) unsigned", converter.generateColumnDDL(unsignedInt));
    }

    @Test
    void generatesDatetimePrecisionAndAvoidsFloatDisplayWidth() {
        ColumnMeta datetime2 = new ColumnMeta("created_at", "DATETIME");
        datetime2.setScale(7);
        String datetimeDdl = converter.generateColumnDDL(datetime2);
        assertTrue(datetimeDdl.endsWith("DATETIME(6)"), datetimeDdl);

        ColumnMeta time = new ColumnMeta("c_time", "TIME");
        time.setScale(6);
        assertTrue(converter.generateColumnDDL(time).endsWith("TIME(6)"));

        // FLOAT/DOUBLE 不能带 (M,D)，否则 MySQL 会按小数位舍入（如 DOUBLE(53,0) 把 1.25 变成 1）
        ColumnMeta doubleCol = new ColumnMeta("c_float", "DOUBLE");
        doubleCol.setPrecision(53);
        doubleCol.setScale(0);
        assertEquals("`c_float` DOUBLE", converter.generateColumnDDL(doubleCol));
    }

    @Test
    void extractsExactDefaultExpressionsFromShowCreateTable() {
        assertEquals(
            "(json_object(_utf8mb4'a',1,_utf8mb4'b',_utf8mb4'中文'))",
            MysqlConverter.extractDefaultExpression(
                "json DEFAULT (json_object(_utf8mb4'a',1,_utf8mb4'b',_utf8mb4'中文'))"
            )
        );
        assertEquals(
            "'hello'",
            MysqlConverter.extractDefaultExpression("varchar(20) NOT NULL DEFAULT 'hello' COMMENT '说明'")
        );
        assertEquals(
            "CURRENT_TIMESTAMP(6)",
            MysqlConverter.extractDefaultExpression(
                "timestamp(6) NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)"
            )
        );
        assertEquals("4", MysqlConverter.extractDefaultExpression("int DEFAULT 4"));
        // 类型中的 DEFAULT 关键字必须被忽略，只取列定义末尾真正的默认值
        assertEquals(
            "'b'",
            MysqlConverter.extractDefaultExpression("enum('DEFAULT','b') NOT NULL DEFAULT 'b'")
        );
    }

    @Test
    void preservesDefaultsNullabilityAutoIncrementAndOnUpdate() {
        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setPrimaryKey(true);
        id.setNullable(false);
        id.setAutoIncrement(true);
        String idDdl = converter.generateColumnDDL(id);
        assertTrue(idDdl.contains("NOT NULL"), idDdl);
        assertTrue(idDdl.contains("AUTO_INCREMENT"), idDdl);

        ColumnMeta json = new ColumnMeta("c_json", "JSON");
        json.setDefaultDefinition("(json_object(_utf8mb4'a',1))");
        json.setExtra("DEFAULT_GENERATED");
        assertTrue(
            converter.generateColumnDDL(json).contains("DEFAULT (json_object(_utf8mb4'a',1))"),
            converter.generateColumnDDL(json)
        );

        ColumnMeta createdAt = new ColumnMeta("created_at", "TIMESTAMP");
        createdAt.setScale(6);
        createdAt.setDefaultDefinition("CURRENT_TIMESTAMP(6)");
        createdAt.setExtra("DEFAULT_GENERATED on update CURRENT_TIMESTAMP(6)");
        String tsDdl = converter.generateColumnDDL(createdAt);
        assertTrue(tsDdl.contains("DEFAULT CURRENT_TIMESTAMP(6)"), tsDdl);
        assertTrue(tsDdl.contains("ON UPDATE CURRENT_TIMESTAMP(6)"), tsDdl);
    }

    @Test
    void preservesSecondaryAndUniqueIndexes() {
        TableMeta table = new TableMeta("t_indexes");
        table.addColumn(new ColumnMeta("c_int", "INT"));
        table.addColumn(new ColumnMeta("c_varchar", "VARCHAR", 100, 100, 0));
        IndexMeta normal = new IndexMeta("idx_int");
        normal.addColumn("c_int");
        IndexMeta unique = new IndexMeta("uk_varchar");
        unique.setUnique(true);
        unique.addColumn("c_varchar");
        table.setIndexes(List.of(normal, unique));

        String ddl = converter.generateTableDDL(table);
        assertTrue(ddl.contains("KEY `idx_int` (`c_int`)"), ddl);
        assertTrue(ddl.contains("UNIQUE KEY `uk_varchar` (`c_varchar`)"), ddl);
    }

    @Test
    void filtersNonStandardColumnarIndexes() {
        TableMeta table = new TableMeta("t_columnar");
        table.addColumn(new ColumnMeta("c_int", "INT"));
        table.addColumn(new ColumnMeta("c_text", "TEXT"));

        IndexMeta columnar = new IndexMeta("COLUMNAR");
        columnar.setType("SE_SPECIFIC");
        columnar.addColumn("c_int");
        IndexMeta btree = new IndexMeta("idx_int");
        btree.setType("BTREE");
        btree.addColumn("c_int");
        IndexMeta fulltext = new IndexMeta("ft_text");
        fulltext.setType("FULLTEXT");
        fulltext.addColumn("c_text");
        IndexMeta spatial = new IndexMeta("sp_text");
        spatial.setType("SPATIAL");
        spatial.addColumn("c_text");
        table.setIndexes(List.of(columnar, btree, fulltext, spatial));

        String ddl = converter.generateTableDDL(table);
        assertFalse(ddl.contains("COLUMNAR"), ddl);
        assertFalse(ddl.contains("SE_SPECIFIC"), ddl);
        assertTrue(ddl.contains("KEY `idx_int` (`c_int`)"), ddl);
        assertTrue(ddl.contains("FULLTEXT KEY `ft_text` (`c_text`)"), ddl);
        assertTrue(ddl.contains("SPATIAL KEY `sp_text` (`c_text`)"), ddl);
    }

    @Test
    void preservesColumnCharacterSetAndCollation() {
        ColumnMeta utf8Column = new ColumnMeta("c_utf8", "VARCHAR", 255, 255, 0);
        utf8Column.setCharacterSet("utf8mb3");
        utf8Column.setCollation("utf8mb3_general_ci");
        assertEquals(
            "`c_utf8` VARCHAR(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_general_ci",
            converter.generateColumnDDL(utf8Column)
        );

        // 目标列转换时保留字符集/排序规则
        ColumnMeta converted = converter.toTargetColumnType(utf8Column);
        assertEquals("utf8mb3", converted.getCharacterSet());
        assertEquals("utf8mb3_general_ci", converted.getCollation());

        // 非 MySQL 来源没有字符集信息时不输出非法子句
        ColumnMeta plain = new ColumnMeta("c_plain", "VARCHAR", 255, 255, 0);
        assertEquals("`c_plain` VARCHAR(255)", converter.generateColumnDDL(plain));
    }

    @Test
    void normalizesZeroDateDefaultsForNoZeroDateTargets() {
        ColumnMeta timestamp = new ColumnMeta("ts", "TIMESTAMP");
        timestamp.setNullable(false);
        timestamp.setDefaultDefinition("'0000-00-00 00:00:00'");
        String timestampDdl = converter.generateColumnDDL(timestamp);
        assertFalse(timestampDdl.contains("0000-00-00"), timestampDdl);
        assertTrue(timestampDdl.contains("NULL DEFAULT NULL"), timestampDdl);

        // 回退到 JDBC COLUMN_DEF 的零日期同样归一化
        ColumnMeta rawDefault = new ColumnMeta("updated_at", "DATETIME");
        rawDefault.setNullable(false);
        rawDefault.setDefaultValue("0000-00-00 00:00:00.000000");
        String datetimeDdl = converter.generateColumnDDL(rawDefault);
        assertFalse(datetimeDdl.contains("0000-00-00"), datetimeDdl);
        assertTrue(datetimeDdl.contains("DATETIME DEFAULT NULL"), datetimeDdl);
        assertFalse(datetimeDdl.contains("NOT NULL"), datetimeDdl);

        ColumnMeta date = new ColumnMeta("effective_date", "DATE");
        date.setNullable(false);
        date.setDefaultDefinition("'0000-00-00'");
        assertTrue(converter.generateColumnDDL(date).endsWith("`effective_date` DATE DEFAULT NULL"));
    }

    @Test
    void allowsNullForNotNullTemporalColumnsForZeroDateData() {
        // 源库非严格模式允许 NOT NULL DATETIME 写入零日期，JDBC 读取时会转换为 NULL；
        // 目标端必须允许 NULL，否则写入报 Column 'create_time_' cannot be null。
        ColumnMeta createTime = new ColumnMeta("create_time_", "DATETIME");
        createTime.setNullable(false);
        String ddl = converter.generateColumnDDL(createTime);
        assertFalse(ddl.contains("NOT NULL"), ddl);
        assertTrue(ddl.endsWith("`create_time_` DATETIME"), ddl);

        ColumnMeta timestamp = new ColumnMeta("ts", "TIMESTAMP");
        timestamp.setNullable(false);
        String tsDdl = converter.generateColumnDDL(timestamp);
        assertTrue(tsDdl.endsWith("`ts` TIMESTAMP NULL"), tsDdl);

        // 即使有正常默认值，显式写入的零日期仍会被读成 NULL，目标列也需要允许 NULL，同时保留默认值
        ColumnMeta startDate = new ColumnMeta("startdate", "DATETIME");
        startDate.setNullable(false);
        startDate.setDefaultDefinition("CURRENT_TIMESTAMP");
        String startDateDdl = converter.generateColumnDDL(startDate);
        assertFalse(startDateDdl.contains("NOT NULL"), startDateDdl);
        assertTrue(startDateDdl.endsWith("`startdate` DATETIME DEFAULT CURRENT_TIMESTAMP"), startDateDdl);

        // TIME 的 00:00:00 合法，不参与零日期兼容；非时间列的非空约束也不受影响
        ColumnMeta time = new ColumnMeta("c_time", "TIME");
        time.setNullable(false);
        assertTrue(converter.generateColumnDDL(time).contains("NOT NULL"));

        ColumnMeta id = new ColumnMeta("id", "BIGINT");
        id.setNullable(false);
        assertTrue(converter.generateColumnDDL(id).contains("NOT NULL"));
    }
}
