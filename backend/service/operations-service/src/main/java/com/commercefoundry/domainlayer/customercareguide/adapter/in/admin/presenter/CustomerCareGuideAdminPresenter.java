package com.commercefoundry.domainlayer.customercareguide.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.customercareguide.adapter.in.admin.dto.response.CustomerCareGuideAdminResponse;
import com.commercefoundry.domainlayer.customercareguide.application.info.CustomerCareGuideInfos;
import org.springframework.stereotype.Component;

@Component
public class CustomerCareGuideAdminPresenter {

    public CustomerCareGuideAdminResponse detail(CustomerCareGuideInfos.Detail detail) {
        var guide = detail.guide();
        if (guide == null) {
            return new CustomerCareGuideAdminResponse(detail.locale(), null, null, null);
        }

        var draft = new CustomerCareGuideAdminResponse.Draft(guide.draft().deliveryPeriodText(), guide.draft().exchangeReturnText());
        var publication = guide.publication();
        var published = publication == null ? null : new CustomerCareGuideAdminResponse.Published(
            publication.texts().deliveryPeriodText(), publication.texts().exchangeReturnText(), publication.publishedAt());
        return new CustomerCareGuideAdminResponse(detail.locale(), guide.version(), draft, published);
    }
}
