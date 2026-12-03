package com.commercefoundry.domainlayer.customercareguide.application.info;

import com.commercefoundry.domainlayer.customercareguide.domain.model.CustomerCareGuide;
import java.time.Instant;

public final class CustomerCareGuideInfos {

    private CustomerCareGuideInfos() {}

    public record Detail(String locale, CustomerCareGuide guide) {}

    public record Published(String locale, String deliveryPeriodText, String exchangeReturnText, Instant publishedAt) {}
}
