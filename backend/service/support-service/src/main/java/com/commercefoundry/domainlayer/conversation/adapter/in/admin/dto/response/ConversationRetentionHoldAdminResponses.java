package com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/** 대화별 보존 보류 어드민 응답(#470). 조회 · 걸기 · 풀기가 모두 변경 뒤의 상태를 같은 모양으로 낸다. */
public final class ConversationRetentionHoldAdminResponses {

    private ConversationRetentionHoldAdminResponses() {
    }

    @Schema(name = "ConversationRetentionHoldsResponse", description = "대화의 보존 보류 상태")
    public record Holds(
        @Schema(description = "대화 아이디", example = "1234567890123456789")
        String conversationId,

        @Schema(description = "보존 기간이 지나 이미 지운 메시지가 있는지. 보류를 걸어도 지운 본문은 되살아나지 않는다", example = "false")
        boolean contentErased,

        @Schema(description = "지금 걸려 있는 보류, 없으면 null", nullable = true)
        Hold activeHold,

        @Schema(description = "보류 이력, 최근 것부터. 걸려 있는 보류도 들어 있다")
        List<Hold> holds
    ) {
    }

    @Schema(name = "ConversationRetentionHoldResponse", description = "보존 보류 한 번")
    public record Hold(
        @Schema(description = "보류 아이디", example = "1234567890123456789")
        String holdId,

        @Schema(description = "보류 사유", example = "{\"code\":\"CUSTOMER_DISPUTE\",\"name\":\"고객 분쟁\",\"description\":\"고객과 다투는 중이라 상담 내용을 근거로 남깁니다.\"}")
        CodeNameDescriptionMetadata reason,

        @Schema(description = "보류한 운영자 아이디", example = "1234567890123456789")
        String placedByMemberId,

        @Schema(description = "보류한 시각 (UTC)", example = "2026-12-30T03:00:00Z")
        Instant placedAt,

        @Schema(description = "해제 기록, 걸려 있으면 null", nullable = true)
        Release release
    ) {
    }

    @Schema(name = "ConversationRetentionHoldReleaseResponse", description = "보존 보류 해제 기록")
    public record Release(
        @Schema(description = "해제 사유", example = "{\"code\":\"REASON_ENDED\",\"name\":\"보류 사유 종료\",\"description\":\"분쟁 · 요청 · 조사가 끝나 더 남길 까닭이 없습니다.\"}")
        CodeNameDescriptionMetadata reason,

        @Schema(description = "해제한 운영자 아이디", example = "1234567890123456789")
        String releasedByMemberId,

        @Schema(description = "해제한 시각 (UTC)", example = "2026-12-31T03:00:00Z")
        Instant releasedAt
    ) {
    }
}
