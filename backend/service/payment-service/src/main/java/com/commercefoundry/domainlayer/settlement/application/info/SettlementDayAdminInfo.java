package com.commercefoundry.domainlayer.settlement.application.info;

import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 어드민 매출일 요약 한 행. 금액 합은 취소가 많은 날 음수일 수 있어 {@code Money} 가 아니라 정수 · 통화로 둔다. 실행 아이디 같은 내부 실행 정보는 없다.
 *
 * @param soldDate PG 매출일 (KST)
 * @param collectedAt 마지막 수집 성공 시각. 한 번도 수집하지 못했으면 null
 * @param reconciledAt 마지막 대사 시각. 한 번도 대사하지 않았으면 null
 * @param payoutSchedule 마지막 수집의 지급 예정일 관측. 수집 이력 없음 또는 거래 수 불일치면 null
 */
public record SettlementDayAdminInfo(
    LocalDate soldDate, SettlementDayStatus status, int itemCount, long pgAmountTotal, long feeTotal, long payOutTotal, CurrencyCode currency,
    int mismatchCount, Instant collectedAt, Instant reconciledAt, PayoutSchedule payoutSchedule
) {
    public record PayoutSchedule(List<LocalDate> dates, int undatedItemCount) {
    }
}
