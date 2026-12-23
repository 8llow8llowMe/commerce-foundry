package com.commercefoundry.domainlayer.campaign.application.port.out.query;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaign;
import java.time.Instant;

/** 저장된 캠페인과 저장소가 채우는 시각 — 도메인은 생성 · 수정 시각을 들고 다니지 않는다 ({@code coding-conventions.md} §9-1). */
public record MarketingCampaignQueryResult(MarketingCampaign campaign, Instant createdAt, Instant updatedAt) {
}
