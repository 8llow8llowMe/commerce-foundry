package com.commercefoundry.domainlayer.campaign.application.info;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaign;
import java.time.Instant;

public record MarketingCampaignInfo(MarketingCampaign campaign, Instant createdAt, Instant updatedAt) {
}
