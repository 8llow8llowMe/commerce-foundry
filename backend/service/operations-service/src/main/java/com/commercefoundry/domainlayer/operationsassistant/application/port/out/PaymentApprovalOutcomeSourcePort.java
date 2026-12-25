package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes;
import java.time.Instant;

/**
 * payment 의 기간 안 결제 승인 결과 집계 (#224, {@code GET /internal/v1/payment-observations/approval-outcomes}). 읽기 전용이다.
 * 범위는 마지막 승인 요청 시작 시각 {@code [fromInclusive, cutoffExclusive)}(최대 24시간)이고 통화별 서로 다른 주문 수를 한 번에 준다(쪽 없음).
 *
 * @throws com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentApprovalOutcomeSourceException 원천 실패 · 서킷 열림 · 계약 위반
 */
public interface PaymentApprovalOutcomeSourcePort {

    PaymentApprovalOutcomes readOutcomes(Instant fromInclusive, Instant cutoffExclusive);
}
