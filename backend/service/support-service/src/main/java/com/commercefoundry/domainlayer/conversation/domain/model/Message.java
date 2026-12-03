package com.commercefoundry.domainlayer.conversation.domain.model;

import java.util.Objects;

public record Message(long id, long conversationId, long seq, MessageAuthorType authorType, Long authorMemberId, Long authorGuestSessionId,
                      MessageStatus status, String clientMessageId, String content, Long sourceCustomerMessageId) {
    public Message(long id, long conversationId, long seq, MessageAuthorType authorType, Long authorMemberId, Long authorGuestSessionId,
                   MessageStatus status, String clientMessageId, String content) {
        this(id, conversationId, seq, authorType, authorMemberId, authorGuestSessionId, status, clientMessageId, content, null);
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
        if (!validKey || content == null || content.isBlank() || content.length() > 2000) {
            throw new IllegalArgumentException("Invalid message content or key");
        }
    }

    @Override
    public String toString() {
        return "Message[id=" + id + ", conversationId=" + conversationId + ", seq=" + seq + "]";
    }
}
