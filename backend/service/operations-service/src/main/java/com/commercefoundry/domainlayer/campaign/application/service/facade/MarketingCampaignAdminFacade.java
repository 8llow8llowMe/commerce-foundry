package com.commercefoundry.domainlayer.campaign.application.service.facade;

import com.commercefoundry.domainlayer.campaign.adapter.in.admin.dto.response.MarketingCampaignAdminResponses;
import com.commercefoundry.domainlayer.campaign.adapter.in.admin.presenter.MarketingCampaignAdminPresenter;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingCampaignCommands;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingCampaignInfo;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingCampaignAdminUseCase;
import com.commercefoundry.domainlayer.campaign.application.service.processor.CampaignAdminAuditProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingCampaignProcessor;
import com.commercefoundry.global.properties.MarketingDeliveryProperties;
import com.commercefoundry.persistence.dto.PageResponse;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 어드민 캠페인 관리 (#230). 쓰기 트랜잭션은 Processor 에 두고 여기에는 걸지 않는다 — 커밋이나 롤백이 확정된 뒤 감사 한 줄을 남기려고 좁혔다
 * ({@code architecture-guide.md} §3 Facade). 발송 기능 설정은 읽어서 보여 주기만 한다.
 */
@Service
@RequiredArgsConstructor
public class MarketingCampaignAdminFacade implements MarketingCampaignAdminUseCase {

    private final MarketingCampaignProcessor marketingCampaignProcessor;
    private final MarketingCampaignAdminPresenter presenter;
    private final CampaignAdminAuditProcessor auditProcessor;
    private final MarketingDeliveryProperties marketingDeliveryProperties;

    @Override
    public PageResponse<MarketingCampaignAdminResponses.Summary> search(MarketingCampaignCommands.Search command) {
        return presenter.toPage(marketingCampaignProcessor.search(command));
    }

    @Override
    public MarketingCampaignAdminResponses.Detail detail(long campaignId) {
        return toDetail(marketingCampaignProcessor.get(campaignId));
    }

    @Override
    public MarketingCampaignAdminResponses.Detail create(long actorMemberId, MarketingCampaignCommands.Create command) {
        MarketingCampaignInfo created;
        MarketingCampaignAdminResponses.Detail response;
        try {
            created = marketingCampaignProcessor.create(command);
            response = toDetail(created);
        } catch (RuntimeException exception) {
            auditProcessor.campaignCreated(actorMemberId, null, false);
            throw exception;
        }
        auditProcessor.campaignCreated(actorMemberId, created.campaign().id(), true);
        return response;
    }

    @Override
    public MarketingCampaignAdminResponses.Detail update(long actorMemberId, MarketingCampaignCommands.Update command) {
        return audited(() -> marketingCampaignProcessor.update(command),
            succeeded -> auditProcessor.campaignUpdated(actorMemberId, command.campaignId(), succeeded));
    }

    @Override
    public MarketingCampaignAdminResponses.Detail activate(long actorMemberId, MarketingCampaignCommands.ChangeStatus command) {
        return audited(() -> marketingCampaignProcessor.activate(command),
            succeeded -> auditProcessor.campaignActivated(actorMemberId, command.campaignId(), succeeded));
    }

    @Override
    public MarketingCampaignAdminResponses.Detail pause(long actorMemberId, MarketingCampaignCommands.ChangeStatus command) {
        return audited(() -> marketingCampaignProcessor.pause(command),
            succeeded -> auditProcessor.campaignPaused(actorMemberId, command.campaignId(), succeeded));
    }

    @Override
    public MarketingCampaignAdminResponses.Detail end(long actorMemberId, MarketingCampaignCommands.ChangeStatus command) {
        return audited(() -> marketingCampaignProcessor.end(command),
            succeeded -> auditProcessor.campaignEnded(actorMemberId, command.campaignId(), succeeded));
    }

    private MarketingCampaignAdminResponses.Detail audited(Supplier<MarketingCampaignInfo> change, AuditLine audit) {
        MarketingCampaignAdminResponses.Detail response;
        try {
            response = toDetail(change.get());
        } catch (RuntimeException exception) {
            audit.write(false);
            throw exception;
        }
        audit.write(true);
        return response;
    }

    private MarketingCampaignAdminResponses.Detail toDetail(MarketingCampaignInfo campaign) {
        return presenter.toDetail(campaign, marketingDeliveryProperties.enabled());
    }

    @FunctionalInterface
    private interface AuditLine {
        void write(boolean succeeded);
    }
}
