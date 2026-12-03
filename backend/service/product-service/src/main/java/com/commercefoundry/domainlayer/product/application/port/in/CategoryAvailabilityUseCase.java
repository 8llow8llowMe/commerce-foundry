package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.CategoryAvailabilityResponse;
import java.util.List;

public interface CategoryAvailabilityUseCase {
    List<CategoryAvailabilityResponse> getAvailability(String market);
}
