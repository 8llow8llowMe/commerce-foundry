package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidatePage;
import java.time.Instant;

/**
 * order 의 고액 주문 검토 후보 한 쪽 (#224, {@code GET /internal/v1/orders/high-value-review-candidates}). 읽기 전용이다.
 * 범위는 주문 생성 시각 {@code [fromInclusive, cutoffExclusive)} 이고, 결제가 끝났고 아직 출고 전이며 결제 금액이 그 주문 통화의 하한(KRW 원 · USD 센트) 이상인 주문을
 * {@code afterOrderId} 뒤부터 주문 아이디 오름차순으로 최대 {@code limit} 건이다.
 *
 * @throws com.commercefoundry.domainlayer.operationsassistant.application.exception.HighValueOrderSourceException 원천 실패 · 서킷 열림 · 계약 위반
 */
public interface HighValueOrderSourcePort {

    HighValueOrderCandidatePage readCandidates(
        Instant fromInclusive, Instant cutoffExclusive, long minKrwAmount, long minUsdAmount, long afterOrderId, int limit
    );
}
