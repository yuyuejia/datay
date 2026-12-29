package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link DataApiExecuteService} 自定义 SQL 占位符渲染与参数提取的单元测试。
 */
class DataApiExecuteServiceSqlTest {

    @Test
    void shouldBindDollarPlaceholderAsPreparedParameter() {
        DataApiExecuteService.RenderedSql rendered = DataApiExecuteService.renderSql(
            "select * from orders where id = ${id}",
            Map.of("id", "1")
        );

        assertThat(rendered.sql()).isEqualTo("select * from orders where id = ?");
        assertThat(rendered.bindParameterNames()).containsExactly("id");
    }

    @Test
    void shouldReplaceHashPlaceholderAsRawText() {
        DataApiExecuteService.RenderedSql rendered = DataApiExecuteService.renderSql(
            "select * from #{tableName} where id = ${id}",
            Map.of("tableName", "orders", "id", "1")
        );

        assertThat(rendered.sql()).isEqualTo("select * from orders where id = ?");
        assertThat(rendered.bindParameterNames()).containsExactly("id");
    }

    @Test
    void shouldKeepPreparedParameterOrderWhenMixedWithTextPlaceholder() {
        DataApiExecuteService.RenderedSql rendered = DataApiExecuteService.renderSql(
            "select * from #{tableName} where ${first} = ${second} and table2 = #{otherTable}",
            Map.of("tableName", "orders", "first", "a", "second", "b", "otherTable", "items")
        );

        assertThat(rendered.sql()).isEqualTo("select * from orders where ? = ? and table2 = items");
        assertThat(rendered.bindParameterNames()).containsExactly("first", "second");
    }

    @Test
    void shouldReplaceMissingOrEmptyTextPlaceholderWithEmptyText() {
        DataApiExecuteService.RenderedSql rendered = DataApiExecuteService.renderSql(
            "select * from #{tableName} where tag = '#{tag}'",
            Map.of("tag", "")
        );

        assertThat(rendered.sql()).isEqualTo("select * from  where tag = ''");
        assertThat(rendered.bindParameterNames()).isEmpty();
    }

    @Test
    void shouldExtractBothPlaceholderTypesForParameterNames() {
        List<String> names = DataApiExecuteService.extractParameterNames(
            "select * from #{tableName} where id = ${id} and name = ${name} and org = #{org}"
        );

        assertThat(names).containsExactly("tableName", "id", "name", "org");
    }

    @Test
    void shouldExtractSqlPlaceholdersInOrderWithType() {
        List<DataApiExecuteService.SqlPlaceholder> placeholders = DataApiExecuteService.extractSqlPlaceholders(
            "select * from #{tableName} where id = ${id}"
        );

        assertThat(placeholders)
            .containsExactly(
                new DataApiExecuteService.SqlPlaceholder("tableName", true),
                new DataApiExecuteService.SqlPlaceholder("id", false)
            );
        assertThat(placeholders.get(0).expression()).isEqualTo("#{tableName}");
        assertThat(placeholders.get(1).expression()).isEqualTo("${id}");
    }
}
