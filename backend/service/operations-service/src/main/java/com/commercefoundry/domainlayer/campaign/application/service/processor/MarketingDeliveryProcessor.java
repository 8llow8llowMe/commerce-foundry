package com.commercefoundry.domainlayer.campaign.application.service.processor;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingTriggerCommand;
import com.commercefoundry.domainlayer.campaign.application.port.out.CampaignConsentQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.CartAbandonmentEligibilityQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryRepositoryPort;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.QuietHours;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.global.properties.MarketingDeliveryProperties.FrequencyCap;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 마케팅 발송 예약 저장 · 상태 전이 (#230 PR-C1). 새 예약은 실행 작업 등록과 같은 트랜잭션이어야 해서({@code MarketingTriggerFacade}) 그 트랜잭션 안에서만 부른다.
 */
@Component
@RequiredArgsConstructor
public class MarketingDeliveryProcessor {

    static final String QUIET_HOURS = "MARKETING_DELIVERY_QUIET_HOURS";
    static final String FREQUENCY_CAPPED = "MARKETING_DELIVERY_FREQUENCY_CAPPED";

    private final MarketingDeliveryRepositoryPort marketingDeliveryRepositoryPort;
    private final CampaignConsentQueryPort campaignConsentQueryPort;
    private final CartAbandonmentEligibilityQueryPort cartAbandonmentEligibilityQueryPort;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    /**
     * 지금 수신 동의가 있는가 — auth 최신 동의 조회(Feign). DB 트랜잭션 밖에서 부른다. 응답에 없으면 동의 없음이다.
     *
     * @throws com.commercefoundry.domainlayer.campaign.application.exception.CampaignException {@code CAMPAIGN_001} 확인하지 못했다
     */
    public boolean agreed(long memberId) {
        return campaignConsentQueryPort.findConsents(List.of(memberId)).agreedMemberIds().contains(memberId);
    }

    /**
     * 장바구니 이탈 예약의 회차가 지금도 유효한가 — order-service 회차 판정 조회(Feign). DB 트랜잭션 밖에서 부른다.
     *
     * @param cartGeneration {@link MarketingDelivery#cartGeneration()} 값
     * @throws com.commercefoundry.domainlayer.campaign.application.exception.CampaignException {@code CAMPAIGN_002} 확인하지 못했다
     */
    public boolean cartActive(long memberId, String cartGeneration) {
        return cartAbandonmentEligibilityQueryPort.isActive(memberId, cartGeneration);
    }

    @Transactional(readOnly = true)
    public Optional<MarketingDelivery> find(long deliveryId) {
        return marketingDeliveryRepositoryPort.findById(deliveryId);
    }

    @Transactional(readOnly = true)
    public Optional<MarketingDelivery> findByKey(MarketingTriggerCommand command) {
        return marketingDeliveryRepositoryPort.findByKey(command.scenario(), command.memberId(), command.subjectKey());
    }

    /**
     * 새 예약을 저장한다. 같은 키가 동시에 들어오면 유니크 키 위반으로 바깥 트랜잭션이 롤백된다 — 호출한 쪽이 다시 읽어 판정한다.
     *
     * @param scheduledAt 실행 시각 — 야간 창 밖이어야 한다
     * @param campaignId 같은 트랜잭션에서 읽은 진행 중 캠페인. 없으면 null
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public MarketingDelivery schedule(MarketingTriggerCommand command, Instant scheduledAt, Long campaignId) {
        return marketingDeliveryRepositoryPort.insert(
            MarketingDelivery.schedule(snowflakeIdGenerator.generateId(), command.scenario(), command.memberId(), command.subjectKey(), scheduledAt, campaignId));
    }

    /**
     * 회원의 빈도 판정과 선점을 함께 커밋한다. 락과 집계는 별도 SQL 문이라 대기가 끝난 뒤 직전 선점이 보인다.
     * 체크포인트는 워커 메모리만 확인하며 동의 · 장바구니 조회와 채널 호출은 이 트랜잭션 밖에서 한다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED, timeout = 8)
    public ChannelAttempt claimCappedChannelAttempt(MarketingDelivery delivery, FrequencyCap cap, QuietHours quietHours, Clock clock, Runnable checkpoint) {
        if (!marketingDeliveryRepositoryPort.lockMemberForFrequencyCap(delivery.id())) {
            throw new JobExecutionException("MARKETING_DELIVERY_NOT_FOUND", false);
        }
        MarketingDelivery current = marketingDeliveryRepositoryPort.findById(delivery.id())
            .orElseThrow(() -> new JobExecutionException("MARKETING_DELIVERY_NOT_FOUND", false));
        if (current.status().finished()) {
            return new ChannelAttempt(current, false);
        }
        checkpoint.run();
        Instant decisionAt = clock.instant();
        requireOutsideQuietHours(quietHours, decisionAt);
        if (marketingDeliveryRepositoryPort.countChannelAttemptsSince(delivery.memberId(), decisionAt.minus(cap.window())) >= cap.maxCount()) {
            throw new JobExecutionException(FREQUENCY_CAPPED, true);
        }
        return new ChannelAttempt(marketingDeliveryRepositoryPort.update(delivery.beginChannelAttempt(decisionAt)), true);
    }

    static void requireOutsideQuietHours(QuietHours quietHours, Instant now) {
        if (quietHours.contains(now)) {
            throw new JobExecutionException(QUIET_HOURS, true);
        }
    }

    record ChannelAttempt(MarketingDelivery delivery, boolean claimed) {
    }

    /** 끝 상태를 저장한다. 다른 실행이 먼저 끝냈으면 낙관적 락 예외로 롤백된다(다시 실행하면 끝난 예약이라 아무것도 하지 않는다). */
    @Transactional
    public MarketingDelivery finish(MarketingDelivery finished) {
        return marketingDeliveryRepositoryPort.update(finished);
    }
}
