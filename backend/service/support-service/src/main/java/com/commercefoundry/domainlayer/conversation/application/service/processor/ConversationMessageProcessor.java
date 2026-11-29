package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessagePageInfo;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.MessageRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.Objects;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ConversationMessageProcessor {
    private final ConversationRepositoryPort conversations;
    private final MessageRepositoryPort messages;
    private final MessageContentPolicy contentPolicy;
    private final SnowflakeIdGenerator ids;

    public MessagePageInfo getForMember(long id, long memberId, long afterSeq, int size) {
        if (memberId <= 0) {
            throw new ConversationException(ConversationErrorCode.INVALID_OWNER);
        }
        long lastSeq = conversations.findLastSeqByIdAndMemberId(id, memberId)
            .orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
        return page(id, afterSeq, size, lastSeq);
    }

    public MessagePageInfo getForGuest(long id, GuestSessionIdentity guest, long afterSeq, int size) {
        long lastSeq = conversations.findLastSeqByIdAndGuestSessionId(id, guest.id())
            .orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
        return page(id, afterSeq, size, lastSeq);
    }

    private MessagePageInfo page(long id, long afterSeq, int size, long lastSeq) {
        if (afterSeq < 0 || afterSeq > lastSeq) {
            throw new ConversationException(ConversationErrorCode.INVALID_MESSAGE_CURSOR);
        }
        if (size < 1 || size > 100) {
            throw new ConversationException(ConversationErrorCode.INVALID_MESSAGE_PAGE_SIZE);
        }
        if (afterSeq == lastSeq) {
            return new MessagePageInfo(java.util.List.of(), false, afterSeq, lastSeq);
        }
        var found = messages.findByConversationIdAndSequenceRange(id, afterSeq, lastSeq, size + 1);
        boolean hasNext = found.size() > size;
        var items = found.stream().limit(size).map(MessageInfo::from).toList();
        long nextCursor = items.isEmpty() ? afterSeq : items.getLast().seq();
        return new MessagePageInfo(items, hasNext, nextCursor, lastSeq);
    }

    public MessageInfo appendForMember(long id, long memberId, String key, String raw) {
        if (memberId <= 0) {
            throw new ConversationException(ConversationErrorCode.INVALID_OWNER);
        }
        Conversation conversation = conversations.findByIdAndMemberIdForUpdate(id, memberId)
            .orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
        return append(conversation, key, raw);
    }

    public MessageInfo appendForGuest(long id, GuestSessionIdentity guest, String key, String raw) {
        Conversation conversation = conversations.findByIdAndGuestSessionIdForUpdate(id, guest.id())
            .orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
        return append(conversation, key, raw);
    }

    /** 어드민 상담 메시지 읽기 — 소유자 제한 없이 고객 쪽과 같은 커서 규칙. 호출자(어드민 Processor)의 읽기 트랜잭션에 참여한다. */
    public MessagePageInfo getForAdmin(long id, long afterSeq, int size) {
        Conversation conversation = conversations.findById(id).orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
        return page(id, afterSeq, size, conversation.lastSeq());
    }

    /**
     * 담당 상담원 메시지 저장 또는 재생(#471 A3). 대화 행을 고객 쓰기와 같은 NOWAIT 로 잠근다.
     * 같은 상담원의 같은 키는 상태와 무관하게 재생하고, 새 키는 HUMAN_ACTIVE 이고 본인이 담당일 때만 쓴다(그 밖 409 SUPPORT_023).
     */
    public MessageInfo appendForAgent(long id, long agentMemberId, String key, String raw) {
        Conversation conversation = conversations.findByIdForUpdate(id).orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
        return append(conversation, key, raw, MessageAuthorType.AGENT, agentMemberId, null,
            current -> current.status() == ConversationStatus.HUMAN_ACTIVE && Objects.equals(current.assigneeMemberId(), agentMemberId),
            ConversationErrorCode.NOT_ASSIGNEE);
    }

    private MessageInfo append(Conversation conversation, String key, String raw) {
        // 비회원 이관 플래그는 진입(이관 요청)만 막는다. 이미 이관된 대화는 회원 · 비회원 소유자 모두 계속 쓴다(#471)
        return append(conversation, key, raw, MessageAuthorType.CUSTOMER, conversation.memberId(), conversation.guestSessionId(),
            current -> current.status() == ConversationStatus.AI_ACTIVE || current.status() == ConversationStatus.WAITING_AGENT
                || current.status() == ConversationStatus.HUMAN_ACTIVE,
            ConversationErrorCode.MESSAGE_STATE_UNAVAILABLE);
    }

    private MessageInfo append(Conversation conversation, String key, String raw, MessageAuthorType authorType, Long authorMemberId,
                               Long authorGuestSessionId, Predicate<Conversation> writable, ConversationErrorCode unavailable) {
        contentPolicy.validateKey(key);
        String content = contentPolicy.canonicalize(raw);
        var existing = messages.findByConversationIdAndClientMessageId(conversation.id(), key);
        if (existing.isPresent()) {
            Message found = existing.get();
            // 같은 키라도 다른 작성자(고객 ↔ 상담원)의 메시지는 재생하지 않는다
            if (!found.content().equals(content) || found.authorType() != authorType || !Objects.equals(found.authorMemberId(), authorMemberId)
                || !Objects.equals(found.authorGuestSessionId(), authorGuestSessionId)) {
                throw new ConversationException(ConversationErrorCode.MESSAGE_CONFLICT);
            }
            return MessageInfo.from(found);
        }
        if (!writable.test(conversation)) {
            throw new ConversationException(unavailable);
        }
        Conversation advanced;
        try {
            advanced = conversation.advanceSequence();
        } catch (ArithmeticException exception) {
            throw new ConversationException(ConversationErrorCode.SEQUENCE_EXHAUSTED);
        }
        conversations.saveAndFlush(advanced);
        Message message = new Message(ids.generateId(), conversation.id(), advanced.lastSeq(), authorType, authorMemberId, authorGuestSessionId,
            MessageStatus.COMPLETED, key, content);
        return MessageInfo.from(messages.insertAndFlush(message));
    }
}
