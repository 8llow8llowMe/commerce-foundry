package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import java.time.Instant;
import java.util.List;

/** 고액 주문 검토 후보. 주문 아이디(문자열)와 주문 생성 시각만 싣는다 — 금액 · 통화 · 회원 · 고객 정보 없음 (#224). */
public record HighValueOrderReviewInternalResponse(List<Candidate> candidates, boolean truncated) {

    public record Candidate(String orderId, Instant orderedAt) {
    }
}
