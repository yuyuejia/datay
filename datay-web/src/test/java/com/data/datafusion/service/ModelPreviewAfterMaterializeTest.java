package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.DataModel;
import com.data.datafusion.repository.DataModelRepository;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.MaterializeFieldDTO;
import com.data.datafusion.service.dto.MaterializeRequestDTO;
import com.data.datafusion.service.dto.MaterializeResponseDTO;
import com.data.datafusion.service.dto.ModelPreviewDTO;
import com.data.datafusion.service.materialize.DuckLakeMaterializeOptions;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
import com.data.datasource.DataSourceConnection;
import com.data.datasource.DataSourceProviderFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 物化后立即预览的真实数据库联调测试。
 *
 * <p>默认跳过，设置 {@code MODEL_PREVIEW_IT=true} 后执行。DuckDB / DuckLake 使用临时文件；
 * PostgreSQL 使用本机 {@code jdbc:postgresql://127.0.0.1:5432/postgres}，
 * 可通过 {@code MODEL_PREVIEW_PG_URL}、{@code MODEL_PREVIEW_PG_USER}、
 * {@code MODEL_PREVIEW_PG_PASSWORD} 覆盖。</p>
 */
@EnabledIfEnvironmentVariable(named = "MODEL_PREVIEW_IT", matches = "true")
class ModelPreviewAfterMaterializeTest {

    private static final String TABLE = "model_preview_events";

    private static final MaterializeOptionsService OPTIONS = new MaterializeOptionsService(
        List.of(new DuckLakeMaterializeOptions())
    );

    @Test
    void duckDbMaterializedTableCanBePreviewed() throws Exception {
        Path dir = Files.createTempDirectory("datay-preview-duckdb-it");
        DataSourceDTO dataSource = dataSource("ds-duckdb", "DUCKDB", "jdbc:duckdb:" + dir.resolve("preview.duckdb"), "main");
        try {
            execute(dataSource, "CREATE SCHEMA IF NOT EXISTS preview_demo");
            materialize(dataSource, "preview_demo");
            execute(dataSource, "INSERT INTO preview_demo." + TABLE + " VALUES (1, 'duckdb')");

            ModelPreviewDTO preview = preview(dataSource, "preview_demo");
            assertThat(preview.table()).isEqualTo("preview_demo." + TABLE);
            assertThat(preview.columns()).containsExactly("id", "name");
            assertThat(preview.rows()).hasSize(1);
            assertThat(preview.rows().get(0)).containsEntry("name", "duckdb");
        } finally {
            deleteQuietly(dir);
        }
    }

    @Test
    void duckLakeMaterializedTableCanBePreviewedWithPlainAndLegacySchema() throws Exception {
        Path dir = Files.createTempDirectory("datay-preview-ducklake-it");
        DataSourceDTO dataSource = dataSource(
            "ds-ducklake",
            "DUCKLAKE",
            "ducklake:" + dir.resolve("preview.ducklake"),
            "main"
        );
        try {
            execute(dataSource, "CREATE SCHEMA IF NOT EXISTS ducklake.game_demo");
            materialize(dataSource, "game_demo");
            execute(dataSource, "INSERT INTO ducklake.game_demo." + TABLE + " VALUES (1, 'ducklake')");

            ModelPreviewDTO plainSchema = preview(dataSource, "game_demo");
            assertThat(plainSchema.table()).isEqualTo("ducklake.game_demo." + TABLE);
            assertThat(plainSchema.columns()).containsExactly("id", "name");
            assertThat(plainSchema.rows()).hasSize(1);
            assertThat(plainSchema.rows().get(0)).containsEntry("name", "ducklake");

            ModelPreviewDTO legacySchema = preview(dataSource, "ducklake.game_demo");
            assertThat(legacySchema.table()).isEqualTo("ducklake.game_demo." + TABLE);
            assertThat(legacySchema.rows()).hasSize(1);
        } finally {
            deleteQuietly(dir);
        }
    }

    @Test
    void duckDbPreviewSqlHandlesMixedCaseIdentifiers() throws Exception {
        Path dir = Files.createTempDirectory("datay-preview-duckdb-identifiers-it");
        DataSourceDTO dataSource = dataSource("ds-duckdb-identifiers", "DUCKDB", "jdbc:duckdb:" + dir.resolve("preview.duckdb"), "main");
        try {
            execute(dataSource, "CREATE SCHEMA \"Preview_Demo\"");
            execute(dataSource, "CREATE TABLE \"Preview_Demo\".\"Order Items\" (id BIGINT, name VARCHAR)");
            execute(dataSource, "INSERT INTO \"Preview_Demo\".\"Order Items\" VALUES (1, 'duckdb')");

            // 传入带引号的 schema，验证 provider 会先去掉外层引号再按方言重新引用
            ModelPreviewDTO preview = preview(dataSource, "\"Preview_Demo\"", "Order Items");
            assertThat(preview.table()).isEqualTo("Preview_Demo.Order Items");
            assertThat(preview.columns()).containsExactly("id", "name");
            assertThat(preview.rows()).hasSize(1);
            assertThat(preview.rows().get(0)).containsEntry("name", "duckdb");
        } finally {
            deleteQuietly(dir);
        }
    }

    @Test
    void postgresqlMaterializedTableCanBePreviewed() throws Exception {
        String url = env("MODEL_PREVIEW_PG_URL", "jdbc:postgresql://127.0.0.1:5432/postgres");
        DataSourceDTO dataSource = dataSource("ds-pg", "POSTGRESQL", url, "public");
        dataSource.setUsername(env("MODEL_PREVIEW_PG_USER", "chenjie"));
        dataSource.setPassword(env("MODEL_PREVIEW_PG_PASSWORD", null));
        String schema = "preview_it_" + System.nanoTime();
        try {
            execute(dataSource, "CREATE SCHEMA IF NOT EXISTS " + schema);
            materialize(dataSource, schema);
            execute(dataSource, "INSERT INTO " + schema + "." + TABLE + " VALUES (1, 'postgres')");

            ModelPreviewDTO preview = preview(dataSource, schema);
            assertThat(preview.table()).isEqualTo(schema + "." + TABLE);
            assertThat(preview.columns()).containsExactly("id", "name");
            assertThat(preview.rows()).hasSize(1);
            assertThat(preview.rows().get(0)).containsEntry("name", "postgres");
        } finally {
            try {
                execute(dataSource, "DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            } catch (Exception ignored) {
                // 清理失败不影响验证结果
            }
        }
    }

    @Test
    void postgresqlPreviewSqlHandlesMixedCaseIdentifiers() throws Exception {
        String url = env("MODEL_PREVIEW_PG_URL", "jdbc:postgresql://127.0.0.1:5432/postgres");
        DataSourceDTO dataSource = dataSource("ds-pg-identifiers", "POSTGRESQL", url, "public");
        dataSource.setUsername(env("MODEL_PREVIEW_PG_USER", "chenjie"));
        dataSource.setPassword(env("MODEL_PREVIEW_PG_PASSWORD", null));
        String schema = "Preview_it_" + System.nanoTime();
        String quotedSchema = "\"" + schema + "\"";
        try {
            execute(dataSource, "CREATE SCHEMA " + quotedSchema);
            execute(dataSource, "CREATE TABLE " + quotedSchema + ".\"Order Items\" (id BIGINT, name VARCHAR(255))");
            execute(dataSource, "INSERT INTO " + quotedSchema + ".\"Order Items\" VALUES (1, 'postgres')");

            ModelPreviewDTO preview = preview(dataSource, quotedSchema, "Order Items");
            assertThat(preview.table()).isEqualTo(schema + ".Order Items");
            assertThat(preview.columns()).containsExactly("id", "name");
            assertThat(preview.rows()).hasSize(1);
            assertThat(preview.rows().get(0)).containsEntry("name", "postgres");
        } finally {
            try {
                execute(dataSource, "DROP SCHEMA IF EXISTS " + quotedSchema + " CASCADE");
            } catch (Exception ignored) {
                // 清理失败不影响验证结果
            }
        }
    }

    private void materialize(DataSourceDTO dataSource, String schema) {
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne(dataSource.getId())).thenReturn(Optional.of(dataSource));
        DataModelMaterializeService service = new DataModelMaterializeService(dataSourceService, OPTIONS);

        MaterializeRequestDTO request = new MaterializeRequestDTO();
        request.setDataSourceId(dataSource.getId());
        request.setSchemaName(schema);
        request.setTableName(TABLE);
        request.setOverwrite(Boolean.TRUE);
        request.setFields(List.of(field("id", "BIGINT"), field("name", "VARCHAR")));

        MaterializeResponseDTO response = service.materialize(request);
        assertThat(response.isSuccess()).as(response.getMessage()).isTrue();
    }

    private ModelPreviewDTO preview(DataSourceDTO dataSource, String schema) throws Exception {
        return preview(dataSource, schema, TABLE);
    }

    private ModelPreviewDTO preview(DataSourceDTO dataSource, String schema, String table) throws Exception {
        DataModel model = new DataModel();
        model.setId("model-1");
        model.setCode(table);
        model.setSchemaName(schema);
        model.setTableName(table);
        model.setDataSourceId(dataSource.getId());

        DataModelRepository repository = mock(DataModelRepository.class);
        when(repository.findById("model-1")).thenReturn(Optional.of(model));
        DataSourceService dataSourceService = mock(DataSourceService.class);
        when(dataSourceService.findOne(dataSource.getId())).thenReturn(Optional.of(dataSource));

        return new DataModelPreviewService(
            repository,
            dataSourceService,
            new DataSourceQueryService()
        ).preview("model-1", 10);
    }

    private void execute(DataSourceDTO dataSource, String sql) throws Exception {
        try (
            DataSourceConnection connection = DataSourceProviderFactory.connect(
                DataSourceQueryService.toDatasourceInfo(dataSource)
            )
        ) {
            connection.executeUpdate(sql, null);
        }
    }

    private static MaterializeFieldDTO field(String name, String physicalType) {
        MaterializeFieldDTO field = new MaterializeFieldDTO();
        field.setFieldName(name);
        field.setLogicalType("STRING");
        field.setPhysicalType(physicalType);
        return field;
    }

    private static DataSourceDTO dataSource(String id, String type, String url, String schema) {
        DataSourceDTO dto = new DataSourceDTO();
        dto.setId(id);
        dto.setName(id);
        dto.setType(type);
        dto.setUrl(url);
        dto.setSchemaName(schema);
        return dto;
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static void deleteQuietly(Path dir) {
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                    // 临时目录清理失败不影响测试结果
                }
            });
        } catch (Exception ignored) {
            // ignore
        }
    }
}
