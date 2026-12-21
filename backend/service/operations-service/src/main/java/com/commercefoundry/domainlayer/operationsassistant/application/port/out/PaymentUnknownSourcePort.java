package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Cursor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidatePage;
import java.time.Instant;

/**
 * payment 의 결과 미확정(UNKNOWN) 결제 후보 한 쪽 (#224 P3-1 PR-C, {@code GET /internal/v1/payment-observations/unknown-candidates}). 읽기 전용이다.
 * 범위는 마지막 승인 요청 시작 시각 {@code [fromInclusive, cutoffExclusive)} 이고 그 시각 · 결제 아이디 오름차순으로 최대 {@code limit} 건이다.
 * 커서가 있으면 같은 범위에서 커서보다 뒤의 행만 읽는다.
 *
 * @throws com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentUnknownSourceException 원천 실패 · 서킷 열림 · 계약 위반
 */
public interface PaymentUnknownSourcePort {

    PaymentUnknownCandidatePage readCandidates(Instant fromInclusive, Instant cutoffExclusive, int limit, Cursor after);
}
