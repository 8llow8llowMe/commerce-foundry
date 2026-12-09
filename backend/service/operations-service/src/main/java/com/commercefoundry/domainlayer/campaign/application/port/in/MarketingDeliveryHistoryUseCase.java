package com.commercefoundry.domainlayer.campaign.application.port.in;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryWithExecution;

/** Operations 프로세스 안의 campaign 조회 계약이다. */
public interface MarketingDeliveryHistoryUseCase {

    MarketingDeliveryHistoryPage read(MarketingDeliveryHistoryQuery query);

    MarketingDeliveryHistoryWithExecution readWithExecution(MarketingDeliveryHistoryQuery query);
}
