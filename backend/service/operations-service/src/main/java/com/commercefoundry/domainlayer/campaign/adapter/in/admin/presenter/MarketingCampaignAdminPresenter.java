package com.commercefoundry.domainlayer.campaign.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.campaign.adapter.in.admin.dto.response.MarketingCampaignAdminResponses;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingCampaignInfo;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaign;
import com.commercefoundry.persistence.dto.PageResponse;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

@Component
public class MarketingCampaignAdminPresenter {

    /** 페이지 정보(전체 건수 포함)는 그대로 두고 항목만 바꾼다. */
    public PageResponse<MarketingCampaignAdminResponses.Summary> toPage(Page<MarketingCampaignInfo> campaigns) {
        return PageResponse.of(campaigns).map(this::toSummary);
    }

    public MarketingCampaignAdminResponses.Detail toDetail(MarketingCampaignInfo info, boolean deliveryEnabled) {
        MarketingCampaign campaign = info.campaign();
        return new MarketingCampaignAdminResponses.Detail(
            String.valueOf(campaign.id()), campaign.name(), campaign.scenario().toMetadata(), campaign.status().toMetadata(),
            campaign.messageSubject(), campaign.messageBody(), campaign.version(),
            campaign.editable(), campaign.activatable(), deliveryEnabled, info.createdAt(), info.updatedAt()
        );
    }

    /** 자동 작업 상태와 받는 사람은 {@code page} 에도 없다. */
    public MarketingCampaignAdminResponses.DeliveryPage toDeliveryPage(MarketingDeliveryHistoryPage page, String nextCursor) {
        return new MarketingCampaignAdminResponses.DeliveryPage(page.items().stream().map(this::toDelivery).toList(), nextCursor != null, nextCursor);
    }

    private MarketingCampaignAdminResponses.Delivery toDelivery(MarketingDeliveryHistoryPage.Item item) {
        return new MarketingCampaignAdminResponses.Delivery(
            String.valueOf(item.deliveryId()), item.scenario().toMetadata(), item.status().toMetadata(), item.createdAt(), item.scheduledAt(), item.finishedAt()
        );
    }

    private MarketingCampaignAdminResponses.Summary toSummary(MarketingCampaignInfo info) {
        MarketingCampaign campaign = info.campaign();
        return new MarketingCampaignAdminResponses.Summary(
            String.valueOf(campaign.id()), campaign.name(), campaign.scenario().toMetadata(), campaign.status().toMetadata(), info.createdAt(), info.updatedAt()
        );
    }
}
