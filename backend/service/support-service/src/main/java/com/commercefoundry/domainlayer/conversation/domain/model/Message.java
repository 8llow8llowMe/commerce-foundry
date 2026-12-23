package com.commercefoundry.domainlayer.conversation.domain.model;

import java.util.Objects;

public record Message(long id, long conversationId, long seq, MessageAuthorType authorType, Long authorMemberId, Long authorGuestSessionId,
                      MessageStatus status, String clientMessageId, String content, Long sourceCustomerMessageId,
                      Long knowledgeDocumentId, Integer knowledgeRevisionNumber, boolean shipmentAnswer) {
    public Message(long id, long conversationId, long seq, MessageAuthorType authorType, Long authorMemberId, Long authorGuestSessionId,
                   MessageStatus status, String clientMessageId, String content, Long sourceCustomerMessageId,
                   Long knowledgeDocumentId, Integer knowledgeRevisionNumber) {
        this(id, conversationId, seq, authorType, authorMemberId, authorGuestSessionId, status, clientMessageId, content, sourceCustomerMessageId,
            knowledgeDocumentId, knowledgeRevisionNumber, false);
    }

    public Message(long id, long conversationId, long seq, MessageAuthorType authorType, Long authorMemberId, Long authorGuestSessionId,
                   MessageStatus status, String clientMessageId, String content) {
        this(id, conversationId, seq, authorType, authorMemberId, authorGuestSessionId, status, clientMessageId, content, null, null, null);
    }

    public Message(long id, long conversationId, long seq, MessageAuthorType authorType, Long authorMemberId, Long authorGuestSessionId,
                   MessageStatus status, String clientMessageId, String content, Long sourceCustomerMessageId) {
        this(id, conversationId, seq, authorType, authorMemberId, authorGuestSessionId, status, clientMessageId, content, sourceCustomerMessageId, null, null);
    }

    public Message {
        Objects.requireNonNull(authorType);
        Objects.requireNonNull(status);
        boolean validAuthor = switch (authorType) {
            case CUSTOMER -> (authorMemberId != null) != (authorGuestSessionId != null);
            case AGENT -> authorMemberId != null && authorGuestSessionId == null;
            case AI -> authorMemberId == null && authorGuestSessionId == null;
        };
        if (id <= 0 || conversationId <= 0 || seq <= 0 || !validAuthor
            || authorMemberId != null && authorMemberId <= 0 || authorGuestSessionId != null && authorGuestSessionId <= 0) {
            throw new IllegalArgumentException("Invalid message state");
        }
        boolean validKey = authorType == MessageAuthorType.AI
            ? clientMessageId == null && sourceCustomerMessageId != null && sourceCustomerMessageId > 0
            : sourceCustomerMessageId == null && clientMessageId != null
                && clientMessageId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        boolean validEvidence = knowledgeDocumentId == null && knowledgeRevisionNumber == null
            || authorType == MessageAuthorType.AI && knowledgeDocumentId != null && knowledgeDocumentId > 0
            && knowledgeRevisionNumber != null && knowledgeRevisionNumber > 0;
        boolean validShipmentAnswer = !shipmentAnswer || authorType == MessageAuthorType.AI && knowledgeDocumentId == null;
        if (!validKey || !validEvidence || !validShipmentAnswer || content == null || content.isBlank() || content.length() > 2000) {
            throw new IllegalArgumentException("Invalid message content or key");
        }
    }

    /**
     * 고객에게 공개된 AI 답변인지 — 게시 근거가 있는 답변이거나 회원 대화의 배송 답변이다.
     * 지표의 AI 답변 조건({@code ConversationMetricsRepository.PUBLIC_AI_ANSWER})과 같은 정의다.
     */
    public boolean isPublicAiAnswer(boolean memberConversation) {
        return authorType == MessageAuthorType.AI && status == MessageStatus.COMPLETED
            && (knowledgeDocumentId != null && knowledgeRevisionNumber != null || shipmentAnswer && memberConversation);
    }

    @Override
    public String toString() {
        return "Message[id=" + id + ", conversationId=" + conversationId + ", seq=" + seq + "]";
    }
}
