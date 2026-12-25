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

        @Schema(description = "담당 상담원 아이디, 수락 전이거나 고객이 상담원 없이 해결을 확인했으면 null", example = "1234567890123456789")
        String assigneeMemberId,

        @Schema(description = "상담원 연결 사유, 연결 요청 전이면 null")
        CodeNameDescriptionMetadata handoffReason,

        @Schema(description = "상담원 연결 요청 시각 (UTC), 연결 요청 전이면 null")
        Instant handoffRequestedAt,

        @Schema(description = "지금까지 쌓인 메시지 수", example = "3")
        long messageCount,

        @Schema(description = "문의 분류(주문, 배송, 교환 · 반품, 사이즈, 기타), 고객 메시지가 없거나 분류를 남기기 전 대화면 null", nullable = true,
            example = "{\"code\":\"DELIVERY\",\"name\":\"배송\",\"description\":\"배송 · 송장 문의입니다.\"}")
        CodeNameDescriptionMetadata category,

        @Schema(description = "대화에서 가장 높았던 문의 긴급도(보통, 확인 필요, 긴급), 문의 분류가 null 이면 null", nullable = true,
            example = "{\"code\":\"NORMAL\",\"name\":\"보통\",\"description\":\"사람 확인이 필요한 표현이 없는 문의입니다.\"}")
        CodeNameDescriptionMetadata urgency
    ) {
    }

    @Schema(description = "상담 대화 상세 — 요약 · 처리 이력 · 직전 대화")
    public record Detail(
        @Schema(description = "대화 요약")
        Summary conversation,

        @Schema(description = "처리 이력 (오래된 순)")
        List<Event> events,

        @Schema(description = "같은 고객의 바로 앞 대화 요약, 없으면 null. 비회원은 같은 비회원 세션 안에서만 찾고 로그인 전후 대화는 잇지 않는다", nullable = true)
        Summary previousConversation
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

        @Schema(description = "AI 판단으로 연결한 세부 사유 (사고 · 민감 정보 · 지급 요구 등), AI 판단이 아니거나 세부 사유를 남기기 전 이력이면 null",
            example = "{\"code\":\"SENSITIVE_INFO\",\"name\":\"민감 정보\",\"description\":\"민감 정보\"}")
        CodeNameDescriptionMetadata reasonDetail,

        @Schema(description = "처리 시각 (UTC)")
        Instant occurredAt
    ) {
    }

    @Schema(description = "상담 메시지 한 건 — 개인정보는 저장 때 이미 가려져 있다")
    public record Message(
        @Schema(description = "메시지 아이디", example = "1234567890123456789")
        String id,

        @Schema(description = "대화 안 순번 (1부터)", example = "3")
        long seq,

        @Schema(description = "작성자 (고객 · 상담원)", example = "{\"code\":\"AGENT\",\"name\":\"상담원\",\"description\":\"상담원\"}")
        CodeNameDescriptionMetadata authorType,

        @Schema(description = "본문")
        String content
    ) {
        @Override
        public String toString() {
            return "Message[id=" + id + ", seq=" + seq + "]";
        }
    }

    @Schema(description = "상담 메시지 목록 — 다음 조회에는 nextCursor 를 cursor 로 보낸다")
    public record MessagePage(
        @Schema(description = "메시지 (순번 오름차순)")
        List<Message> messages,

        @Schema(description = "더 읽을 메시지가 있는지")
        boolean hasNext,

        @Schema(description = "다음 조회 커서", example = "20")
        long nextCursor,

        @Schema(description = "조회 시점의 마지막 순번", example = "42")
        long lastSeq
    ) {
    }
}
