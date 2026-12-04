package com.commercefoundry.domainlayer.storetheme.application.port.in;

import com.commercefoundry.domainlayer.storetheme.adapter.in.web.dto.response.StoreThemeWebResponse;

public interface StoreThemeWebUseCase {
    StoreThemeWebResponse.Published published();
}
