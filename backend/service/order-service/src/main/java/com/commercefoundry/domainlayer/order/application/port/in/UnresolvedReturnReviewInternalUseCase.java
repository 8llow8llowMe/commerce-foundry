package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.UnresolvedReturnReviewInternalResponse;
import java.time.Instant;

/** operations-service 가 반품 접수 시각 범위로 미처리 반품 검토 후보를 읽는 internal 진입점 (#224). */
public interface UnresolvedReturnReviewInternalUseCase {

    UnresolvedReturnReviewInternalResponse read(Instant fromInclusive, Instant cutoffExclusive, int limit);
}
