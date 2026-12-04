package com.commercefoundry.domainlayer.storetheme.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.storetheme.adapter.in.admin.dto.response.StoreThemeAdminResponses;
import com.commercefoundry.domainlayer.storetheme.application.info.StoreThemeInfos;
import com.commercefoundry.persistence.dto.PageResponse;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

@Component
public class StoreThemeAdminPresenter {
    public StoreThemeAdminResponses.Detail detail(StoreThemeInfos.Detail info) {
        return new StoreThemeAdminResponses.Detail(info.version(), info.draft(), info.publishedRevision(), info.colorPresets(), info.fontPresets());
    }

    public PageResponse<StoreThemeAdminResponses.Publication> history(Page<StoreThemeInfos.Publication> history) {
        return PageResponse.of(history).map(info -> new StoreThemeAdminResponses.Publication(
            info.revision(), info.tokens(), Long.toString(info.publishedBy()), info.publishedAt()));
    }
}
