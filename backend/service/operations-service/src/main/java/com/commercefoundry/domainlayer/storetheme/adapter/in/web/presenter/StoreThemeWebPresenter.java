package com.commercefoundry.domainlayer.storetheme.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.storetheme.adapter.in.web.dto.response.StoreThemeWebResponse;
import com.commercefoundry.domainlayer.storetheme.application.info.StoreThemeInfos;
import org.springframework.stereotype.Component;

@Component
public class StoreThemeWebPresenter {
    public StoreThemeWebResponse.Published published(StoreThemeInfos.Published info) {
        String revision = info.revision() == null ? "none" : info.revision().toString();
        return new StoreThemeWebResponse.Published("W/\"store-theme-" + revision + "\"", new StoreThemeWebResponse(info.tokens()));
    }
}
