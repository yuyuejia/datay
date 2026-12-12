package com.data.datafusion.service.mapper;

import com.data.datafusion.domain.DataQualityReport;
import com.data.datafusion.service.dto.DataQualityReportDTO;
import org.mapstruct.BeanMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;
import org.mapstruct.NullValuePropertyMappingStrategy;

@Mapper(componentModel = "spring")
public interface DataQualityReportMapper extends EntityMapper<DataQualityReportDTO, DataQualityReport> {
    @Override
    @Mapping(target = "taskIds", ignore = true)
    @Mapping(target = "contentConfig", ignore = true)
    @Mapping(target = "taskCount", ignore = true)
    @Mapping(target = "lastGeneratedTime", ignore = true)
    @Mapping(target = "lastOverallStatus", ignore = true)
    @Mapping(target = "lastInstance", ignore = true)
    DataQualityReportDTO toDto(DataQualityReport entity);

    @Override
    @Mapping(target = "taskIds", ignore = true)
    @Mapping(target = "contentConfig", ignore = true)
    DataQualityReport toEntity(DataQualityReportDTO dto);

    @Override
    @BeanMapping(nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE)
    @Mapping(target = "taskIds", ignore = true)
    @Mapping(target = "contentConfig", ignore = true)
    void partialUpdate(@MappingTarget DataQualityReport entity, DataQualityReportDTO dto);
}
