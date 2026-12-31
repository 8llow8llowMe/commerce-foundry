package com.commercefoundry.domainlayer.conversation.domain.model;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 상담 실시간 이벤트 (#470 PR-1a) — 커밋된 사실만 담는다. 본문은 <b>저장된 마스킹 본문</b>이다(원문 아님).
 *
 * <p>예외는 AI 답변의 문장 조각({@link Type#ANSWER_DELTA})과 그 폐기({@link Type#ANSWER_DISCARDED})다(#222). 저장하지 않는 임시 표시이고 {@code messageId} ·
 * {@code seq} 는 답변이 아니라 <b>원본 고객 메시지</b>의 것이다. 조각 번호는 {@code content} 앞에 {@code "번호:"} 로 붙인다 — 구성요소를 늘리면 배포 중인
 * 이전 인스턴스가 다른 이벤트까지 읽지 못할 수 있다(모르는 유형은 그 이벤트만 버린다). 꺼낼 때는 {@link #deltaIndex()} · {@link #deltaText()} 를 쓴다.
 *
 * @param seq 메시지면 그 순번, 상태 변경이면 그때 대화의 마지막 순번, 조각 · 폐기면 원본 고객 메시지의 순번
 * @param messageId 메시지 이벤트면 그 메시지, 조각 · 폐기면 원본 고객 메시지
 * @param authorType 메시지 이벤트일 때만
 * @param messageStatus 메시지 이벤트일 때만
 * @param content 메시지 이벤트면 마스킹 저장값, 조각이면 {@code "번호:문장"}
 * @param conversationStatus 상태 변경 이벤트일 때만
 */
public record ConversationStreamEvent(Type type, long conversationId, long seq, Long messageId, MessageAuthorType authorType, MessageStatus messageStatus,
                                      String content, ConversationStatus conversationStatus) {

    /** 조각 번호(0부터)와 문장. 문장에는 줄바꿈이 있을 수 있다. */
    private static final Pattern DELTA = Pattern.compile("(?:0|[1-9]\\d{0,3}):.+", Pattern.DOTALL);

    public ConversationStreamEvent {
        Objects.requireNonNull(type, "type");
        if (type == Type.ANSWER_DELTA && (messageId == null || content == null || !DELTA.matcher(content).matches())
            || type == Type.ANSWER_DISCARDED && messageId == null) {
            throw new IllegalArgumentException("Malformed answer stream event");
        }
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

    public static ConversationStreamEvent catalogAnswerCreated(long conversationId, long messageId, long seq, MessageStatus status, String content) {
        return new ConversationStreamEvent(Type.CATALOG_ANSWER_CREATED, conversationId, seq, messageId, MessageAuthorType.AI, status, content, null);
    }

    public static ConversationStreamEvent statusChanged(long conversationId, ConversationStatus status, long lastSeq) {
        return new ConversationStreamEvent(Type.CONVERSATION_STATUS_CHANGED, conversationId, lastSeq, null, null, null, null, status);
    }

    /** @param sourceSeq 원본 고객 메시지의 순번 @param index 이 답변의 조각 번호(0부터 연속) @param sentence 검사를 통과한 문장 */
    public static ConversationStreamEvent answerDelta(long conversationId, long sourceCustomerMessageId, long sourceSeq, int index, String sentence) {
        return new ConversationStreamEvent(Type.ANSWER_DELTA, conversationId, sourceSeq, sourceCustomerMessageId, null, null, index + ":" + sentence, null);
    }

    public static ConversationStreamEvent answerDiscarded(long conversationId, long sourceCustomerMessageId, long sourceSeq) {
        return new ConversationStreamEvent(Type.ANSWER_DISCARDED, conversationId, sourceSeq, sourceCustomerMessageId, null, null, null, null);
    }

    /** {@link Type#ANSWER_DELTA} 의 조각 번호. */
    public int deltaIndex() {
        return Integer.parseInt(content.substring(0, content.indexOf(':')));
    }

    /** {@link Type#ANSWER_DELTA} 의 문장. */
    public String deltaText() {
        return content.substring(content.indexOf(':') + 1);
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
        /** 공개 상품 · 사이즈표 근거가 저장된 답변 전용 내부 이벤트(#222). 외부 프레임은 {@code message.created}와 같고 비회원에게도 보낸다. */
        CATALOG_ANSWER_CREATED,
        /** 프레임 {@code conversation.status.changed} */
        CONVERSATION_STATUS_CHANGED,
        /** 저장 전에 먼저 보내는 AI 답변의 한 문장(#222). 프레임 {@code answer.delta}. 저장하지 않고 순번 커서와 무관하다. */
        ANSWER_DELTA,
        /** 먼저 보낸 문장을 거둔다(#222). 프레임 {@code answer.discarded}. */
        ANSWER_DISCARDED
    }
}
