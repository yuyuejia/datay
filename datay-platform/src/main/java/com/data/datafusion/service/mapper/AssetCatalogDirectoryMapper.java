package com.data.datafusion.service.mapper;

import com.data.datafusion.domain.AssetCatalogDirectory;
import com.data.datafusion.service.dto.AssetCatalogDirectoryDTO;
import org.mapstruct.Mapper;

/**
 * Mapper for the entity {@link AssetCatalogDirectory} and its DTO {@link AssetCatalogDirectoryDTO}.
 */
@Mapper(componentModel = "spring")
public interface AssetCatalogDirectoryMapper extends EntityMapper<AssetCatalogDirectoryDTO, AssetCatalogDirectory> {}
