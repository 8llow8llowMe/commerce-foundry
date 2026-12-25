package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.HighValueOrderReviewInternalResponse;
import java.time.Instant;

/** operations-service 가 주문 생성 시각 범위로 고액 주문 검토 후보를 읽는 internal 진입점 (#224). */
public interface HighValueOrderReviewInternalUseCase {

    HighValueOrderReviewInternalResponse read(Instant fromInclusive, Instant cutoffExclusive, long minKrwAmount, long minUsdAmount, long afterOrderId, int limit);
}
