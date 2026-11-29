package com.commercefoundry.domainlayer.product.application.mapper;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuReorderSettingEntity;
import com.commercefoundry.domainlayer.product.domain.model.SkuReorderSetting;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface SkuReorderSettingMapper {

    SkuReorderSetting toDomain(SkuReorderSettingEntity entity);

    SkuReorderSettingEntity toEntity(SkuReorderSetting setting);
}
