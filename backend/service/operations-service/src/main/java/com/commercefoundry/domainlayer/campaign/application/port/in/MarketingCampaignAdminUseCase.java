package com.commercefoundry.domainlayer.campaign.application.port.in;

import com.commercefoundry.domainlayer.campaign.adapter.in.admin.dto.response.MarketingCampaignAdminResponses;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingCampaignCommands;
import com.commercefoundry.persistence.dto.PageResponse;

/** 어드민 캠페인 관리 (#230). 캠페인 상태는 발송을 켜거나 끄지 않는다. */
public interface MarketingCampaignAdminUseCase {

    PageResponse<MarketingCampaignAdminResponses.Summary> search(MarketingCampaignCommands.Search command);

    MarketingCampaignAdminResponses.Detail detail(long campaignId);

    MarketingCampaignAdminResponses.Detail create(long actorMemberId, MarketingCampaignCommands.Create command);

    MarketingCampaignAdminResponses.Detail update(long actorMemberId, MarketingCampaignCommands.Update command);

    MarketingCampaignAdminResponses.Detail activate(long actorMemberId, MarketingCampaignCommands.ChangeStatus command);

    MarketingCampaignAdminResponses.Detail pause(long actorMemberId, MarketingCampaignCommands.ChangeStatus command);

    MarketingCampaignAdminResponses.Detail end(long actorMemberId, MarketingCampaignCommands.ChangeStatus command);
}
