package com.commercefoundry.domainlayer.settlement.application.port.out.query;

import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolution;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 어드민 불일치 목록에 필요한 칸만 읽는다. 주문번호 · 고객 정보는 이 표에 없다. 결제키는 원문이라 Processor 가 가려서 Info 로 넘긴다.
 *
 * @param paymentId 결제 시도 아이디 — 결제 기록 누락(MISSING_IN_LEDGER)이면 null
 */
public record SettlementMismatchAdminQueryResult(
    long id, LocalDate soldDate, String paymentKey, Long paymentId, SettlementMismatchType type, SettlementMismatchStatus status,
    SettlementMismatchResolution resolution, long expectedAmount, long actualAmount, CurrencyCode currency, Instant detectedAt, Instant resolvedAt
) {
}
