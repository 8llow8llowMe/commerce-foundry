package com.commercefoundry.domainlayer.campaign.application.command;

import com.commercefoundry.domainlayer.campaign.application.model.MarketingCampaignStatusFilter;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;

public final class MarketingCampaignCommands {
    private MarketingCampaignCommands() {
    }

    /** @param status 없으면 전체 */
    public record Search(MarketingCampaignStatusFilter status, int page, int size) {
    }

    public record Create(String name, MarketingScenario scenario, String messageSubject, String messageBody) {
    }

    public record Update(long campaignId, long expectedVersion, String name, String messageSubject, String messageBody) {
    }

    /** 활성화 · 일시중지 · 종료. 어떤 전이인지는 유스케이스가 나눈다 — 전이마다 감사 행위가 다르다. */
    public record ChangeStatus(long campaignId, long expectedVersion) {
    }
}
