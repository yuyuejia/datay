package com.data.datafusion.service.mapper;

import com.data.datafusion.domain.AssetCatalogAttribute;
import com.data.datafusion.service.dto.AssetCatalogAttributeDTO;
import org.mapstruct.Mapper;

/**
 * Mapper for the entity {@link AssetCatalogAttribute} and its DTO {@link AssetCatalogAttributeDTO}.
 */
@Mapper(componentModel = "spring")
public interface AssetCatalogAttributeMapper extends EntityMapper<AssetCatalogAttributeDTO, AssetCatalogAttribute> {}
