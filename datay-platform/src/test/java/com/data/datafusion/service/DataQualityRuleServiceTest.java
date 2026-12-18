package com.data.datafusion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.DataQualityRule;
import com.data.datafusion.repository.DataQualityRuleRepository;
import com.data.datafusion.service.dto.DataQualityRuleDTO;
import com.data.datafusion.service.mapper.DataQualityRuleMapper;
import java.lang.reflect.Field;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class DataQualityRuleServiceTest {

    @Test
    void shouldPublishRuleUpdatedEventAfterRuleUpdate() throws Exception {
        DataQualityRuleRepository repository = mock(DataQualityRuleRepository.class);
        DataQualityRuleMapper mapper = mock(DataQualityRuleMapper.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        DataQualityRuleService service = new DataQualityRuleService(repository, mapper);
        Field field = DataQualityRuleService.class.getDeclaredField("eventPublisher");
        field.setAccessible(true);
        field.set(service, publisher);

        DataQualityRule existing = new DataQualityRule();
        existing.setId("rule-custom");
        existing.setRuleType("CUSTOM_SQL");
        existing.setCreateTime(java.time.ZonedDateTime.now());
        DataQualityRule updated = new DataQualityRule();
        updated.setId("rule-custom");
        updated.setRuleType("CUSTOM_SQL");
        updated.setRuleCode("DQ_CUSTOM_SQL_TEST");
        updated.setRuleName("订单自定义 SQL");
        updated.setRuleLevel("TABLE");
        updated.setDimension("CONSISTENCY");
        updated.setSeverity("ERROR");
        updated.setEnabled(true);
        updated.setDefaultConfig("{\"sql\":\"SELECT COUNT(*) AS invalid_rows FROM orders\"}");
        DataQualityRuleDTO dto = new DataQualityRuleDTO();
        dto.setId("rule-custom");
        dto.setRuleName("订单自定义 SQL");
        dto.setRuleCode("DQ_CUSTOM_SQL_TEST");
        dto.setRuleType("CUSTOM_SQL");
        dto.setDimension("CONSISTENCY");
        dto.setSeverity("ERROR");
        dto.setDefaultConfig("{\"sql\":\"SELECT COUNT(*) AS invalid_rows FROM orders\"}");

        when(repository.findById("rule-custom")).thenReturn(Optional.of(existing));
        when(repository.findByRuleCode("DQ_CUSTOM_SQL_TEST")).thenReturn(Optional.empty());
        when(mapper.toEntity(any(DataQualityRuleDTO.class))).thenReturn(updated);
        when(repository.save(any(DataQualityRule.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(mapper.toDto(any(DataQualityRule.class))).thenReturn(dto);

        service.update(dto);

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue()).isInstanceOf(DataQualityRuleUpdatedEvent.class);
        assertThat(((DataQualityRuleUpdatedEvent) eventCaptor.getValue()).ruleId()).isEqualTo("rule-custom");
    }
}
