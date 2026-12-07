package com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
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
        long lastSeq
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
