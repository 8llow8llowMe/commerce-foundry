package com.commercefoundry.domainlayer.payment.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * 결제 시도 하나와 그 취소 원장 합계 — 정산 대사(#219, {@code payment-guide.md} §10)가 PG 정산 거래와 맞춰 보는 우리 쪽 기록이다.
 * 취소 합계는 {@link PaymentCancelLedger} 로만 낸다(상태를 골라 직접 더하지 않는다).
 *
 * @param payment 결제 시도
 * @param cancelLedger 그 결제의 취소 원장 합계 — 통화는 결제 통화와 같다
 * @param lastPgCancelAt PG 에서 실제로 취소된 기록(SUCCEEDED · EXTERNAL_PG_REFUNDED) 중 가장 늦게 바뀐 행의 시각({@link PaymentCancel#updatedAt()}).
 *     그런 기록이 없거나 시각을 모르면 null — 우리 원장이 PG 정산 반영보다 앞서 있는지 보는 유예 기준이다
 * @param pgCancelPending PG 결과를 아직 모르는 취소({@code PENDING})가 있는가 — 합계에는 들어가지 않지만 PG 에서는 이미 취소됐을 수 있다.
 *     결제별 수수료 확정 판정(#362)이 이때 확정을 미룬다
 */
public record PaymentLedgerEntry(Payment payment, PaymentCancelLedger cancelLedger, Instant lastPgCancelAt, boolean pgCancelPending) {

    /** PENDING 취소가 없는 원장 — 정산 대사 시험처럼 PENDING 을 보지 않는 곳에서 쓴다. */
    public PaymentLedgerEntry(Payment payment, PaymentCancelLedger cancelLedger, Instant lastPgCancelAt) {
        this(payment, cancelLedger, lastPgCancelAt, false);
    }

    public PaymentLedgerEntry {
        Objects.requireNonNull(payment, "payment");
        Objects.requireNonNull(cancelLedger, "cancelLedger");
        if (cancelLedger.pgCanceled().currency() != payment.amount().currency()) {
            throw new IllegalArgumentException("취소 원장 통화가 결제 통화와 다릅니다");
        }
    }
}
