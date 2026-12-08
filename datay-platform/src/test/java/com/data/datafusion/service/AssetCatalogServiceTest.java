package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.AssetCatalogAttribute;
import com.data.datafusion.domain.AssetCatalogDirectory;
import com.data.datafusion.domain.AssetCatalogMount;
import com.data.datafusion.repository.AssetCatalogAttributeRepository;
import com.data.datafusion.repository.AssetCatalogDirectoryRepository;
import com.data.datafusion.repository.AssetCatalogMountRepository;
import com.data.datafusion.service.datamap.DataMapQueryService;
import com.data.datafusion.service.dto.AssetCatalogAttributeDTO;
import com.data.datafusion.service.dto.AssetCatalogMountDTO;
import com.data.datafusion.service.dto.AssetCatalogMountRequest;
import com.data.datafusion.service.dto.AssetCatalogTreeNodeDTO;
import com.data.datafusion.service.dto.datamap.DataMapAssetTypes;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import com.data.datafusion.service.mapper.AssetCatalogAttributeMapperImpl;
import com.data.datafusion.service.mapper.AssetCatalogDirectoryMapperImpl;
import com.data.datafusion.service.mapper.AssetCatalogMountMapperImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 资产目录核心逻辑单元测试：目录移动/删除、挂载幂等、属性写入与技术视角树。
 */
@ExtendWith(MockitoExtension.class)
class AssetCatalogServiceTest {

    @Mock
    private AssetCatalogDirectoryRepository directoryRepository;

    @Mock
    private AssetCatalogMountRepository mountRepository;

    @Mock
    private AssetCatalogAttributeRepository attributeRepository;

    @Mock
    private DataMapQueryService dataMapQueryService;

    @Mock
    private AssetTagService assetTagService;

    private AssetCatalogDirectoryService directoryService() {
        return new AssetCatalogDirectoryService(
            directoryRepository,
            mountRepository,
            new AssetCatalogDirectoryMapperImpl(),
            dataMapQueryService
        );
    }

    private AssetCatalogMountService mountService() {
        return new AssetCatalogMountService(
            mountRepository,
            directoryRepository,
            new AssetCatalogMountMapperImpl(),
            dataMapQueryService
        );
    }

    private AssetCatalogAttributeService attributeService() {
        return new AssetCatalogAttributeService(
            attributeRepository,
            new AssetCatalogAttributeMapperImpl(),
            dataMapQueryService,
            new ObjectMapper(),
            assetTagService
        );
    }

    private AssetCatalogTechnicalService technicalService() {
        return new AssetCatalogTechnicalService(dataMapQueryService);
    }

