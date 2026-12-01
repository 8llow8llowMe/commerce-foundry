package com.commercefoundry.domainlayer.cart.application.service.processor;

import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentStorePort;
import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentTriggerPort;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 장바구니 이탈 회차의 후보 판정과 outbox 기록. 자동 호출 진입점은 후속에서 연결한다. */
@Component
@RequiredArgsConstructor
public class CartAbandonmentProcessor {

    private final CartAbandonmentStorePort store;
    private final CartAbandonmentTriggerPort trigger;
    private final Clock clock;

    @Transactional(readOnly = true)
    public Optional<UUID> findActiveGeneration(long memberId) {
        return store.findActiveGeneration(memberId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void invalidateForCheckout(long memberId, UUID expectedGeneration) {
        store.invalidateForCheckout(memberId, expectedGeneration);
    }

    @Transactional
    public boolean recordIfEligible(long memberId, UUID expectedGeneration, Duration idleFor) {
        if (memberId <= 0) {
            return false;
        }
        Objects.requireNonNull(expectedGeneration, "expectedGeneration");
        if (idleFor == null || idleFor.isNegative() || idleFor.isZero()) {
            throw new IllegalArgumentException("idleness must be positive");
        }

        var state = store.lock(memberId);
        var now = clock.instant();
        if (state.isEmpty() || !state.get().isEligible(expectedGeneration, now.minus(idleFor)) || !store.hasCartItems(memberId)) {
            return false;
        }

        trigger.enqueue(memberId, expectedGeneration, now);
        if (!store.markTriggerRecorded(memberId, expectedGeneration, now)) {
            throw new IllegalStateException("locked cart abandonment generation could not be recorded");
        }
        return true;
    }
}
