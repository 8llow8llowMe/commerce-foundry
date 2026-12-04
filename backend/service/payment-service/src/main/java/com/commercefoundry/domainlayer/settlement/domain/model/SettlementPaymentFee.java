package com.commercefoundry.domainlayer.settlement.domain.model;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;

/**
 * 결제 하나의 PG 수수료와 확정 여부 (#362, {@code payment-guide.md} §10 "결제별 수수료 조회") — operations 공헌이익 리포트가 결제별 비용으로 읽는다.
 * 판정은 {@link #assess} 한 곳이다.
 *
 * <table>
 *   <caption>판정 (위에서부터 먼저 맞는 것)</caption>
 *   <tr><th>조건</th><th>상태</th><th>수수료</th></tr>
 *   <tr><td>수집된 PG 거래가 없다</td><td>UNAVAILABLE</td><td>null</td></tr>
 *   <tr><td>거래 하나라도 통화가 결제 통화와 다르다</td><td>UNAVAILABLE</td><td>null</td></tr>
 *   <tr><td>결제 통화가 KRW 가 아니다 — USD 는 대사 미지원(#738)</td><td>PROVISIONAL</td><td>합</td></tr>
 *   <tr><td>그 결제키에 미해결(OPEN) 불일치가 있다</td><td>PROVISIONAL</td><td>합</td></tr>
 *   <tr><td>승인 거래가 수집되지 않았다(취소 거래만 있다)</td><td>PROVISIONAL</td><td>합</td></tr>
 *   <tr><td>PG 취소합 &lt; 우리 PG 취소 누계 — PG 가 우리 취소를 아직 다 반영하지 않았다</td><td>PROVISIONAL</td><td>합</td></tr>
 *   <tr><td>PG 결과를 모르는 취소(PENDING)가 있다 — PG 에서는 이미 취소됐을 수 있다</td><td>PROVISIONAL</td><td>합</td></tr>
 *   <tr><td>거래의 매출일 중 하나라도 대사 완료(RECONCILED)가 아니다(행 없음 포함)</td><td>PROVISIONAL</td><td>합</td></tr>
 *   <tr><td>그 밖</td><td>CONFIRMED</td><td>합</td></tr>
 * </table>
 *
 * <p>승인 거래 · 취소 반영 조건은 대사가 불일치를 남기지 않는 틈을 막는다 — 승인이 수집 범위 밖이면 대사는 판정을 미루고(approvalUncollected),
 * 우리 취소가 PG 보다 앞서면 3일 유예 동안 불일치를 쓰지 않는다. 그 사이 수수료는 아직 바뀔 수 있어 확정으로 보지 않는다.
 *
 * @param paymentId 결제 시도 아이디
 * @param status 확정 여부
 * @param feeAmount 순수수료 — 그 결제키의 수집된 PG 거래 전부(승인 · 취소, 매출일 무관)의 수수료 합, 부호 그대로다(취소 거래의 수수료 환급으로 음수일 수 있다).
 *     UNAVAILABLE 이면 null, 그 밖이면 반드시 있다
 * @param currency 통화 — 결제 통화
 */
public record SettlementPaymentFee(long paymentId, SettlementPaymentFeeStatus status, Long feeAmount, CurrencyCode currency) {

    public SettlementPaymentFee {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(currency, "currency");
        if ((status == SettlementPaymentFeeStatus.UNAVAILABLE) != (feeAmount == null)) {
            throw new IllegalArgumentException("수수료를 알 수 없을 때만 금액이 없고, 그 밖에는 금액이 있어야 합니다");
        }
    }

    /**
     * 결제 하나를 판정한다.
     *
     * @param paymentKey 이 결제의 PG 결제키. 승인을 시작하지 않은 결제면 null — 그때 {@code items} 는 비어 있어야 한다
     * @param paymentCurrency 결제 통화
     * @param ledgerPgCanceled 우리 원장의 PG 취소 누계(최소 화폐 단위, 0 이상) — payment 취소 원장의 {@code pgCanceled}
     * @param items 이 결제키의 수집된 PG 거래 전부 — 다른 결제키 거래가 섞이면 실패한다
     * @param dayStatuses KRW 매출일별 정산 상태. 없는 매출일은 대사 전으로 본다
     * @param openMismatch 이 결제키에 미해결(OPEN) 불일치가 있는가
     * @param pgCancelPending 이 결제에 PG 결과를 모르는 취소(PENDING)가 있는가
     */
    public static SettlementPaymentFee assess(
        long paymentId, String paymentKey, CurrencyCode paymentCurrency, long ledgerPgCanceled, Collection<PgSettlementItem> items,
        Map<LocalDate, SettlementDayStatus> dayStatuses, boolean openMismatch, boolean pgCancelPending
    ) {
        Objects.requireNonNull(paymentCurrency, "paymentCurrency");
        Objects.requireNonNull(items, "items");
        Objects.requireNonNull(dayStatuses, "dayStatuses");
        if (ledgerPgCanceled < 0) {
            throw new IllegalArgumentException("PG 취소 누계는 0 이상이어야 합니다");
        }
        if (items.isEmpty()) {
            return new SettlementPaymentFee(paymentId, SettlementPaymentFeeStatus.UNAVAILABLE, null, paymentCurrency);
        }
        long fee = 0;
        long canceledSum = 0;
        boolean hasApproval = false;
        boolean currencyMismatch = false;
        boolean allReconciled = true;
        for (PgSettlementItem item : items) {
            if (!item.paymentKey().equals(paymentKey)) {
                throw new IllegalArgumentException("다른 결제키의 거래가 섞였습니다");
            }
            currencyMismatch |= item.currency() != paymentCurrency;
            fee = Math.addExact(fee, item.feeAmount());
            canceledSum = Math.addExact(canceledSum, item.canceledAmount());
            hasApproval |= !item.canceled();
            allReconciled &= dayStatuses.get(item.soldDate()) == SettlementDayStatus.RECONCILED;
        }
        if (currencyMismatch) {
            return new SettlementPaymentFee(paymentId, SettlementPaymentFeeStatus.UNAVAILABLE, null, paymentCurrency);
        }
        boolean confirmed = paymentCurrency == SettlementReconciliation.CURRENCY && !openMismatch && hasApproval && canceledSum >= ledgerPgCanceled
            && !pgCancelPending && allReconciled;
        return new SettlementPaymentFee(paymentId, confirmed ? SettlementPaymentFeeStatus.CONFIRMED : SettlementPaymentFeeStatus.PROVISIONAL, fee, paymentCurrency);
    }
}
