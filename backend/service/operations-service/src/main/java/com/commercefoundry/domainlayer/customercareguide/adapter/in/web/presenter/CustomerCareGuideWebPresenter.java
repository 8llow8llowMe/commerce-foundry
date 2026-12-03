package com.commercefoundry.domainlayer.customercareguide.adapter.in.web.presenter;

import com.commercefoundry.domainlayer.customercareguide.adapter.in.web.dto.response.CustomerCareGuideWebResponse;
import com.commercefoundry.domainlayer.customercareguide.application.info.CustomerCareGuideInfos;
import org.springframework.stereotype.Component;

@Component
public class CustomerCareGuideWebPresenter {

    public CustomerCareGuideWebResponse published(CustomerCareGuideInfos.Published published) {
        return new CustomerCareGuideWebResponse(
            published.locale(), published.deliveryPeriodText(), published.exchangeReturnText(), published.publishedAt());
    }
}
