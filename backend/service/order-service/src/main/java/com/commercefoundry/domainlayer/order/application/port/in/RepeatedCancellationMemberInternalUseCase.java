package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.RepeatedCancellationMemberInternalResponse;
import java.time.Instant;

/** operations-service 가 결제 후 취소 접수 시각 범위로 반복 취소 회원을 읽는 internal 진입점 (#224). */
public interface RepeatedCancellationMemberInternalUseCase {

    RepeatedCancellationMemberInternalResponse read(Instant fromInclusive, Instant cutoffExclusive, int minOrders, long afterMemberId, int limit);
}