    @Test
    void moveDirectoryRejectsMovingUnderItselfOrDescendant() {
        AssetCatalogDirectory parent = new AssetCatalogDirectory().id("a").name("父目录");
        AssetCatalogDirectory child = new AssetCatalogDirectory().id("b").name("子目录").parentId("a");
        when(directoryRepository.findById("a")).thenReturn(Optional.of(parent));
        when(directoryRepository.existsById("b")).thenReturn(true);
        when(directoryRepository.findById("b")).thenReturn(Optional.of(child));

        assertThatThrownBy(() -> directoryService().move("a", "b", null))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(error ->
                assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST)
            );
    }

    @Test
    void deleteDirectoryMovesChildrenAndMountsToParent() {
        AssetCatalogDirectory directory = new AssetCatalogDirectory().id("a").name("待删除").parentId("root");
        AssetCatalogDirectory child = new AssetCatalogDirectory().id("b").name("子目录").parentId("a");
        AssetCatalogMount mount = new AssetCatalogMount().id("m").directoryId("a").assetNodeId("table:1");
        when(directoryRepository.findById("a")).thenReturn(Optional.of(directory));
        when(directoryRepository.findByParentIdOrderBySortOrderAsc("a")).thenReturn(List.of(child));
        when(mountRepository.findByDirectoryId("a")).thenReturn(List.of(mount));

        directoryService().delete("a");

        assertThat(child.getParentId()).isEqualTo("root");
        assertThat(mount.getDirectoryId()).isEqualTo("root");
        verify(directoryRepository).saveAll(List.of(child));
        verify(mountRepository).saveAll(List.of(mount));
        verify(directoryRepository).delete(directory);
    }

    @Test
    void mountIsIdempotentForSameDirectoryAndAsset() {
        AssetCatalogMount existing = new AssetCatalogMount()
            .id("mount-1")
            .directoryId("dir-1")
            .assetType(DataMapAssetTypes.TABLE)
            .assetNodeId("table:1")
            .displayName("订单表");
        when(directoryRepository.existsById("dir-1")).thenReturn(true);
        when(mountRepository.findFirstByDirectoryIdAndAssetNodeId("dir-1", "table:1")).thenReturn(Optional.of(existing));

        List<AssetCatalogMountDTO> result = mountService().mount(
            "dir-1",
            List.of(new AssetCatalogMountRequest(DataMapAssetTypes.TABLE, "table:1"))
        );

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getId()).isEqualTo("mount-1");
        verify(mountRepository, never()).save(any());
        verifyNoInteractions(dataMapQueryService);
    }

    @Test
    void mountResolvesDisplayNameFromDataMapNode() {
        when(directoryRepository.existsById("dir-1")).thenReturn(true);
        when(mountRepository.findFirstByDirectoryIdAndAssetNodeId("dir-1", "table:1")).thenReturn(Optional.empty());
        when(dataMapQueryService.findNode("table:1")).thenReturn(
            Optional.of(node("table:1", DataMapAssetTypes.TABLE, "订单表"))
        );
        when(mountRepository.findByDirectoryIdOrderBySortOrderAsc("dir-1")).thenReturn(List.of());
        when(mountRepository.save(any(AssetCatalogMount.class))).thenAnswer(invocation -> {
            AssetCatalogMount mount = invocation.getArgument(0);
            mount.setId("mount-2");
            return mount;
        });

        List<AssetCatalogMountDTO> result = mountService().mount(
            "dir-1",
            List.of(new AssetCatalogMountRequest(DataMapAssetTypes.TABLE, "table:1"))
        );

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getDisplayName()).isEqualTo("订单表");
        assertThat(result.get(0).getAssetRefId()).isEqualTo("1");
        verify(mountRepository).save(any(AssetCatalogMount.class));
    }

    @Test
    void saveAttributeUpsertsPresetAndCustomFields() {
        when(dataMapQueryService.findNode("table:1")).thenReturn(
            Optional.of(node("table:1", DataMapAssetTypes.TABLE, "订单表"))
        );
        when(attributeRepository.findFirstByAssetNodeId("table:1")).thenReturn(Optional.empty());
        when(attributeRepository.save(any(AssetCatalogAttribute.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(assetTagService.assignments("table:1")).thenReturn(List.of());

        AssetCatalogAttributeDTO dto = new AssetCatalogAttributeDTO();
        dto.setOwner("  alice  ");
        dto.setTags("[\"核心\",\"订单\"]");
        dto.setSecurityLevel("internal");
        dto.setLifecycleStatus("active");
        dto.setCustomAttributes("{\"dataDomain\":\"交易\"}");

        AssetCatalogAttributeDTO saved = attributeService().save("table:1", dto);

        assertThat(saved.getOwner()).isEqualTo("alice");
        assertThat(saved.getAssetType()).isEqualTo(DataMapAssetTypes.TABLE);
        assertThat(saved.getSecurityLevel()).isEqualTo("INTERNAL");
        assertThat(saved.getLifecycleStatus()).isEqualTo("ACTIVE");
        assertThat(saved.getTags()).isEqualTo("[\"核心\",\"订单\"]");
        assertThat(saved.getCustomAttributes()).isEqualTo("{\"dataDomain\":\"交易\"}");
        assertThat(saved.getUpdateBy()).isEqualTo("system");
    }

    @Test
    void saveAttributeRejectsInvalidJson() {
        when(dataMapQueryService.findNode("table:1")).thenReturn(
            Optional.of(node("table:1", DataMapAssetTypes.TABLE, "订单表"))
        );
        AssetCatalogAttributeDTO dto = new AssetCatalogAttributeDTO();
        dto.setTags("not-a-json-array");

        assertThatThrownBy(() -> attributeService().save("table:1", dto))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(error ->
                assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST)
            );
    }

    @Test
    void technicalRootContainsFixedModules() {
        List<AssetCatalogTreeNodeDTO> modules = technicalService().children("root", null, null);

        assertThat(modules)
            .extracting(AssetCatalogTreeNodeDTO::label)
            .containsExactly("数据源", "维度模型", "指标管理", "数据集", "数据服务", "分析看板");
        assertThat(modules).allMatch(AssetCatalogTreeNodeDTO::expandable);
    }

    @Test
    void technicalRemovedModulesAreNotExposed() {
        assertThat(technicalService().children("module:integration", null, null)).isEmpty();
        assertThat(technicalService().children("module:quality", null, null)).isEmpty();
        assertThat(technicalService().children("module:application", null, null)).isEmpty();
        assertThat(technicalService().children("category:integration:batch", null, null)).isEmpty();
        assertThat(technicalService().children("category:quality:quality", null, null)).isEmpty();
    }

    @Test
    void technicalDatasourceModuleGroupsByDatasourceType() {
        when(dataMapQueryService.listNodes(eq(Set.of(DataMapAssetTypes.DATASOURCE)), isNull(), anyInt(), eq(0))).thenReturn(
            List.of(
                node("source:1", DataMapAssetTypes.DATASOURCE, "MySQL 生产库", Map.of("type", "MySQL")),
                node("source:2", DataMapAssetTypes.DATASOURCE, "MySQL 报表库", Map.of("type", "MySQL")),
                node("source:3", DataMapAssetTypes.DATASOURCE, "PG 库", Map.of("type", "PostgreSQL"))
            )
        );

        List<AssetCatalogTreeNodeDTO> categories = technicalService().children("module:datasource", null, null);

        assertThat(categories)
            .extracting(AssetCatalogTreeNodeDTO::label)
            .containsExactly("MySQL", "PostgreSQL");
        assertThat(categories.get(0).count()).isEqualTo(2);
    }

    @Test
    void technicalModelModuleGroupsByModelType() {
        when(dataMapQueryService.listNodes(eq(Set.of(DataMapAssetTypes.DATA_MODEL)), isNull(), anyInt(), eq(0))).thenReturn(
            List.of(
                node("model:1", DataMapAssetTypes.DATA_MODEL, "订单明细", Map.of("modelType", "DWD")),
                node("model:2", DataMapAssetTypes.DATA_MODEL, "订单汇总", Map.of("modelType", "DWS")),
                node("model:3", DataMapAssetTypes.DATA_MODEL, "日期维度", Map.of("modelType", "DIMENSION")),
                node("model:4", DataMapAssetTypes.DATA_MODEL, "支付明细", Map.of("modelType", "DWD"))
            )
        );

        List<AssetCatalogTreeNodeDTO> categories = technicalService().children("module:model", null, null);

        assertThat(categories)
            .extracting(AssetCatalogTreeNodeDTO::label)
            .containsExactly("DWD 明细层", "DWS 汇总层", "维度表");
        assertThat(categories.get(0).count()).isEqualTo(2);
    }

    @Test
    void technicalMetricModuleGroupsByMetricType() {
        when(dataMapQueryService.listNodes(eq(Set.of(DataMapAssetTypes.METRIC)), isNull(), anyInt(), eq(0))).thenReturn(
            List.of(
                node("metric:1", DataMapAssetTypes.METRIC, "GMV", Map.of("metricType", "ATOMIC")),
                node("metric:2", DataMapAssetTypes.METRIC, "客单价", Map.of("metricType", "DERIVED"))
            )
        );

        List<AssetCatalogTreeNodeDTO> categories = technicalService().children("module:metric", null, null);

        assertThat(categories)
            .extracting(AssetCatalogTreeNodeDTO::label)
            .containsExactly("原子指标", "衍生原子指标");
    }

    @Test
    void technicalDatasetModuleGroupsByDatasetType() {
        when(dataMapQueryService.listNodes(eq(Set.of(DataMapAssetTypes.DATASET)), isNull(), anyInt(), eq(0))).thenReturn(
            List.of(
                node("dataset:1", DataMapAssetTypes.DATASET, "指标数据集", Map.of("datasetType", "METRIC")),
                node("dataset:2", DataMapAssetTypes.DATASET, "SQL 数据集", Map.of("datasetType", "SQL"))
            )
        );

        List<AssetCatalogTreeNodeDTO> categories = technicalService().children("module:dataset", null, null);

        assertThat(categories)
            .extracting(AssetCatalogTreeNodeDTO::label)
            .containsExactly("指标数据集", "SQL 数据集");
    }

    @Test
    void technicalApiModuleGroupsBySourceType() {
        when(dataMapQueryService.listNodes(eq(Set.of(DataMapAssetTypes.DATA_API)), isNull(), anyInt(), eq(0))).thenReturn(
            List.of(
                node("api:1", DataMapAssetTypes.DATA_API, "订单表 API", Map.of("sourceType", "TABLE")),
                node("api:2", DataMapAssetTypes.DATA_API, "SQL API", Map.of("sourceType", "SQL"))
            )
        );

        List<AssetCatalogTreeNodeDTO> categories = technicalService().children("module:api", null, null);

        assertThat(categories)
            .extracting(AssetCatalogTreeNodeDTO::label)
            .containsExactly("数据源的表", "自定义 SQL");
    }

    @Test
    void technicalDashboardModuleReturnsAssetsWithoutCategories() {
        when(dataMapQueryService.listNodes(eq(Set.of(DataMapAssetTypes.DASHBOARD)), isNull(), anyInt(), eq(0))).thenReturn(
            List.of(node("dashboard:1", DataMapAssetTypes.DASHBOARD, "销售看板"))
        );

        List<AssetCatalogTreeNodeDTO> assets = technicalService().children("module:dashboard", null, null);

        assertThat(assets).hasSize(1);
        assertThat(assets.get(0).nodeType()).isEqualTo("ASSET");
        assertThat(assets.get(0).assetType()).isEqualTo(DataMapAssetTypes.DASHBOARD);
    }

    @Test
    void technicalCategoryReturnsAssetsFilteredByMetadata() {
        when(dataMapQueryService.listNodes(anySet(), isNull(), anyInt(), eq(0))).thenReturn(
            List.of(
                node("metric:1", DataMapAssetTypes.METRIC, "GMV", Map.of("metricType", "ATOMIC")),
                node("metric:2", DataMapAssetTypes.METRIC, "客单价", Map.of("metricType", "DERIVED"))
            )
        );

        List<AssetCatalogTreeNodeDTO> assets = technicalService().children("category:metric:ATOMIC", null, null);

        assertThat(assets).hasSize(1);
        assertThat(assets.get(0).nodeType()).isEqualTo("ASSET");
        assertThat(assets.get(0).assetType()).isEqualTo(DataMapAssetTypes.METRIC);
        assertThat(assets.get(0).assetNodeId()).isEqualTo("metric:1");
    }

    private DataMapNodeDTO node(String id, String type, String name) {
        return node(id, type, name, Map.of());
    }

    private DataMapNodeDTO node(String id, String type, String name, Map<String, Object> meta) {
        return new DataMapNodeDTO(id, type, name, null, null, null, null, null, null, null, 0, null, null, 0, meta);
    }
}
