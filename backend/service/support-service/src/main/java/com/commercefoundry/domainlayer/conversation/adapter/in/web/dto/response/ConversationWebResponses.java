package com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

public final class ConversationWebResponses {
    private ConversationWebResponses() { }

    /** 실시간 연결 1회용 티켓 (#470 PR-1a). */
    public record StreamTicket(
        @Schema(description = "1회용 연결 티켓 — 연결 주소의 ticket 쿼리로 한 번만 쓴다")
        String ticket,

        @Schema(description = "연결 경로", example = "/ws/v1/support")
        String path,

        @Schema(description = "티켓 수명(초)", example = "60")
        long expiresInSeconds
    ) {
        @Override
        public String toString() {
            return "StreamTicket[path=" + path + "]";
        }
    }

    /** 순번 재구독 결과 — WebSocket {@code snapshot} 프레임의 본문 (#470 PR-1a). */
    public record StreamSnapshot(Detail conversation, List<Message> messages, boolean truncated) {
        public StreamSnapshot { messages = List.copyOf(messages); }

        @Override
        public String toString() {
            return "StreamSnapshot[count=" + messages.size() + ", truncated=" + truncated + "]";
        }
    }

    public record Detail(
        @Schema(description = "대화 아이디")
        String id,

        @Schema(description = "대화 언어 선택 제어 코드; 표시 문구 아님", allowableValues = {"KO", "EN"})
        String locale,

        @Schema(description = "대화 채널 제어 코드; 표시 문구 아님", allowableValues = {"WEB"})
        String channel,

        @Schema(description = "입력·종료 동작 분기용 제어 코드; 표시 문구 아님",
            allowableValues = {"AI_ACTIVE", "WAITING_AGENT", "HUMAN_ACTIVE", "RESOLVED", "CLOSED"})
        String status,

        @Schema(description = "마지막 순번")
        long lastSeq,

        @Schema(description = "상담원 대기 안내(#471). 상담 영업시간 설정이 켜져 있고 status 가 WAITING_AGENT 일 때만 준다 — 그 밖에는 키가 없다. "
            + "조회 시점에 계산한 값이라 같은 대화도 시각에 따라 달라진다")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        HandoffNotice handoffNotice
    ) {
        /** 안내 없는 상세 — 영업시간이 꺼져 있거나 상담원 대기가 아닌 대화. */
        public Detail(String id, String locale, String channel, String status, long lastSeq) {
            this(id, locale, channel, status, lastSeq, null);
        }
    }

    /** 상담원 대기 안내 (#471). 값이 없는 칸은 키를 뺀다. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HandoffNotice(
        @Schema(description = "안내 코드 — RECEIVED_WITHIN_HOURS(영업시간 안 접수) · RECEIVED_OUTSIDE_HOURS(영업시간 밖 접수). 표시명 · 설명은 대화 언어(KO · EN)다",
            example = "{\"code\":\"RECEIVED_OUTSIDE_HOURS\",\"name\":\"상담 운영 시간 외 접수\","
                + "\"description\":\"지금은 상담 운영 시간이 아닙니다. 요청은 접수되었고 운영 시간에 순서대로 답변드립니다.\"}")
        CodeNameDescriptionMetadata code,

        @Schema(description = "다음 상담 영업 시작 시각(UTC ISO-8601). 영업시간 밖 접수일 때만 준다 — 31일 안에 영업일이 없으면 키가 없다",
            example = "2026-12-18T00:00:00Z")
        Instant nextOpenAt,

        @Schema(description = "지금 이어지는 상담 영업시간이 끝나는 시각(UTC ISO-8601). 영업시간 안 접수일 때만 준다 — 31일 안에 끝나지 않으면 키가 없다",
            example = "2026-12-17T09:00:00Z")
        Instant closesAt,

        @Schema(description = "예상 응답 시간(분, 1~1440). 쇼핑몰이 설정했을 때만 준다", example = "30")
        Integer expectedResponseMinutes
    ) { }

    public record Message(
        @Schema(description = "메시지 아이디")
        String id,

        @Schema(description = "대화 아이디")
        String conversationId,

        @Schema(description = "메시지 순번")
        long seq,

        @Schema(description = "말풍선 배치 제어 코드(CUSTOMER 고객 · AGENT 상담원 · AI 자동 답변); 표시 문구 아님",
            allowableValues = {"CUSTOMER", "AGENT", "AI"})
        String authorType,

        @Schema(description = "메시지 완료 렌더링 제어 코드; 표시 문구 아님", allowableValues = {"COMPLETED"})
        String status,

        @Schema(description = "저장된 마스킹 본문")
        String content
    ) {
        @Override
        public String toString() {
            return "Message[id=" + id + ", conversationId=" + conversationId + ", seq=" + seq + "]";
        }
    }

    /** POST만 확장한다. 기존 고객 메시지 필드는 유지하고 FAQ를 요청한 경우에만 선택 필드가 생긴다. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AppendedMessage(
        @Schema(description = "저장했거나 재생한 고객 메시지 아이디")
        String id,

        @Schema(description = "대화 아이디")
        String conversationId,

        @Schema(description = "메시지 순번")
        long seq,

        @Schema(description = "메시지를 보낸 작성자 코드", allowableValues = {"CUSTOMER"})
        String authorType,

        @Schema(description = "메시지 완료 상태", allowableValues = {"COMPLETED"})
        String status,

        @Schema(description = "저장된 마스킹 본문")
        String content,

        @Schema(description = "현재 AI 상담에서 확인된 게시 FAQ 답변. 그 외에는 생략한다")
        FaqAnswer faqAnswer,

        @Schema(description = "FAQ 답변을 확인하지 못한 AI 상담에서의 고정 안내. 그 외에는 생략한다")
        String faqNotice
    ) {
        @Override
        public String toString() {
            return "AppendedMessage[id=" + id + ", conversationId=" + conversationId + ", seq=" + seq + "]";
        }
    }

    public record FaqAnswer(
        @Schema(description = "AI 답변 아이디")
        String id,

        @Schema(description = "답변의 대화 내 순번")
        long seq,

        @Schema(description = "원본 고객 메시지 아이디")
        String sourceCustomerMessageId,

        @Schema(description = "게시 FAQ에서 저장된 마스킹 본문")
        String content,

        @Schema(description = "근거 문서 아이디")
        String documentId,

        @Schema(description = "근거 문서 리비전 번호")
        int revisionNumber
    ) {
        @Override
        public String toString() {
            return "FaqAnswer[id=" + id + ", seq=" + seq + "]";
        }
    }

    public record MessagePage(
        @Schema(description = "순번 오름차순 메시지")
        List<Message> messages,

        @Schema(description = "다음 페이지 존재 여부")
        boolean hasNext,

        @Schema(description = "다음 요청 커서")
        long nextCursor,

        @Schema(description = "관측한 마지막 순번")
        long lastSeq
    ) {
        public MessagePage { messages = List.copyOf(messages); }

        @Override
        public String toString() {
            return "MessagePage[count=" + messages.size() + ", nextCursor=" + nextCursor + "]";
        }
    }
}
