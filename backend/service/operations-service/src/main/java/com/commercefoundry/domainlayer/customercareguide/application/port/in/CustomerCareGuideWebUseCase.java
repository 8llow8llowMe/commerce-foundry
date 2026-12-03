package com.commercefoundry.domainlayer.customercareguide.application.port.in;

import com.commercefoundry.domainlayer.customercareguide.adapter.in.web.dto.response.CustomerCareGuideWebResponse;

public interface CustomerCareGuideWebUseCase {

    CustomerCareGuideWebResponse published(String locale);
}
