package com.commercefoundry.domainlayer.campaign.application.port.out;

import com.commercefoundry.domainlayer.campaign.application.port.out.query.MarketingCampaignQueryResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaign;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import java.util.Optional;
import org.springframework.data.domain.Page;

public interface MarketingCampaignRepositoryPort {

    /** 아이디 내림차순(최신 등록순). {@code status} 가 null 이면 전체다. */
    Page<MarketingCampaignQueryResult> findPage(MarketingCampaignStatus status, int page, int size);

    Optional<MarketingCampaignQueryResult> findById(long campaignId);

    /** 이 시나리오에 진행 중(ACTIVE)인 다른 캠페인이 있는가. 자기 자신은 빼고 본다 — 같은 캠페인을 겹쳐 활성화한 것은 버전 충돌이다. */
    boolean existsOtherActive(MarketingScenario scenario, long campaignId);

    /** 이 시나리오에서 진행 중(ACTIVE)인 캠페인 아이디. 시나리오당 하나뿐이고, 없으면 비어 있다. */
    Optional<Long> findActiveId(MarketingScenario scenario);

    MarketingCampaignQueryResult insert(MarketingCampaign campaign);

    /**
     * 읽은 버전 그대로일 때만 저장하고 바로 내보낸다.
     *
     * @throws com.commercefoundry.domainlayer.campaign.application.exception.CampaignException
     *     {@code CAMPAIGN_004} 다른 요청이 먼저 바꿨다, {@code CAMPAIGN_007} 같은 시나리오의 다른 캠페인이 먼저 진행 중이 됐다
     */
    MarketingCampaignQueryResult update(MarketingCampaign campaign);
}
