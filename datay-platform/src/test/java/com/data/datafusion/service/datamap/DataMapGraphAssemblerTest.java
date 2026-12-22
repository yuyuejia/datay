package com.data.datafusion.service.datamap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.AnalysisDataset;
import com.data.datafusion.domain.DataModel;
import com.data.datafusion.domain.DataSource;
import com.data.datafusion.repository.AnalysisDashboardRepository;
import com.data.datafusion.repository.AnalysisDatasetRepository;
import com.data.datafusion.repository.DataApiRepository;
import com.data.datafusion.repository.DataModelRepository;
import com.data.datafusion.repository.DataSourceRepository;
import com.data.datafusion.repository.DataSyncRepository;
import com.data.datafusion.repository.DataSyncTableConfigRepository;
import com.data.datafusion.repository.ETLNodeRepository;
import com.data.datafusion.repository.ETLTaskRepository;
import com.data.datafusion.repository.MetadataCollectTaskRepository;
import com.data.datafusion.repository.MetricRepository;
import com.data.datafusion.repository.ModelFieldRepository;
import com.data.datafusion.service.dashboard.AnalysisDatasetResolver;
import com.data.datafusion.service.datamap.DataMapGraphAssembler.GraphBuildResult;
import com.data.datafusion.service.dto.datamap.DataMapAssetTypes;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import com.data.datafusion.service.lineage.SqlLineageParser;
import com.data.datafusion.service.lineage.SqlReferences;
import com.data.datafusion.service.lineage.TableRef;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DataMapGraphAssemblerTest {

    @Test
    void unqualifiedTableReferenceReusesSingleTableNodeUnderDefaultSchema() {
        DataSource dataSource = dataSource();
        DataModel model = new DataModel()
            .id("model-1")
            .name("销售模型")
            .dataSourceId("ds-1")
            .schemaName("main")
            .tableName("ads_daily_sales");
        AnalysisDataset dataset = datasetReferencing("ads_daily_sales");

        GraphBuildResult result = build(dataSource, List.of(model), List.of(dataset));

        List<DataMapNodeDTO> tableNodes = tableNodes(result);
        assertThat(tableNodes).hasSize(1);
        DataMapNodeDTO table = tableNodes.get(0);
        assertThat(table.id()).isEqualTo("table:ds-1:main.ads_daily_sales");
        assertThat(table.schema()).isEqualTo("main");
        assertThat(result.edges())
            .filteredOn(edge -> "REFERENCES".equals(edge.relation()))
            .singleElement()
            .satisfies(edge -> {
                assertThat(edge.source()).isEqualTo("dataset:dataset-1");
                assertThat(edge.target()).isEqualTo(table.id());
            });
        assertThat(result.edges())
            .filteredOn(edge -> "MAPS_TO".equals(edge.relation()))
            .singleElement()
            .extracting(edge -> edge.target())
            .isEqualTo(table.id());
    }

    @Test
    void unqualifiedTableReferenceUsesDataSourceDefaultSchemaWhenTableDoesNotExistYet() {
        GraphBuildResult result = build(dataSource(), List.of(), List.of(datasetReferencing("ads_daily_sales")));

        List<DataMapNodeDTO> tableNodes = tableNodes(result);
        assertThat(tableNodes).hasSize(1);
        DataMapNodeDTO table = tableNodes.get(0);
        assertThat(table.id()).isEqualTo("table:ds-1:main.ads_daily_sales");
        assertThat(table.schema()).isEqualTo("main");
        assertThat(result.nodes())
            .filteredOn(node -> DataMapAssetTypes.SCHEMA.equals(node.type()))
            .extracting(DataMapNodeDTO::id)
            .contains("schema:ds-1:main");
    }

    private DataSource dataSource() {
        return new DataSource().id("ds-1").name("数仓").type("DUCKDB").schemaName("main");
    }

    private AnalysisDataset datasetReferencing(String table) {
        AnalysisDataset dataset = new AnalysisDataset();
        dataset.setId("dataset-1");
        dataset.setName("销售数据集");
        dataset.setType(AnalysisDataset.TYPE_SQL);
        dataset.setDataSourceId("ds-1");
        dataset.setDefinition("{\"sql\":\"select * from " + table + "\"}");
        return dataset;
    }

    private List<DataMapNodeDTO> tableNodes(GraphBuildResult result) {
        return result
            .nodes()
            .stream()
            .filter(node -> DataMapAssetTypes.TABLE.equals(node.type()))
            .toList();
    }

    private GraphBuildResult build(
        DataSource dataSource,
        List<DataModel> models,
        List<AnalysisDataset> datasets
    ) {
        DataSourceRepository dataSourceRepository = mock(DataSourceRepository.class);
        MetadataCollectTaskRepository metadataCollectTaskRepository = mock(MetadataCollectTaskRepository.class);
        ETLTaskRepository etlTaskRepository = mock(ETLTaskRepository.class);
        ETLNodeRepository etlNodeRepository = mock(ETLNodeRepository.class);
        DataSyncRepository dataSyncRepository = mock(DataSyncRepository.class);
        DataSyncTableConfigRepository dataSyncTableConfigRepository = mock(DataSyncTableConfigRepository.class);
        DataModelRepository dataModelRepository = mock(DataModelRepository.class);
        ModelFieldRepository modelFieldRepository = mock(ModelFieldRepository.class);
        MetricRepository metricRepository = mock(MetricRepository.class);
        AnalysisDatasetRepository analysisDatasetRepository = mock(AnalysisDatasetRepository.class);
        AnalysisDashboardRepository analysisDashboardRepository = mock(AnalysisDashboardRepository.class);
        DataApiRepository dataApiRepository = mock(DataApiRepository.class);
        MetadataSnapshotLoader metadataSnapshotLoader = mock(MetadataSnapshotLoader.class);
        EtlTableRefResolver etlTableRefResolver = mock(EtlTableRefResolver.class);
        SqlLineageParser sqlLineageParser = mock(SqlLineageParser.class);
        AnalysisDatasetResolver analysisDatasetResolver = mock(AnalysisDatasetResolver.class);

        when(dataSourceRepository.findAll()).thenReturn(List.of(dataSource));
        when(metadataCollectTaskRepository.findAll()).thenReturn(List.of());
        when(etlTaskRepository.findAll()).thenReturn(List.of());
        when(etlNodeRepository.findAll()).thenReturn(List.of());
        when(dataSyncRepository.findAll()).thenReturn(List.of());
        when(dataSyncTableConfigRepository.findAll()).thenReturn(List.of());
        when(dataModelRepository.findAll()).thenReturn(models);
        when(modelFieldRepository.findAll()).thenReturn(List.of());
        when(metricRepository.findAll()).thenReturn(List.of());
        when(analysisDatasetRepository.findAll()).thenReturn(datasets);
        when(analysisDashboardRepository.findAll()).thenReturn(List.of());
        when(dataApiRepository.findAll()).thenReturn(List.of());
        when(analysisDatasetResolver.parseDefinition(anyString())).thenReturn(
            Map.of("sql", "select * from ads_daily_sales")
        );
        when(sqlLineageParser.parse(anyString())).thenReturn(
            new SqlReferences(Set.of(TableRef.of(null, null, "ads_daily_sales")), Set.of(), false)
        );

        DataMapGraphAssembler assembler = new DataMapGraphAssembler(
            dataSourceRepository,
            metadataCollectTaskRepository,
            etlTaskRepository,
            etlNodeRepository,
            dataSyncRepository,
            dataSyncTableConfigRepository,
            dataModelRepository,
            modelFieldRepository,
            metricRepository,
            analysisDatasetRepository,
            analysisDashboardRepository,
            dataApiRepository,
            metadataSnapshotLoader,
            etlTableRefResolver,
            sqlLineageParser,
            analysisDatasetResolver,
            new ObjectMapper()
        );
        return assembler.build("system");
    }
}
