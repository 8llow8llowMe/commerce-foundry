package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import java.time.Instant;
import java.util.List;

/** 반복 취소 회원. 회원 아이디(문자열) · 서로 다른 취소 주문 수 · 마지막 접수 시각만 싣는다 — 고객 정보 · 주문 아이디 · 금액 · 사유 원문 없음 (#224). */
public record RepeatedCancellationMemberInternalResponse(List<Member> members, boolean truncated) {

    public record Member(String memberId, long canceledOrderCount, Instant lastRequestedAt) {
    }
}
