package com.commercefoundry.domainlayer.cart.application.service.processor;

import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentStorePort;
import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentTriggerPort;
import com.commercefoundry.domainlayer.cart.domain.model.CartAbandonmentCandidate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 잠금 없는 후보 조회와 회원별 트랜잭션에서의 회차 재판정 및 outbox 기록. */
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
        if (state.isEmpty() || !state.get().isEligible(expectedGeneration, now.minus(idleFor))) {
            return false;
        }
        return enqueueForNonEmptyCart(memberId, expectedGeneration, now);
    }

    @Transactional(readOnly = true, timeout = 3)
    public List<CartAbandonmentCandidate> findDue(Instant eligibleFrom, Instant cutoff, Instant afterActivityAt, long afterMemberId, int limit) {
        return store.findDue(eligibleFrom, cutoff, afterActivityAt, afterMemberId, limit);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 3)
    public boolean recordScannedCandidate(CartAbandonmentCandidate candidate, Instant eligibleFrom, Instant roundCutoff, Duration idleFor) {
        var state = store.tryLockGeneration(candidate.memberId(), candidate.generation());
        if (state.isEmpty() || !state.get().lastActivityAt().isAfter(eligibleFrom)) {
            return false;
        }
        var now = clock.instant();
        var currentCutoff = now.minus(idleFor).truncatedTo(ChronoUnit.MICROS);
        var cutoff = currentCutoff.isBefore(roundCutoff) ? currentCutoff : roundCutoff;
        if (!state.get().isEligible(candidate.generation(), cutoff)) {
            return false;
        }
        return enqueueForNonEmptyCart(candidate.memberId(), candidate.generation(), now);
    }

    private boolean enqueueForNonEmptyCart(long memberId, UUID expectedGeneration, Instant now) {
        if (!store.hasCartItems(memberId)) {
            return false;
        }

        trigger.enqueue(memberId, expectedGeneration, now);
        if (!store.markTriggerRecorded(memberId, expectedGeneration, now)) {
            throw new IllegalStateException("locked cart abandonment generation could not be recorded");
        }
        return true;
    }
}
