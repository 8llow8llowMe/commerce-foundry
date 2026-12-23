package com.commercefoundry.domainlayer.campaign.application.service.processor;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingCampaignCommands;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingCampaignInfo;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingCampaignRepositoryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.MarketingCampaignQueryResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaign;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignRuleException;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.Optional;
import java.util.function.UnaryOperator;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 캠페인 조회 · 저장 · 상태 전이 (#230). 읽기와 버전 비교 · 저장이 한 트랜잭션이고, 끝나면 결과가 확정된다 — 감사는 그 뒤 Facade 가 남긴다. */
@Component
@RequiredArgsConstructor
public class MarketingCampaignProcessor {

    private final MarketingCampaignRepositoryPort marketingCampaignRepositoryPort;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    @Transactional(readOnly = true)
    public Page<MarketingCampaignInfo> search(MarketingCampaignCommands.Search command) {
        return marketingCampaignRepositoryPort.findPage(command.status() == null ? null : command.status().toStatus(), command.page(), command.size())
            .map(MarketingCampaignProcessor::toInfo);
    }

    @Transactional(readOnly = true)
    public MarketingCampaignInfo get(long campaignId) {
        return toInfo(find(campaignId));
    }

    /**
     * 발송 예약을 귀속할, 이 시나리오에서 지금 진행 중인 캠페인. 예약과 같은 트랜잭션에서만 부른다({@code MarketingTriggerFacade}) —
     * 조회가 실패하면 예약도 함께 롤백된다. 비어 있어도 예약은 그대로 만든다. 캠페인 상태는 발송을 켜거나 끄지 않는다.
     */
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public Optional<Long> findActiveId(MarketingScenario scenario) {
        return marketingCampaignRepositoryPort.findActiveId(scenario);
    }

    @Transactional
    public MarketingCampaignInfo create(MarketingCampaignCommands.Create command) {
        return toInfo(marketingCampaignRepositoryPort.insert(MarketingCampaign.draft(
            snowflakeIdGenerator.generateId(), command.name(), command.scenario(), command.messageSubject(), command.messageBody())));
    }

    @Transactional
    public MarketingCampaignInfo update(MarketingCampaignCommands.Update command) {
        return change(command.campaignId(), campaign -> campaign.edit(command.expectedVersion(), command.name(), command.messageSubject(), command.messageBody()));
    }

    @Transactional
    public MarketingCampaignInfo activate(MarketingCampaignCommands.ChangeStatus command) {
        return change(command.campaignId(), campaign -> campaign.activate(command.expectedVersion()));
    }

    @Transactional
    public MarketingCampaignInfo pause(MarketingCampaignCommands.ChangeStatus command) {
        return change(command.campaignId(), campaign -> campaign.pause(command.expectedVersion()));
    }

    @Transactional
    public MarketingCampaignInfo end(MarketingCampaignCommands.ChangeStatus command) {
        return change(command.campaignId(), campaign -> campaign.end(command.expectedVersion()));
    }

    private MarketingCampaignInfo change(long campaignId, UnaryOperator<MarketingCampaign> rule) {
        MarketingCampaignQueryResult found = find(campaignId);
        MarketingCampaign next = apply(rule, found.campaign());
        if (next == found.campaign()) {
            return toInfo(found);
        }
        // 먼저 물어 흔한 경우를 거절한다. 조회와 저장 사이에 끼어든 활성화는 유니크 키 위반으로 같은 오류가 된다
        if (next.status() == MarketingCampaignStatus.ACTIVE && marketingCampaignRepositoryPort.existsOtherActive(next.scenario(), campaignId)) {
            throw new CampaignException(CampaignErrorCode.CAMPAIGN_SCENARIO_ALREADY_ACTIVE);
        }
        return toInfo(marketingCampaignRepositoryPort.update(next));
    }

    private MarketingCampaignQueryResult find(long campaignId) {
        return marketingCampaignRepositoryPort.findById(campaignId).orElseThrow(() -> new CampaignException(CampaignErrorCode.CAMPAIGN_NOT_FOUND));
    }

    private static MarketingCampaign apply(UnaryOperator<MarketingCampaign> rule, MarketingCampaign campaign) {
        try {
            return rule.apply(campaign);
        } catch (MarketingCampaignRuleException exception) {
            throw new CampaignException(switch (exception.reason()) {
                case VERSION_CONFLICT -> CampaignErrorCode.CAMPAIGN_VERSION_CONFLICT;
                case STATUS_NOT_ALLOWED -> CampaignErrorCode.CAMPAIGN_STATUS_NOT_ALLOWED;
                case SCENARIO_NOT_RESERVABLE -> CampaignErrorCode.CAMPAIGN_SCENARIO_NOT_RESERVABLE;
            }, exception);
        }
    }

    private static MarketingCampaignInfo toInfo(MarketingCampaignQueryResult result) {
        return new MarketingCampaignInfo(result.campaign(), result.createdAt(), result.updatedAt());
    }
}
