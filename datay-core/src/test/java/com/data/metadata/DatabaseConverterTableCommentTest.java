package com.data.metadata;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.impl.PostgresqlConverter;
import org.junit.jupiter.api.Test;

/**
 * 表级注释需要在源/目标类型转换后保留，否则自动建表会丢失表注释。
 */
class DatabaseConverterTableCommentTest {

    @Test
    void keepsTableCommentWhenConvertingSameType() {
        DatabaseConverter.register("kingbase", new PostgresqlConverter());

        TableMeta source = new TableMeta("T1");
        source.setSchema("public");
        source.setComment("默认值验证表");
        source.addColumn(new ColumnMeta("ID", "INTEGER"));

        TableMeta converted = DatabaseConverter.convert("KINGBASE", "KINGBASE", source);

        assertTrue(converted.getComment().equals("默认值验证表"));
        String ddl = DatabaseConverter.generateTableDDL("KINGBASE", converted);
        assertTrue(ddl.contains("COMMENT ON TABLE \"t1\" IS '默认值验证表'"), ddl);
    }
}
