package com.commercefoundry.domainlayer.campaign.application.port.out;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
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
}
