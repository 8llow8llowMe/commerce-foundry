package com.commercefoundry.domainlayer.product.application.mapper;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.RestockAlertSubscriptionEntity;
import com.commercefoundry.domainlayer.product.domain.model.RestockAlertSubscription;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface RestockAlertSubscriptionMapper {

    RestockAlertSubscription toDomain(RestockAlertSubscriptionEntity entity);

    RestockAlertSubscriptionEntity toEntity(RestockAlertSubscription subscription);
}
