package com.commercefoundry.domainlayer.conversation.domain.model;

import java.util.Objects;

/**
 * 상담 실시간 이벤트 (#470 PR-1a) — 커밋된 사실만 담는다. 본문은 <b>저장된 마스킹 본문</b>이다(원문 아님).
 *
 * @param seq 메시지면 그 순번, 상태 변경이면 그때 대화의 마지막 순번
 * @param messageId 메시지 이벤트일 때만
 * @param authorType 메시지 이벤트일 때만
 * @param messageStatus 메시지 이벤트일 때만
 * @param content 메시지 이벤트일 때만 — 마스킹 저장값
 * @param conversationStatus 상태 변경 이벤트일 때만
 */
public record ConversationStreamEvent(Type type, long conversationId, long seq, Long messageId, MessageAuthorType authorType, MessageStatus messageStatus,
                                      String content, ConversationStatus conversationStatus) {

    public ConversationStreamEvent {
        Objects.requireNonNull(type, "type");
    }

    public static ConversationStreamEvent messageCreated(long conversationId, long messageId, long seq, MessageAuthorType authorType,
                                                         MessageStatus status, String maskedContent) {
        return new ConversationStreamEvent(Type.MESSAGE_CREATED, conversationId, seq, messageId, authorType, status, maskedContent, null);
    }

    public static ConversationStreamEvent shipmentAnswerCreated(long conversationId, long messageId, long seq, MessageStatus status, String content) {
        return new ConversationStreamEvent(Type.SHIPMENT_ANSWER_CREATED, conversationId, seq, messageId, MessageAuthorType.AI, status, content, null);
    }

    public static ConversationStreamEvent faqAnswerCreated(long conversationId, long messageId, long seq, MessageStatus status, String content) {
        return new ConversationStreamEvent(Type.FAQ_ANSWER_CREATED, conversationId, seq, messageId, MessageAuthorType.AI, status, content, null);
    }

    public static ConversationStreamEvent statusChanged(long conversationId, ConversationStatus status, long lastSeq) {
        return new ConversationStreamEvent(Type.CONVERSATION_STATUS_CHANGED, conversationId, lastSeq, null, null, null, null, status);
    }

    /** 본문을 로그 · 예외에 싣지 않는다. */
    @Override
    public String toString() {
        return "ConversationStreamEvent[type=" + type + ", conversationId=" + conversationId + ", seq=" + seq + "]";
    }

    public enum Type {
        /** 프레임 {@code message.created} */
        MESSAGE_CREATED,
        /** 회원의 배송 답변 전용 내부 이벤트. 외부 프레임은 {@code message.created}와 같다. */
        SHIPMENT_ANSWER_CREATED,
        /** 게시 FAQ 근거가 저장된 답변 전용 내부 이벤트(#222). 외부 프레임은 {@code message.created}와 같고 비회원에게도 보낸다. */
        FAQ_ANSWER_CREATED,
        /** 프레임 {@code conversation.status.changed} */
        CONVERSATION_STATUS_CHANGED
    }
}
