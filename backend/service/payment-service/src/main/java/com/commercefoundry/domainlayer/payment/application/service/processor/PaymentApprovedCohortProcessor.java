package com.commercefoundry.domainlayer.payment.application.service.processor;

import com.commercefoundry.domainlayer.payment.application.command.PaymentApprovedCohortQuery;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.info.PaymentApprovedCohortInfo;
import com.commercefoundry.domainlayer.payment.application.info.PaymentApprovedCohortInfo.Cursor;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentApprovedCohortQueryPort;
import com.commercefoundry.domainlayer.payment.application.port.out.query.PaymentApprovedReferenceQueryResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class PaymentApprovedCohortProcessor {

    private static final Duration MAX_PERIOD = Duration.ofDays(31);
    private static final Instant MAX_AT = Instant.parse("9999-12-31T23:59:59.999999Z");
    private static final int PAGE_SIZE = 500;

    private final PaymentApprovedCohortQueryPort queryPort;
    private final Clock clock;

    @Transactional(readOnly = true, timeout = 2)
    public PaymentApprovedCohortInfo read(PaymentApprovedCohortQuery query) {
        // 관측 시작 시각이다. 결제의 반영 완료 시각이나 여러 요청에서 재사용할 스냅숏 ID가 아니다.
        Instant observedAt = clock.instant();
        if (!validInstant(query.from()) || !validInstant(query.to()) || !query.from().isBefore(query.to())
            || query.to().isAfter(observedAt) || Duration.between(query.from(), query.to()).compareTo(MAX_PERIOD) > 0) {
            throw new PaymentException(PaymentErrorCode.APPROVED_COHORT_PERIOD_INVALID);
        }
        verifyCursor(query);
        var references = queryPort.findReferences(query, PAGE_SIZE + 1);
        Set<Long> payments = new HashSet<>();
        Set<Long> orders = new HashSet<>();
        for (var reference : references) {
            if (reference.paymentId() <= 0 || reference.orderId() <= 0 || reference.currency() == null
                || !validInstant(reference.approvedAt()) || reference.approvedAt().isBefore(query.from()) || !reference.approvedAt().isBefore(query.to())
                || (query.currency() != null && reference.currency() != query.currency()) || !isAfterCursor(query, reference)
                || !payments.add(reference.paymentId()) || !orders.add(reference.orderId())) {
                throw new PaymentException(PaymentErrorCode.APPROVED_COHORT_SOURCE_MISMATCH);
            }
        }
        var page = references.stream().limit(PAGE_SIZE).map(reference -> new PaymentApprovedCohortInfo.Reference(
            reference.paymentId(), reference.orderId(), reference.approvedAt(), reference.currency())).toList();
        Cursor next = references.size() > PAGE_SIZE ? new Cursor(page.getLast().approvedAt(), page.getLast().paymentId()) : null;
        return new PaymentApprovedCohortInfo(query, observedAt, page, next);
    }

    private static void verifyCursor(PaymentApprovedCohortQuery query) {
        Instant after = query.afterApprovedAt();
        Long afterPaymentId = query.afterPaymentId();
        if (after == null && afterPaymentId == null) {
            return;
        }
        if (afterPaymentId == null || afterPaymentId <= 0 || !validInstant(after) || after.isBefore(query.from()) || !after.isBefore(query.to())) {
            throw new PaymentException(PaymentErrorCode.APPROVED_COHORT_CURSOR_INVALID);
        }
    }

    private static boolean isAfterCursor(PaymentApprovedCohortQuery query, PaymentApprovedReferenceQueryResult reference) {
        if (query.afterApprovedAt() == null) {
            return true;
        }
        int order = reference.approvedAt().compareTo(query.afterApprovedAt());
        return order > 0 || (order == 0 && reference.paymentId() > query.afterPaymentId());
    }

    private static boolean validInstant(Instant value) {
        return value != null && !value.isBefore(Instant.EPOCH) && !value.isAfter(MAX_AT) && value.getNano() % 1_000 == 0;
    }
}
