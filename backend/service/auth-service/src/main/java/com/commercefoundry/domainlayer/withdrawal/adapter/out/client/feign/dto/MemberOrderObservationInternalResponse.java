package com.commercefoundry.domainlayer.withdrawal.adapter.out.client.feign.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.List;

/**
 * order-service {@code GET /internal/v1/members/{memberId}/order-observation} 의 {@code dataBody} — 받는 쪽 사본이다 (#884 BE-2 계약, {@code api-design-guide.md} §1-5e).
 *
 * <p>모르는 칸은 무시하고, 상태 · 유형 · 분류는 문자열, 건수는 박싱 타입으로 느슨하게 받는다 — 빠진 값 · 모르는 값을 역직렬화가 아니라
 * {@code MemberOrderObservationInternalResponseSupport} 의 계약 검사가 판정하게.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record MemberOrderObservationInternalResponse(Instant observedAt, List<OrderStatusCount> orderStatusCounts, List<ClaimStatusCount> claimStatusCounts) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OrderStatusCount(String status, Long count) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ClaimStatusCount(String type, String status, String refundFailure, Long count) {
    }
}
