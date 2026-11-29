package com.commercefoundry.domainlayer.settlement.application.info;

import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;

/**
 * 매출일 하루의 수집 · 대사 결과.
 *
 * @param soldDate PG 매출일 (KST)
 * @param itemCount 수집한 거래 수 ({@code currency} 거래만)
 * @param pgAmountTotal 거래 금액 합 — 승인 +, 취소 − (음수일 수 있다)
 * @param currency 통화
 * @param mismatchCount 이번 대사가 본 결제들의 미해결 불일치 수
 * @param newMismatchCount 이번 대사에서 새로 열리거나 다시 열린 불일치 수
 * @param autoClearedCount 이번 대사에서 자동으로 닫은 불일치 수
 * @param graceDeferredCount 유예 중이라 기록하지 않은 결제 수 (PG 누락 · 원장이 앞선 취소)
 * @param approvalUncollectedCount PG 승인 거래는 수집되지 않고 취소 거래만 수집돼 판정을 미룬 결제 수
 * @param netZeroSkippedCount 원장 순액이 0(전액 취소) 이라 PG 누락으로 기록하지 않은 결제 수
 * @param staleDeletedCount 이번 응답에 없어 지운, 이 매출일로 저장돼 있던 거래 수 (PG 가 정산 내역에서 뺀 거래)
 * @param status 매출일 정산 상태
 */
public record SettlementReconcileInfo(
    LocalDate soldDate, int itemCount, long pgAmountTotal, CurrencyCode currency, int mismatchCount, int newMismatchCount, int autoClearedCount,
    int graceDeferredCount, int approvalUncollectedCount, int netZeroSkippedCount, int staleDeletedCount, SettlementDayStatus status
) {

    /** 수집 저장 단계에서 지운 거래 수를 채운 사본 — 대사 단계는 이 값을 모른다. */
    public SettlementReconcileInfo withStaleDeletedCount(int count) {
        return new SettlementReconcileInfo(soldDate, itemCount, pgAmountTotal, currency, mismatchCount, newMismatchCount, autoClearedCount, graceDeferredCount,
            approvalUncollectedCount, netZeroSkippedCount, count, status);
    }
}
