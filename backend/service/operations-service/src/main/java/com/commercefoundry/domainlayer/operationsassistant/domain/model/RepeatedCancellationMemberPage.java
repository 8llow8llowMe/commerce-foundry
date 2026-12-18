package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.util.List;
import java.util.Objects;

/**
 * order 원천 {@code repeated-cancellation-members} 한 쪽 (#224 P3-2).
 *
 * <p>원천은 회원 아이디 오름차순 keyset 이다. 다음 쪽은 이 쪽 마지막 회원 아이디를 {@code afterMemberId} 로 넘겨 읽는다.
 *
 * @param members 원천 순서 그대로의 회원(회원 아이디 엄격한 오름차순)
 * @param truncated 이 쪽 뒤에 회원이 더 있는지
 */
public record RepeatedCancellationMemberPage(List<RepeatedCancellationMember> members, boolean truncated) {

    public RepeatedCancellationMemberPage {
        members = List.copyOf(Objects.requireNonNull(members, "members"));
        if (truncated && members.isEmpty()) {
            throw new IllegalArgumentException("truncated");
        }
        for (int index = 1; index < members.size(); index++) {
            if (members.get(index).memberId() <= members.get(index - 1).memberId()) {
                throw new IllegalArgumentException("members");
            }
        }
    }
}
