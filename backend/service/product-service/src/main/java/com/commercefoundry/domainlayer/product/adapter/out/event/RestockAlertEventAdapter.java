package com.commercefoundry.domainlayer.product.adapter.out.event;

import com.commercefoundry.domainlayer.product.application.port.out.RestockAlertEventPort;
import com.commercefoundry.domainlayer.product.domain.model.RestockAlertSubscription;
import com.commercefoundry.messaging.publish.DomainEvent;
import com.commercefoundry.messaging.publish.EventPublisher;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 재입고 마케팅 트리거를 messaging-core {@link EventPublisher} 로 outbox({@code product.outbox})에 넣는다(#229 ③-2b). 메시징이 꺼져 있어도 저장은 하고 릴레이만 멈춘다.
 * 토픽은 {@code <namespace>.product.marketing-trigger}, 키는 회원 아이디다 — 계약은 {@code marketing-consent-guide.md} 트리거 계약(#230).
 *
 * <p>대상 키는 {@code sku:<skuId>:s:<신청 아이디>} 다. operations 의 (시나리오, 회원, 대상 키) 유니크는 영구라 같은 SKU 가 다시 품절 → 재입고돼도
 * 막히지 않게 신청마다 다른 키를 쓴다(신청은 발행과 함께 지워지고, 다시 신청하면 새 아이디다). 이름 · 연락처 · 상품명 · 금액은 싣지 않는다.
 */
@Component
@RequiredArgsConstructor
public class RestockAlertEventAdapter implements RestockAlertEventPort {

    static final String AGGREGATE_TYPE = "restock-alert";
    static final String EVENT_TYPE = "marketing-trigger";
    static final String SCENARIO = "RESTOCK";
    static final int SCHEMA_VERSION = 1;

    private final EventPublisher eventPublisher;

    @Override
    public void restocked(List<RestockAlertSubscription> subscriptions, Instant occurredAt) {
        for (RestockAlertSubscription subscription : subscriptions) {
            String memberId = Long.toString(subscription.memberId());
            eventPublisher.publish(new DomainEvent(AGGREGATE_TYPE, memberId, EVENT_TYPE, SCHEMA_VERSION,
                new MarketingTriggerMessage(SCENARIO, memberId, subjectKey(subscription), occurredAt)));
        }
    }

    static String subjectKey(RestockAlertSubscription subscription) {
        return "sku:" + subscription.skuId() + ":s:" + subscription.id();
    }

    /**
     * {@code marketing-trigger} v1 페이로드 — operations {@code MarketingTriggerMessage} 와 같은 모양이다. 식별자는 문자열(JS 정밀도), 필드를 바꾸면 스키마 버전을 올린다.
     */
    public record MarketingTriggerMessage(String scenario, String memberId, String subjectKey, Instant occurredAt) {
    }
}
