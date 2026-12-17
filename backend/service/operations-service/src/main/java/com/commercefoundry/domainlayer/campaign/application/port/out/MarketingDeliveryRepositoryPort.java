package com.commercefoundry.domainlayer.campaign.application.port.out;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import java.time.Instant;
import java.util.Optional;

/** 마케팅 발송 예약 저장 (#230 PR-C1). */
public interface MarketingDeliveryRepositoryPort {

    Optional<MarketingDelivery> findById(long deliveryId);

    /** 같은 시나리오 · 회원 · 대상의 예약 — 있으면 다시 만들지 않는다. */
    Optional<MarketingDelivery> findByKey(MarketingScenario scenario, long memberId, String subjectKey);

    /** 새 예약을 저장한다. 같은 키가 동시에 저장되면 유니크 키 위반이 그대로 올라간다(호출한 쪽 트랜잭션이 롤백된다). */
    MarketingDelivery insert(MarketingDelivery delivery);

    /** 상태 · 예약 시각을 바꾼다. 다른 실행이 먼저 바꿨으면 낙관적 락 예외가 올라간다. */
    MarketingDelivery update(MarketingDelivery delivery);

    /** 현재 트랜잭션에서 빈도 제한 판정을 회원별로 직렬화한다. 예약이 없으면 false 다. */
    boolean lockMemberForFrequencyCap(long deliveryId);

    /**
     * 같은 회원이 {@code since} 이후(포함) 채널 호출을 시작한 예약 수 — 회원별 발송 빈도 제한 (#230). 시나리오와 무관하다.
     * 세는 상태는 {@link com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus#countsTowardFrequencyCap()}, 기준 시각은 {@code finished_at} 이다.
     */
    long countChannelAttemptsSince(long memberId, Instant since);
}
