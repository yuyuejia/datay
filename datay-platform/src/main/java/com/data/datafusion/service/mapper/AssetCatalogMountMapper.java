package com.data.datafusion.service.mapper;

import com.data.datafusion.domain.AssetCatalogMount;
import com.data.datafusion.service.dto.AssetCatalogMountDTO;
import org.mapstruct.Mapper;

/**
 * Mapper for the entity {@link AssetCatalogMount} and its DTO {@link AssetCatalogMountDTO}.
 */
@Mapper(componentModel = "spring")
public interface AssetCatalogMountMapper extends EntityMapper<AssetCatalogMountDTO, AssetCatalogMount> {}
