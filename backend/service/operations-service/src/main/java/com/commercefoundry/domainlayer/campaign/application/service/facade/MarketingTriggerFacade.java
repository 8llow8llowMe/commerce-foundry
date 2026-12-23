package com.commercefoundry.domainlayer.campaign.application.service.facade;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingTriggerCommand;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingTriggerUseCase;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingCampaignProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryJobProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryProcessor;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.global.properties.MarketingDeliveryProperties;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 마케팅 시나리오 트리거 → 발송 예약 (#230 PR-C1). 수신 동의 조회(auth Feign)는 DB 트랜잭션 밖에서 하고, 예약 행과 실행 작업(job, 예약 시각 = 실행 시각)은
 * 한 트랜잭션에 쓴다 — 하나만 남는 일이 없다. 실행 시각은 지금이고, 야간 창(설정값)에 걸리면 창이 끝나는 시각이다.
 *
 * <p>예약 시점의 동의는 대상을 거르는 데만 쓴다 — 실행 직전에 다시 확인한다({@link MarketingDeliveryJobProcessor}). 같은 시나리오 · 회원 · 대상은 한 건이고,
 * 같은 트리거가 동시에 와서 유니크 키에 걸리면 다시 읽어 이미 예약됨으로 답한다.
 *
 * <p>예약은 그 트랜잭션 안에서 읽은 진행 중 캠페인에 귀속한다. 진행 중 캠페인이 없으면 귀속 없이 똑같이 예약하고, 캠페인을 읽지 못하면 예약하지 않고 실패한다 —
 * 귀속 없는 예약으로 조용히 넘기지 않는다. 재전달은 이미 있는 예약을 그대로 두므로 첫 귀속이 남는다. 캠페인 상태는 예약과 발송을 막거나 켜지 않는다.
 *
 * <p>미확정 신상품({@code NEW_PRODUCT})과 쿠폰 전제 시나리오({@link MarketingScenario#requiresCouponIssuance()})는 동의 조회 전에 제외한다.
 */
@Service
@RequiredArgsConstructor
public class MarketingTriggerFacade implements MarketingTriggerUseCase {

    private final MarketingDeliveryProcessor marketingDeliveryProcessor;
    private final MarketingCampaignProcessor marketingCampaignProcessor;
    private final JobRegistrationProcessor jobRegistrationProcessor;
    private final PlatformTransactionManager transactionManager;
    private final MarketingDeliveryProperties properties;
    private final Clock clock;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Outcome receive(MarketingTriggerCommand command) {
        if (!properties.enabled()) {
            return Outcome.DISABLED;
        }
        if (command.scenario() == MarketingScenario.NEW_PRODUCT) {
            return Outcome.SKIPPED_UNCONFIRMED_ELIGIBILITY;
        }
        if (command.scenario().requiresCouponIssuance()) {
            // 쿠폰 발급 근거가 정해지기 전에는 동의 조회 · 예약 · 작업을 만들지 않는다
            return Outcome.SKIPPED_UNCONFIRMED_COUPON;
        }
        if (marketingDeliveryProcessor.findByKey(command).isPresent()) {
            return Outcome.ALREADY_SCHEDULED;
        }
        if (!marketingDeliveryProcessor.agreed(command.memberId())) {
            return Outcome.SKIPPED_NO_CONSENT;
        }
        Instant scheduledAt = properties.quietHours().nextAllowed(clock.instant());
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        try {
            transaction.executeWithoutResult(status -> {
                Long campaignId = marketingCampaignProcessor.findActiveId(command.scenario()).orElse(null);
                MarketingDelivery saved = marketingDeliveryProcessor.schedule(command, scheduledAt, campaignId);
                jobRegistrationProcessor.register(new JobRequest(MarketingDeliveryJobProcessor.TYPE, MarketingDeliveryJobProcessor.payloadOf(saved.id()),
                    MarketingDeliveryJobProcessor.dedupKeyOf(saved.id()), null, 0, saved.scheduledAt()));
            });
        } catch (DataIntegrityViolationException exception) {
            if (marketingDeliveryProcessor.findByKey(command).isPresent()) {
                return Outcome.ALREADY_SCHEDULED;
            }
            throw exception;
        }
        return Outcome.SCHEDULED;
    }
}
