package com.commercefoundry.domainlayer.campaign.application.model;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignStatus;

/** 어드민 캠페인 목록의 상태 조건 ({@code @RequestParam}). 값은 {@link MarketingCampaignStatus} 와 같다 — 컨트롤러가 domain 타입을 쓰지 않는다 (H1). */
public enum MarketingCampaignStatusFilter {

    DRAFT,
    ACTIVE,
    PAUSED,
    ENDED;

    public MarketingCampaignStatus toStatus() {
        return MarketingCampaignStatus.valueOf(name());
    }
}
