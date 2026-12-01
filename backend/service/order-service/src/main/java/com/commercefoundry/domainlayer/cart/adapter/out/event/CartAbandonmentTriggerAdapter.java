package com.commercefoundry.domainlayer.cart.adapter.out.event;

import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentTriggerPort;
import com.commercefoundry.messaging.publish.DomainEvent;
import com.commercefoundry.messaging.publish.EventPublisher;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CartAbandonmentTriggerAdapter implements CartAbandonmentTriggerPort {

    private final EventPublisher eventPublisher;

    @Override
    public void enqueue(long memberId, UUID generation, Instant occurredAt) {
        String memberKey = Long.toString(memberId);
        eventPublisher.publish(new DomainEvent("cart-abandonment", memberKey, "marketing-trigger", 1,
            new MarketingTriggerMessage("ABANDONED_CART", memberKey, "cart:" + generation, occurredAt)));
    }

    /** #846·#871 마케팅 트리거 v1. 이벤트 식별자는 공용 봉투에 있다. */
    private record MarketingTriggerMessage(String scenario, String memberId, String subjectKey, Instant occurredAt) {
    }
}
