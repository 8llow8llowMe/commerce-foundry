package com.commercefoundry.domainlayer.settlement.application.info;

import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolution;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 어드민 불일치 한 건. 결제키는 이미 가린 값이다 — 원문은 이 Info 에 오지 않는다. 주문번호 · 고객 정보는 없다.
 *
 * @param mismatchId 불일치 아이디 (Presenter 가 문자열로 바꾼다)
 * @param soldDate 처음 발견한 대사의 매출일
 * @param maskedPaymentKey 앞 8자 + {@code ***} 로 가린 결제키
 * @param paymentId 결제 시도 아이디 — 결제 기록 누락이면 null
 * @param resolution 닫은 방법 — 미해결이면 null
 * @param expectedAmount 우리 기록 쪽 금액
 * @param actualAmount PG 쪽 금액 (음수일 수 있다)
 * @param resolvedAt 닫은 시각 — 미해결이면 null
 */
public record SettlementMismatchAdminInfo(
    long mismatchId, LocalDate soldDate, String maskedPaymentKey, Long paymentId, SettlementMismatchType type, SettlementMismatchStatus status,
    SettlementMismatchResolution resolution, long expectedAmount, long actualAmount, CurrencyCode currency, Instant detectedAt, Instant resolvedAt
) {
}
