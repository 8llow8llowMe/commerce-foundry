package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundReconciliationStore;
import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundReconciliationStore.ClaimFact;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage.Candidate;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservation.Decision;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundScanCursor;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class ManualRefundReconciliationProcessor {

    private final ManualRefundReconciliationStore store;
    private final Clock clock;

    @Transactional(readOnly = true, timeout = 5)
    public ManualRefundScanCursor cursor() {
        return store.cursor();
    }

    @Transactional(timeout = 5)
    public void apply(ManualRefundScanCursor cursor, ManualRefundCandidatePage page, Duration grace) {
        page.validate(cursor);
        // generation 비교가 초기 위치 반복과 한 페이지 완료 뒤 이전 요청의 응답을 구분한다.
        if (!store.advance(cursor, cursor.advance(page)) || page.items().isEmpty()) {
            return;
        }

        var claimIds = page.items().stream().map(Candidate::claimId).collect(Collectors.toSet());
        var claims = store.findClaims(claimIds).stream().collect(Collectors.toMap(ClaimFact::claimId, Function.identity()));
        var orders = store.findOrderIds(claims.values().stream().map(ClaimFact::orderId).collect(Collectors.toSet()));
        var decisions = page.items().stream().map(candidate -> classify(candidate, claims.get(candidate.claimId()), orders)).toList();
        store.observe(decisions, clock.instant().truncatedTo(ChronoUnit.MICROS), grace);
    }

    static Decision classify(Candidate candidate, ClaimFact claim, Set<Long> orders) {
        if (claim == null || claim.paymentId() == null || claim.paymentId() != candidate.paymentId() || !orders.contains(claim.orderId())) {
            return new Decision(candidate.claimId(), candidate.paymentId(), null, candidate.sourceStatus(), ManualRefundObservationReason.CORRELATION_ERROR);
        }
        ManualRefundObservationReason reason = switch (claim.status()) {
            case REFUNDED, COMPLETED -> null;
            case REJECTED -> claim.type() == Claim.Type.CANCELLATION
                ? ManualRefundObservationReason.PERMANENT_DIVERGENCE : ManualRefundObservationReason.PENDING;
            case RESTORATION_FAILED -> claim.type() == Claim.Type.CANCELLATION && Claim.ORDER_STATUS_UNEXPECTED.equals(claim.failureCode())
                ? ManualRefundObservationReason.ORDER_CLEANUP_FAILED : ManualRefundObservationReason.RESTORATION_FAILED;
            case REQUESTED, APPROVED, REFUND_FAILED -> ManualRefundObservationReason.PENDING;
        };
        return new Decision(candidate.claimId(), candidate.paymentId(), claim.orderId(), candidate.sourceStatus(), reason);
    }
}
