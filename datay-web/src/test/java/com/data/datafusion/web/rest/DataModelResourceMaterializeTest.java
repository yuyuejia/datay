package com.data.datafusion.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.repository.DataModelRepository;
import com.data.datafusion.service.DataModelLineageService;
import com.data.datafusion.service.DataModelMaterializeService;
import com.data.datafusion.service.DataModelPreviewService;
import com.data.datafusion.service.DataModelService;
import com.data.datafusion.service.DataSourceService;
import com.data.datafusion.service.DimensionValueService;
import com.data.datafusion.service.ModelFieldService;
import com.data.datafusion.service.TimeDimensionDataService;
import com.data.datafusion.service.dto.DataModelDTO;
import com.data.datafusion.service.dto.DataSourceDTO;
import com.data.datafusion.service.dto.MaterializeRequestDTO;
import com.data.datafusion.service.dto.MaterializeResponseDTO;
import com.data.datafusion.service.materialize.DorisMaterializeOptions;
import com.data.datafusion.service.materialize.MaterializeOptionsService;
import com.data.metadata.impl.DorisConverter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DataModelResourceMaterializeTest {

    private final DataModelService dataModelService = mock(DataModelService.class);
    private final DataModelMaterializeService materializeService = mock(DataModelMaterializeService.class);
    private final DataSourceService dataSourceService = mock(DataSourceService.class);
    private final MaterializeOptionsService optionsService = new MaterializeOptionsService(List.of(new DorisMaterializeOptions()));

    private DataModelResource resource;

    @BeforeEach
    void setUp() {
        resource = new DataModelResource(
            dataModelService,
            mock(DataModelRepository.class),
            mock(ModelFieldService.class),
            materializeService,
            dataSourceService,
            mock(TimeDimensionDataService.class),
            mock(DimensionValueService.class),
            mock(DataModelPreviewService.class),
            mock(DataModelLineageService.class),
            optionsService
        );
        DataSourceDTO dataSource = new DataSourceDTO();
        dataSource.setId("ds-1");
        dataSource.setType("DORIS");
        dataSource.setUrl("jdbc:mysql://127.0.0.1:9030/dw");
        when(dataSourceService.findOne("ds-1")).thenReturn(Optional.of(dataSource));
    }

    @Test
    void materializeOptionsEndpointReturnsDefaultsAndSavedValues() {
        DataModelDTO model = model("ds-1", Map.of(DorisConverter.OPTION_BUCKETS, "16"));
        when(dataModelService.findOne("m1")).thenReturn(Optional.of(model));

        var response = resource.getMaterializeOptions("m1", "ds-1").getBody();

        assertThat(response).isNotNull();
        assertThat(response.getDbType()).isEqualTo("DORIS");
        assertThat(response.getOptions()).isNotEmpty();
        assertThat(response.getValues())
            .containsEntry(DorisConverter.OPTION_BUCKETS, "16")
            .containsEntry(DorisConverter.OPTION_REPLICATION_NUM, "1")
            .containsEntry(DorisConverter.OPTION_DISTRIBUTION_TYPE, "HASH");
    }

    @Test
    void materializeOptionsEndpointIgnoresSavedValuesForAnotherDataSource() {
        DataModelDTO model = model("ds-old", Map.of(DorisConverter.OPTION_BUCKETS, "16"));
        when(dataModelService.findOne("m1")).thenReturn(Optional.of(model));

        var response = resource.getMaterializeOptions("m1", "ds-1").getBody();

        assertThat(response).isNotNull();
        assertThat(response.getValues()).containsEntry(DorisConverter.OPTION_BUCKETS, "10");
    }

    @Test
    void generateDdlFallsBackToSavedOptionsWhenRequestOmitsThem() {
        DataModelDTO model = model("ds-1", Map.of(DorisConverter.OPTION_BUCKETS, "16"));
        when(dataModelService.findOne("m1")).thenReturn(Optional.of(model));
        MaterializeResponseDTO ddlResponse = new MaterializeResponseDTO();
        ddlResponse.setSuccess(true);
        ddlResponse.setDdl("ddl");
        when(materializeService.generateDDL(any())).thenReturn(ddlResponse);

        MaterializeRequestDTO request = requestWithoutOptions();
        resource.generateMaterializeDDL("m1", request);

        ArgumentCaptor<MaterializeRequestDTO> captor = ArgumentCaptor.forClass(MaterializeRequestDTO.class);
        verify(materializeService).generateDDL(captor.capture());
        assertThat(captor.getValue().getDbOptions()).containsEntry(DorisConverter.OPTION_BUCKETS, "16");
    }

    @Test
    void generateDdlDoesNotOverrideExplicitOptions() {
        DataModelDTO model = model("ds-1", Map.of(DorisConverter.OPTION_BUCKETS, "16"));
        when(dataModelService.findOne("m1")).thenReturn(Optional.of(model));
        MaterializeResponseDTO ddlResponse = new MaterializeResponseDTO();
        ddlResponse.setSuccess(true);
        when(materializeService.generateDDL(any())).thenReturn(ddlResponse);

        MaterializeRequestDTO request = requestWithoutOptions();
        request.setDbOptions(Map.of(DorisConverter.OPTION_BUCKETS, "4"));
        resource.generateMaterializeDDL("m1", request);

        ArgumentCaptor<MaterializeRequestDTO> captor = ArgumentCaptor.forClass(MaterializeRequestDTO.class);
        verify(materializeService).generateDDL(captor.capture());
        assertThat(captor.getValue().getDbOptions()).containsEntry(DorisConverter.OPTION_BUCKETS, "4");
    }

    @Test
    void materializePersistsDbOptionsOnModel() {
        DataModelDTO model = model("ds-1", Map.of());
        when(dataModelService.findOne("m1")).thenReturn(Optional.of(model));
        when(dataModelService.partialUpdate(any())).thenReturn(Optional.of(model));
        MaterializeResponseDTO ok = new MaterializeResponseDTO();
        ok.setSuccess(true);
        ok.setMessage("模型物化成功");
        when(materializeService.materialize(any())).thenReturn(ok);

        Map<String, String> dbOptions = new LinkedHashMap<>();
        dbOptions.put(DorisConverter.OPTION_TABLE_MODEL, "DUPLICATE");
        dbOptions.put(DorisConverter.OPTION_BUCKETS, "6");
        MaterializeRequestDTO request = requestWithoutOptions();
        request.setDbOptions(dbOptions);

        resource.materialize("m1", request);

        ArgumentCaptor<DataModelDTO> captor = ArgumentCaptor.forClass(DataModelDTO.class);
        verify(dataModelService).partialUpdate(captor.capture());
        assertThat(captor.getValue().getMaterializeOptions()).containsExactlyInAnyOrderEntriesOf(dbOptions);
    }

    private DataModelDTO model(String dataSourceId, Map<String, String> options) {
        DataModelDTO model = new DataModelDTO();
        model.setId("m1");
        model.setDataSourceId(dataSourceId);
        model.setMaterializeOptions(options);
        return model;
    }

    private MaterializeRequestDTO requestWithoutOptions() {
        MaterializeRequestDTO request = new MaterializeRequestDTO();
        request.setDataSourceId("ds-1");
        request.setSchemaName("dw");
        request.setTableName("dim_date");
        return request;
    }
}
