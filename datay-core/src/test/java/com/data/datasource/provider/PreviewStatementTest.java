package com.data.datasource.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.data.datasource.DataSourceProvider;
import com.data.datasource.DataSourceProviderFactory;
import com.data.datasource.PreviewStatement;
import com.data.job.DatasourceInfo;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PreviewStatementTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("dialectCases")
    void shouldGeneratePreviewSqlForDialect(String type, String url, String expectedSql, String expectedTable) {
        PreviewStatement statement = preview(type, url, "preview_demo", "model_preview_events");

        assertEquals(expectedSql, statement.sql());
        assertEquals(expectedTable, statement.table());
    }

    @Test
    void duckLakeShouldNormalizePlainLegacyAndQuotedLegacySchema() {
        for (String schema : new String[] { "game_demo", "ducklake.game_demo", "\"ducklake\".\"game_demo\"" }) {
            PreviewStatement statement = preview(
                "DUCKLAKE",
                "ducklake:/tmp/demo.ducklake",
                schema,
                "dim_exchange_rate"
            );

            assertEquals("SELECT * FROM \"ducklake\".\"game_demo\".\"dim_exchange_rate\" LIMIT 10", statement.sql());
            assertEquals("ducklake.game_demo.dim_exchange_rate", statement.table());
        }
    }

    @Test
    void polarisShouldNormalizePlainAndLegacySchema() {
        for (String schema : new String[] { "game_demo", "polaris.game_demo", "\"polaris\".\"game_demo\"" }) {
            PreviewStatement statement = preview(
                "POLARIS",
                "polaris://localhost:8181/quickstart_catalog",
                schema,
                "dim_exchange_rate"
            );

            assertEquals("SELECT * FROM \"polaris\".\"game_demo\".\"dim_exchange_rate\" LIMIT 10", statement.sql());
            assertEquals("polaris.game_demo.dim_exchange_rate", statement.table());
        }
    }

    @Test
    void shouldOmitSchemaWhenSchemaIsBlank() {
        assertEquals("SELECT * FROM `model_preview_events` LIMIT 10", preview("MYSQL", mysqlUrl(), null, "model_preview_events").sql());
        assertEquals("SELECT * FROM `model_preview_events` LIMIT 10", preview("MYSQL", mysqlUrl(), "  ", "model_preview_events").sql());
        assertEquals(
            "SELECT * FROM \"model_preview_events\" LIMIT 10",
            preview("POSTGRESQL", postgresUrl(), null, "model_preview_events").sql()
        );
        assertEquals(
            "SELECT TOP 10 * FROM [model_preview_events]",
            preview("SQLSERVER", sqlServerUrl(), null, "model_preview_events").sql()
        );
    }

    @Test
    void shouldEscapeIdentifierQuotesPerDialect() {
        assertEquals(
            "SELECT * FROM `preview``demo`.`order``items` LIMIT 10",
            preview("MYSQL", mysqlUrl(), "preview`demo", "order`items").sql()
        );
        assertEquals(
            "SELECT * FROM \"preview\"\"demo\".\"order\"\"items\" LIMIT 10",
            preview("POSTGRESQL", postgresUrl(), "preview\"demo", "order\"items").sql()
        );
        assertEquals(
            "SELECT TOP 10 * FROM [preview]]demo].[order]]items]",
            preview("SQLSERVER", sqlServerUrl(), "preview]demo", "order]items").sql()
        );
    }

    @Test
    void mongoShouldGenerateJsonFindEnvelope() {
        PreviewStatement statement = preview("MONGODB", "mongodb://localhost:27017/demo", "demo", "events");

        assertEquals("{\"database\":\"demo\",\"collection\":\"events\",\"filter\":{},\"limit\":10}", statement.sql());
        assertEquals("demo.events", statement.table());
    }

    @Test
    void mongoShouldOmitDatabaseWhenSchemaIsBlank() {
        PreviewStatement statement = preview("MONGODB", "mongodb://localhost:27017/demo", null, "events");

        assertEquals("{\"collection\":\"events\",\"filter\":{},\"limit\":10}", statement.sql());
        assertEquals("events", statement.table());
    }

    @Test
    void unsupportedProviderShouldRejectPreviewExplicitly() {
        DatasourceInfo info = info("REDIS", "redis://localhost:6379");
        DataSourceProvider provider = DataSourceProviderFactory.require(info.getType());

        UnsupportedOperationException error = assertThrows(
            UnsupportedOperationException.class,
            () -> provider.buildPreviewStatement(info, null, "events", 10)
        );
        assertFalse(error.getMessage().isBlank());
    }

    private static Stream<Arguments> dialectCases() {
        return Stream.of(
            backtickCase("MYSQL", mysqlUrl()),
            backtickCase("TIDB", "jdbc:mysql://localhost:4000/demo"),
            backtickCase("MARIADB", "jdbc:mysql://localhost:3306/demo"),
            backtickCase("STARROCKS", "jdbc:mysql://localhost:9030/demo"),
            backtickCase("OCEANBASE", "jdbc:mysql://localhost:2881/demo"),
            backtickCase("POLARDB", "jdbc:mysql://localhost:3306/demo"),
            backtickCase("DORIS", "jdbc:mysql://localhost:9030/demo"),
            backtickCase("CLICKHOUSE", "jdbc:clickhouse://localhost:8123/default"),
            backtickCase("TDENGINE", "jdbc:TAOS://localhost:6030/demo"),
            backtickCase("HIVE", "jdbc:hive2://localhost:10000/demo"),
            doubleQuoteCase("POSTGRESQL", postgresUrl()),
            doubleQuoteCase("GREENPLUM", postgresUrl()),
            doubleQuoteCase("YMATRIX", postgresUrl()),
            doubleQuoteCase("GAUSSDB", postgresUrl()),
            doubleQuoteCase("KINGBASE", "jdbc:kingbase8://localhost:54321/demo"),
            doubleQuoteCase("VERTICA", "jdbc:vertica://localhost:5433/demo"),
            doubleQuoteCase("DUCKDB", "jdbc:duckdb:/tmp/preview.duckdb"),
            doubleQuoteCase("SQLITE", "jdbc:sqlite:/tmp/preview.db"),
            doubleQuoteCase("DM", "jdbc:dm://localhost:5236/demo"),
            doubleQuoteCase("HANA", "jdbc:sap://localhost:30015/?databaseName=HXE"),
            doubleQuoteCase("IOTDB", "jdbc:iotdb://localhost:6667?sql_dialect=table"),
            Arguments.of(
                "IOTDB_TREE",
                "jdbc:iotdb://localhost:6667/",
                "SELECT * FROM preview_demo.model_preview_events LIMIT 10",
                "preview_demo.model_preview_events"
            ),
            Arguments.of(
                "GBASE8S",
                "jdbc:gbasedbt-sqli://localhost:9088/demo:GBASEDBTSERVER=gbase01",
                "SELECT FIRST 10 * FROM \"preview_demo\".\"model_preview_events\"",
                "preview_demo.model_preview_events"
            ),
            Arguments.of(
                "ORACLE",
                "jdbc:oracle:thin:@//localhost:1521/demo",
                "SELECT * FROM \"preview_demo\".\"model_preview_events\" WHERE ROWNUM <= 10",
                "preview_demo.model_preview_events"
            ),
            Arguments.of(
                "SQLSERVER",
                sqlServerUrl(),
                "SELECT TOP 10 * FROM [preview_demo].[model_preview_events]",
                "preview_demo.model_preview_events"
            ),
            Arguments.of(
                "DUCKLAKE",
                "ducklake:/tmp/demo.ducklake",
                "SELECT * FROM \"ducklake\".\"preview_demo\".\"model_preview_events\" LIMIT 10",
                "ducklake.preview_demo.model_preview_events"
            ),
            Arguments.of(
                "POLARIS",
                "polaris://localhost:8181/quickstart_catalog",
                "SELECT * FROM \"polaris\".\"preview_demo\".\"model_preview_events\" LIMIT 10",
                "polaris.preview_demo.model_preview_events"
            )
        );
    }

    private static Arguments backtickCase(String type, String url) {
        return Arguments.of(
            type,
            url,
            "SELECT * FROM `preview_demo`.`model_preview_events` LIMIT 10",
            "preview_demo.model_preview_events"
        );
    }

    private static Arguments doubleQuoteCase(String type, String url) {
        return Arguments.of(
            type,
            url,
            "SELECT * FROM \"preview_demo\".\"model_preview_events\" LIMIT 10",
            "preview_demo.model_preview_events"
        );
    }

    private static String mysqlUrl() {
        return "jdbc:mysql://localhost:3306/demo";
    }

    private static String postgresUrl() {
        return "jdbc:postgresql://localhost:5432/demo";
    }

    private static String sqlServerUrl() {
        return "jdbc:sqlserver://localhost:1433;databaseName=demo";
    }

    private static PreviewStatement preview(String type, String url, String schema, String table) {
        return DataSourceProviderFactory.require(type).buildPreviewStatement(info(type, url), schema, table, 10);
    }

    private static DatasourceInfo info(String type, String url) {
        DatasourceInfo info = new DatasourceInfo();
        info.setType(type);
        info.setUrl(url);
        return info;
    }
}
