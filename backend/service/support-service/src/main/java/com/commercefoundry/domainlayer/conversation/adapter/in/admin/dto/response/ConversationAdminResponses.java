package com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

public final class ConversationAdminResponses {

    private ConversationAdminResponses() {
    }

    @Schema(description = "상담 대화 요약 — 메시지 본문은 담지 않는다")
    public record Summary(
        @Schema(description = "대화 아이디", example = "1234567890123456789")
        String id,

        @Schema(description = "상담 상태", example = "{\"code\":\"WAITING_AGENT\",\"name\":\"상담원 대기\",\"description\":\"고객이 상담원 연결을 기다리고 있습니다.\"}")
        CodeNameDescriptionMetadata status,

        @Schema(description = "상담 언어")
        CodeNameDescriptionMetadata locale,

        @Schema(description = "고객 구분 (회원 고객 · 비회원 고객)")
        CodeNameDescriptionMetadata customerType,

        @Schema(description = "회원 아이디, 비회원이면 null", example = "1234567890123456789")
        String memberId,

        @Schema(description = "담당 상담원 아이디, 수락 전이면 null", example = "1234567890123456789")
        String assigneeMemberId,

        @Schema(description = "상담원 연결 사유, 연결 요청 전이면 null")
        CodeNameDescriptionMetadata handoffReason,

        @Schema(description = "상담원 연결 요청 시각 (UTC), 연결 요청 전이면 null")
        Instant handoffRequestedAt,

        @Schema(description = "지금까지 쌓인 메시지 수", example = "3")
        long messageCount
    ) {
    }

    @Schema(description = "상담 대화 상세 — 요약과 처리 이력")
    public record Detail(
        @Schema(description = "대화 요약")
        Summary conversation,

        @Schema(description = "처리 이력 (오래된 순)")
        List<Event> events
    ) {
    }

    @Schema(description = "상담 처리 이력 한 건")
    public record Event(
        @Schema(description = "처리 종류")
        CodeNameDescriptionMetadata kind,

        @Schema(description = "이전 상태")
        CodeNameDescriptionMetadata fromStatus,

        @Schema(description = "바뀐 상태")
        CodeNameDescriptionMetadata toStatus,

        @Schema(description = "처리한 주체 (회원 고객 · 비회원 고객 · 운영자 · 자동 처리)")
        CodeNameDescriptionMetadata actorType,

        @Schema(description = "처리한 회원 · 운영자 아이디, 비회원 · 자동 처리면 null", example = "1234567890123456789")
        String actorMemberId,

        @Schema(description = "배정된 상담원 아이디, 배정 이력에만 있다", example = "1234567890123456789")
        String assigneeMemberId,

        @Schema(description = "상담원 연결 사유, 연결 요청 이력에만 있다")
        CodeNameDescriptionMetadata reason,

        @Schema(description = "처리 시각 (UTC)")
        Instant occurredAt
    ) {
    }
}
