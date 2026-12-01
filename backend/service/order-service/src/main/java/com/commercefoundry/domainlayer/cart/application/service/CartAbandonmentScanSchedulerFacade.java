package com.commercefoundry.domainlayer.cart.application.service;

import com.commercefoundry.domainlayer.cart.application.port.in.CartAbandonmentScanSchedulerUseCase;
import com.commercefoundry.domainlayer.cart.application.service.processor.CartAbandonmentProcessor;
import com.commercefoundry.global.properties.CartAbandonmentScanProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@RequiredArgsConstructor
public class CartAbandonmentScanSchedulerFacade implements CartAbandonmentScanSchedulerUseCase {

    private final CartAbandonmentProcessor processor;
    private final CartAbandonmentScanProperties properties;
    private final Clock clock;
    private final AtomicBoolean scanning = new AtomicBoolean();

    private Instant roundCutoff;
    private Instant afterActivityAt;
    private long afterMemberId;

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public void scanOnePage() {
        if (!scanning.compareAndSet(false, true)) {
            return;
        }
        try {
            scan();
        } finally {
            scanning.set(false);
        }
    }

    private void scan() {
        Instant eligibleFrom = properties.eligibleFrom();
        if (roundCutoff == null) {
            roundCutoff = clock.instant().minus(properties.idleFor()).truncatedTo(ChronoUnit.MICROS);
            if (!roundCutoff.isAfter(eligibleFrom)) {
                roundCutoff = null;
                return;
            }
            afterActivityAt = eligibleFrom;
            afterMemberId = 0;
        }

        var candidates = processor.findDue(eligibleFrom, roundCutoff, afterActivityAt, afterMemberId, properties.pageSize());
        for (var candidate : candidates) {
            try {
                processor.recordScannedCandidate(candidate, eligibleFrom, roundCutoff, properties.idleFor());
            } catch (RuntimeException failure) {
                log.warn("cart abandonment candidate failed. type={}", failure.getClass().getSimpleName());
            }
            // 실패하거나 이미 다른 인스턴스가 처리한 행도 이번 순회에서는 넘긴다.
            afterActivityAt = candidate.lastActivityAt();
            afterMemberId = candidate.memberId();
        }
        if (candidates.size() < properties.pageSize()) {
            roundCutoff = null;
        }
    }
}
