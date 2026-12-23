package com.commercefoundry.domainlayer.campaign.application.service.facade;

import com.commercefoundry.domainlayer.campaign.adapter.in.admin.dto.response.MarketingCampaignAdminResponses;
import com.commercefoundry.domainlayer.campaign.adapter.in.admin.presenter.MarketingCampaignAdminPresenter;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingCampaignCommands;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignErrorCode;
import com.commercefoundry.domainlayer.campaign.application.exception.CampaignException;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingCampaignInfo;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage;
import com.commercefoundry.domainlayer.campaign.application.model.CampaignDeliveryCursor;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingCampaignAdminUseCase;
import com.commercefoundry.domainlayer.campaign.application.service.processor.CampaignAdminAuditProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingCampaignProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryHistoryProcessor;
import com.commercefoundry.global.properties.MarketingDeliveryProperties;
import com.commercefoundry.persistence.dto.PageResponse;
import java.time.Instant;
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

    /** 이력 조회 기간의 양 끝. PostgreSQL 에 담기지 않는 시각이 저장소까지 내려가 500 이 되지 않게 한다. */
    private static final Instant MIN_DELIVERY_AT = Instant.EPOCH;
    private static final Instant MAX_DELIVERY_AT = Instant.parse("9999-12-31T23:59:59.999999Z");

    private final MarketingCampaignProcessor marketingCampaignProcessor;
    private final MarketingDeliveryHistoryProcessor marketingDeliveryHistoryProcessor;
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

    /** 읽기라 감사하지 않는다 — 응답에 회원 식별자가 없다. */
    @Override
    public MarketingCampaignAdminResponses.DeliveryPage deliveries(MarketingCampaignCommands.SearchDeliveries command) {
        long campaignId = command.campaignId();
        MarketingDeliveryHistoryQuery query = toHistoryQuery(command);
        marketingCampaignProcessor.get(campaignId);
        MarketingDeliveryHistoryPage page = marketingDeliveryHistoryProcessor.readOfCampaign(campaignId, query);
        return presenter.toDeliveryPage(page, page.next() == null ? null : CampaignDeliveryCursor.encode(campaignId, query, page.next()));
    }

    @Override
    public MarketingCampaignAdminResponses.Detail create(long actorMemberId, MarketingCampaignCommands.Create command) {
        MarketingCampaignInfo created;
        try {
            created = marketingCampaignProcessor.create(command);
        } catch (RuntimeException exception) {
            auditProcessor.campaignCreated(actorMemberId, null, false);
            throw exception;
        }
        auditProcessor.campaignCreated(actorMemberId, created.campaign().id(), true);
        return toDetail(created);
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

    private static MarketingDeliveryHistoryQuery toHistoryQuery(MarketingCampaignCommands.SearchDeliveries command) {
        if (!MarketingDeliveryHistoryQuery.acceptsPeriod(command.createdFrom(), command.createdTo())
            || command.createdFrom().isBefore(MIN_DELIVERY_AT) || command.createdTo().isAfter(MAX_DELIVERY_AT)) {
            throw new CampaignException(CampaignErrorCode.DELIVERY_PERIOD_INVALID);
        }
        var firstPage = new MarketingDeliveryHistoryQuery(
            command.createdFrom(), command.createdTo(), command.status() == null ? null : command.status().toStatus(), null, command.size());
        return command.cursor() == null ? firstPage : CampaignDeliveryCursor.resume(command.cursor(), command.campaignId(), firstPage);
    }

    private MarketingCampaignAdminResponses.Detail audited(Supplier<MarketingCampaignInfo> change, AuditLine audit) {
        MarketingCampaignInfo changed;
        try {
            changed = change.get();
        } catch (RuntimeException exception) {
            audit.write(false);
            throw exception;
        }
        audit.write(true);
        return toDetail(changed);
    }

    private MarketingCampaignAdminResponses.Detail toDetail(MarketingCampaignInfo campaign) {
        return presenter.toDetail(campaign, marketingDeliveryProperties.enabled());
    }

    @FunctionalInterface
    private interface AuditLine {
        void write(boolean succeeded);
    }
}
