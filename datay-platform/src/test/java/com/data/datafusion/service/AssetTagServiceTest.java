package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.AssetTag;
import com.data.datafusion.domain.AssetTagAssignment;
import com.data.datafusion.domain.AssetTagValue;
import com.data.datafusion.repository.AssetTagAssignmentRepository;
import com.data.datafusion.repository.AssetTagRepository;
import com.data.datafusion.repository.AssetTagValueRepository;
import com.data.datafusion.service.datamap.DataMapQueryService;
import com.data.datafusion.service.dto.AssetTagAssetPageDTO;
import com.data.datafusion.service.dto.AssetTagDTO;
import com.data.datafusion.service.dto.AssetTagSaveDTO;
import com.data.datafusion.service.dto.AssetTagValueBatchSaveDTO;
import com.data.datafusion.service.dto.AssetTagValueDTO;
import com.data.datafusion.service.dto.datamap.DataMapNodeDTO;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class AssetTagServiceTest {

    @Mock
    private AssetTagRepository tagRepository;

    @Mock
    private AssetTagValueRepository valueRepository;

    @Mock
    private AssetTagAssignmentRepository assignmentRepository;

    @Mock
    private DataMapQueryService dataMapQueryService;

    private AssetTagService service() {
        return new AssetTagService(tagRepository, valueRepository, assignmentRepository, dataMapQueryService);
    }

    @Test
    void createTagRejectsDuplicateKey() {
        AssetTag existing = tag("tag-1", "data_domain", "数据域");
        when(tagRepository.findByTagKeyIgnoreCase("data_domain")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service().createTag(new AssetTagSaveDTO("data_domain", "数据域", null, null)))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(error ->
                assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST)
            );
    }

    @Test
    void createTagNormalizesFieldsAndAssignsNextSortOrder() {
        when(tagRepository.findByTagKeyIgnoreCase("data_domain")).thenReturn(Optional.empty());
        when(tagRepository.findAllByOrderBySortOrderAscTagKeyAsc()).thenReturn(List.of());
        when(tagRepository.save(any(AssetTag.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AssetTagDTO saved = service().createTag(new AssetTagSaveDTO(" data_domain ", " 数据域 ", " 业务域 ", null));

        assertThat(saved.tagKey()).isEqualTo("data_domain");
        assertThat(saved.tagName()).isEqualTo("数据域");
        assertThat(saved.description()).isEqualTo("业务域");
        assertThat(saved.sortOrder()).isEqualTo(10);
        assertThat(saved.assetCount()).isZero();
        assertThat(saved.values()).isEmpty();
    }

    @Test
    void deleteTagIsBlockedWhenAssignedToAssets() {
        AssetTag tag = tag("tag-1", "data_domain", "数据域");
        when(tagRepository.findById("tag-1")).thenReturn(Optional.of(tag));
        when(assignmentRepository.countDistinctAssetsByTagId("tag-1")).thenReturn(3L);

        assertThatThrownBy(() -> service().deleteTag("tag-1"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("已关联 3 个资产");

        verify(tagRepository, never()).delete(any(AssetTag.class));
    }

    @Test
    void replaceAssetAssignmentsReplacesWithDistinctValues() {
        AssetTag tag = tag("tag-1", "data_domain", "数据域");
        AssetTagValue trade = value("value-1", "tag-1", "交易");
        AssetTagValue marketing = value("value-2", "tag-1", "营销");
        when(valueRepository.findAllById(any())).thenReturn(List.of(trade, marketing));
        when(tagRepository.findAllById(any())).thenReturn(List.of(tag));

        service().replaceAssetAssignments("table:1", "TABLE", List.of("value-1", "value-2", "value-1"));

        verify(assignmentRepository).deleteByAssetNodeId("table:1");
        ArgumentCaptor<List<AssetTagAssignment>> captor = ArgumentCaptor.forClass(List.class);
        verify(assignmentRepository).saveAll(captor.capture());
        assertThat(captor.getValue()).hasSize(2);
        assertThat(captor.getValue())
            .extracting(AssetTagAssignment::getTagValueId)
            .containsExactly("value-1", "value-2");
        assertThat(captor.getValue()).allMatch(assignment -> assignment.getAssetType().equals("TABLE"));
    }

    @Test
    void listAssetsByValueIncludesNodeAndTagValue() {
        AssetTag tag = tag("tag-1", "data_domain", "数据域");
        AssetTagValue trade = value("value-1", "tag-1", "交易");
        AssetTagAssignment assignment = assignment("table:1", "tag-1", "value-1");
        when(valueRepository.findById("value-1")).thenReturn(Optional.of(trade));
        when(tagRepository.findById("tag-1")).thenReturn(Optional.of(tag));
        when(assignmentRepository.findByTagValueIdOrderByAssetNodeIdAsc(eq("value-1"), any(PageRequest.class)))
            .thenReturn(new PageImpl<>(List.of(assignment), PageRequest.of(0, 10), 1));
        when(dataMapQueryService.findNodes(anyList()))
            .thenReturn(
                List.of(
                    new DataMapNodeDTO(
                        "table:1",
                        "TABLE",
                        "订单表",
                        null,
                        null,
                        "main.订单表",
                        "ds-1",
                        "入门数仓",
                        "main",
                        "订单表",
                        0,
                        null,
                        null,
                        0,
                        Map.of()
                    )
                )
            );

        AssetTagAssetPageDTO page = service().listAssets(null, "value-1", 0, 10);

        assertThat(page.totalElements()).isEqualTo(1);
        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).name()).isEqualTo("订单表");
        assertThat(page.content().get(0).tagValues()).containsExactly("交易");
    }

    @Test
    void createValuesDeduplicatesAndAssignsSortOrders() {
        AssetTag tag = tag("tag-1", "data_domain", "数据域");
        when(tagRepository.findById("tag-1")).thenReturn(Optional.of(tag));
        when(valueRepository.findByTagIdOrderBySortOrderAscTagValueAsc("tag-1")).thenReturn(List.of());
        when(valueRepository.saveAll(any())).thenAnswer(invocation -> invocation.getArgument(0));

        List<AssetTagValueDTO> created = service()
            .createValues(
                "tag-1",
                new AssetTagValueBatchSaveDTO(List.of(" 交易 ", "营销", "交易", "  "), "批量描述")
            );

        assertThat(created).extracting(AssetTagValueDTO::tagValue).containsExactly("交易", "营销");
        assertThat(created).extracting(AssetTagValueDTO::sortOrder).containsExactly(10, 20);
        assertThat(created).allMatch(value -> "批量描述".equals(value.description()));
    }

    @Test
    void createValuesRejectsExistingValues() {
        AssetTag tag = tag("tag-1", "data_domain", "数据域");
        AssetTagValue existing = value("value-1", "tag-1", "交易");
        when(tagRepository.findById("tag-1")).thenReturn(Optional.of(tag));
        when(valueRepository.findByTagIdOrderBySortOrderAscTagValueAsc("tag-1")).thenReturn(List.of(existing));

        assertThatThrownBy(() ->
                service().createValues("tag-1", new AssetTagValueBatchSaveDTO(List.of("交易", "营销"), null))
            )
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("标签值已存在");
    }

    private AssetTag tag(String id, String tagKey, String tagName) {
        AssetTag tag = new AssetTag();
        tag.setId(id);
        tag.setTagKey(tagKey);
        tag.setTagName(tagName);
        return tag;
    }

    private AssetTagValue value(String id, String tagId, String tagValue) {
        AssetTagValue value = new AssetTagValue();
        value.setId(id);
        value.setTagId(tagId);
        value.setTagValue(tagValue);
        return value;
    }

    private AssetTagAssignment assignment(String assetNodeId, String tagId, String tagValueId) {
        AssetTagAssignment assignment = new AssetTagAssignment();
        assignment.setAssetNodeId(assetNodeId);
        assignment.setAssetType("TABLE");
        assignment.setTagId(tagId);
        assignment.setTagValueId(tagValueId);
        assignment.setCreateTime(ZonedDateTime.now());
        return assignment;
    }
}
