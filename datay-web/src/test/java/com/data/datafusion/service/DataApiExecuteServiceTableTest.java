package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link DataApiExecuteService} 表来源返回字段投影的单元测试。
 */
class DataApiExecuteServiceTableTest {

    @Test
    void shouldUseWildcardWhenNoColumnsSelected() {
        assertThat(DataApiExecuteService.buildSelectProjection("MYSQL", null)).isEqualTo("*");
        assertThat(DataApiExecuteService.buildSelectProjection("MYSQL", List.of())).isEqualTo("*");
    }

    @Test
    void shouldQuoteSelectedColumnsInConfiguredOrder() {
        String projection = DataApiExecuteService.buildSelectProjection("MYSQL", List.of("name", "id"));

        assertThat(projection).isEqualTo("`name`, `id`");
    }

    @Test
    void shouldUseDoubleQuotesForNonMysqlDatabase() {
        String projection = DataApiExecuteService.buildSelectProjection("POSTGRESQL", List.of("id"));

        assertThat(projection).isEqualTo("\"id\"");
    }

    @Test
    void shouldNotValidateColumnExistenceBeforeExecution() {
        String projection = DataApiExecuteService.buildSelectProjection("MYSQL", List.of("id", "missing_field"));

        assertThat(projection).isEqualTo("`id`, `missing_field`");
    }
}

