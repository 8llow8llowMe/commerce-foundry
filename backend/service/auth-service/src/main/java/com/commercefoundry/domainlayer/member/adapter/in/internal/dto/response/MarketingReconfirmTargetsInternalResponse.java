package com.commercefoundry.domainlayer.member.adapter.in.internal.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/**
 * 수신 동의 재확인 대상 (#230 C2) — 회원 아이디와 최신 마케팅 동의 시각만 싣는다. <b>이름 · 이메일 · 전화 · 주소를 싣지 않는다</b> — 안내 발송 채널(C3)이 발송 직전에 따로 읽는다.
 *
 * @param nextAfterMemberId 다음 쪽을 읽을 커서. 끝이면 null
 */
public record MarketingReconfirmTargetsInternalResponse(List<Target> members, String nextAfterMemberId) {

    public record Target(
        @Schema(description = "회원 ID", example = "1")
        String memberId,

        @Schema(description = "최신 마케팅 동의 시각(ISO-8601 UTC)", example = "2024-11-01T00:00:00Z")
        Instant agreedAt
    ) {
    }
}
