package com.commercefoundry.domainlayer.order.application.info;

import java.time.Instant;
import java.util.List;

/** 회원 아이디 오름차순의 반복 취소 회원과 반환 상한 초과 여부 (#224). */
public record RepeatedCancellationMemberInfo(List<Member> members, boolean truncated) {

    public RepeatedCancellationMemberInfo {
        members = List.copyOf(members);
    }

    /** 범위 안 결제 후 취소 클레임이 걸린 서로 다른 주문 수와 그 클레임들의 가장 늦은 접수 시각. */
    public record Member(long memberId, long canceledOrderCount, Instant lastRequestedAt) {
    }
}
