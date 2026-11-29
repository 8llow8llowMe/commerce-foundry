package com.commercefoundry.domainlayer.settlement.application.info;

import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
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
 * @param resolutionNote 직접 해소(MANUAL)한 운영자의 사유 — 그 밖에는 null. 해소한 관리자 아이디는 싣지 않는다
 */
public record SettlementMismatchAdminInfo(
    long mismatchId, LocalDate soldDate, String maskedPaymentKey, Long paymentId, SettlementMismatchType type, SettlementMismatchStatus status,
    SettlementMismatchResolution resolution, long expectedAmount, long actualAmount, CurrencyCode currency, Instant detectedAt, Instant resolvedAt,
    String resolutionNote
) {

    /** 방금 저장한 불일치 한 건(직접 해소 응답) — 결제키는 여기서 가린다. */
    public static SettlementMismatchAdminInfo from(SettlementMismatch mismatch) {
        return new SettlementMismatchAdminInfo(mismatch.id(), mismatch.soldDate(), PgSettlementItem.maskPaymentKey(mismatch.paymentKey()), mismatch.paymentId(),
            mismatch.type(), mismatch.status(), mismatch.resolution(), mismatch.expectedAmount(), mismatch.actualAmount(), mismatch.currency(),
            mismatch.detectedAt(), mismatch.resolvedAt(), mismatch.resolutionNote());
    }

    /** 해소 사유 원문을 로그에 남기지 않는다 — 결제키는 이미 가린 값이다. */
    @Override
    public String toString() {
        return "SettlementMismatchAdminInfo[mismatchId=%d, soldDate=%s, maskedPaymentKey=%s, paymentId=%s, type=%s, status=%s, resolution=%s]".formatted(
            mismatchId, soldDate, maskedPaymentKey, paymentId, type, status, resolution);
    }
}
