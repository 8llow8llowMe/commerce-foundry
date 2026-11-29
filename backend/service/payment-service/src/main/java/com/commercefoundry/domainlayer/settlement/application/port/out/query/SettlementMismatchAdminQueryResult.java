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
 * @param resolutionNote 직접 해소(MANUAL)한 운영자의 사유 — 그 밖에는 null. 해소한 관리자 아이디는 읽지 않는다(이름은 auth 소관 — 감사 로그로 추적한다)
 */
public record SettlementMismatchAdminQueryResult(
    long id, LocalDate soldDate, String paymentKey, Long paymentId, SettlementMismatchType type, SettlementMismatchStatus status,
    SettlementMismatchResolution resolution, long expectedAmount, long actualAmount, CurrencyCode currency, Instant detectedAt, Instant resolvedAt,
    String resolutionNote
) {
}
