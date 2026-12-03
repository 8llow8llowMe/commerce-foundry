package com.commercefoundry.domainlayer.product.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.CategoryAvailabilityResponse;
import com.commercefoundry.domainlayer.product.application.info.CategoryAvailabilityInfo;
import org.springframework.stereotype.Component;

@Component
public class CategoryAvailabilityPresenter {

    public CategoryAvailabilityResponse toResponse(CategoryAvailabilityInfo availability) {
        return new CategoryAvailabilityResponse(Long.toString(availability.categoryId()), availability.hasSellableProducts());
    }
}
