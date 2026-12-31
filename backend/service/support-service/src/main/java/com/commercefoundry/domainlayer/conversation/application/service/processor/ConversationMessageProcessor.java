package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.AiMessageStoredInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessagePageInfo;
import com.commercefoundry.domainlayer.conversation.application.model.MessageAudience;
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
import java.util.Optional;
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
        return page(id, afterSeq, size, lastSeq, MessageAudience.MEMBER);
    }

    public MessagePageInfo getForGuest(long id, GuestSessionIdentity guest, long afterSeq, int size) {
        long lastSeq = conversations.findLastSeqByIdAndGuestSessionId(id, guest.id())
            .orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
        return page(id, afterSeq, size, lastSeq, MessageAudience.GUEST);
    }

    // Streams reuse the customer filters with the upper bound from the owner-checked conversation.
    MessagePageInfo readOwnedPage(ConversationInfo conversation, long afterSeq, int size, MessageAudience audience) {
        return page(conversation.id(), afterSeq, size, conversation.lastSeq(), audience);
    }

    private MessagePageInfo page(long id, long afterSeq, int size, long lastSeq, MessageAudience audience) {
        if (afterSeq < 0 || afterSeq > lastSeq) {
            throw new ConversationException(ConversationErrorCode.INVALID_MESSAGE_CURSOR);
        }
        if (size < 1 || size > 100) {
            throw new ConversationException(ConversationErrorCode.INVALID_MESSAGE_PAGE_SIZE);
        }
        if (afterSeq == lastSeq) {
            return new MessagePageInfo(java.util.List.of(), false, afterSeq, lastSeq);
        }
        var found = messages.findByConversationIdAndSequenceRange(id, afterSeq, lastSeq, audience, size + 1);
        boolean hasNext = found.size() > size;
        var items = found.stream().limit(size).map(MessageInfo::from).toList();
        long nextCursor = items.isEmpty() ? afterSeq : items.getLast().seq();
        return new MessagePageInfo(items, hasNext, nextCursor, lastSeq);
    }

    public MessageInfo appendForMember(long id, long memberId, String key, String raw) {
        return appendTrackedForMember(id, memberId, key, raw).message();
    }

    public MessageAppendInfo appendTrackedForMember(long id, long memberId, String key, String raw) {
        return append(lockForMember(id, memberId), key, raw);
    }

    public MessageInfo appendForGuest(long id, GuestSessionIdentity guest, String key, String raw) {
        return appendTrackedForGuest(id, guest, key, raw).message();
    }

    public MessageAppendInfo appendTrackedForGuest(long id, GuestSessionIdentity guest, String key, String raw) {
        return append(lockForGuest(id, guest), key, raw);
    }

    public AiMessageStoredInfo appendAiForMember(long id, long memberId, long sourceCustomerMessageId, String raw) {
        return appendAi(lockForMember(id, memberId), sourceCustomerMessageId, raw);
    }

    public AiMessageStoredInfo appendAiForGuest(long id, GuestSessionIdentity guest, long sourceCustomerMessageId, String raw) {
        return appendAi(lockForGuest(id, guest), sourceCustomerMessageId, raw);
    }

    public boolean isAiMessageInConversation(long id, long messageId) {
        return messages.existsByIdAndConversationIdAndAuthorType(messageId, id, MessageAuthorType.AI);
    }

    public Conversation lockForMember(long id, long memberId) {
        if (memberId <= 0) {
            throw new ConversationException(ConversationErrorCode.INVALID_OWNER);
        }
        return conversations.findByIdAndMemberIdForUpdate(id, memberId)
            .orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
    }

    public Conversation lockForGuest(long id, GuestSessionIdentity guest) {
        return conversations.findByIdAndGuestSessionIdForUpdate(id, guest.id())
            .orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
    }

    private AiMessageStoredInfo appendAi(Conversation conversation, long sourceCustomerMessageId, String raw) {
        // #471의 이관과 같은 대화 행 잠금 안에서 판정한다. 수락 뒤에는 저장된 결과의 재생도 거절한다.
        if (conversation.status() != ConversationStatus.AI_ACTIVE) {
            throw new ConversationException(ConversationErrorCode.MESSAGE_STATE_UNAVAILABLE);
        }
        findSource(conversation, sourceCustomerMessageId)
            .orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
        String content = contentPolicy.canonicalize(raw);
        var existing = messages.findByConversationIdAndSourceCustomerMessageId(conversation.id(), sourceCustomerMessageId);
        if (existing.isPresent()) {
            Message found = existing.get();
            if (!found.content().equals(content)) {
                throw new ConversationException(ConversationErrorCode.MESSAGE_CONFLICT);
            }
            return AiMessageStoredInfo.from(found);
        }
        return AiMessageStoredInfo.from(storeAi(conversation, sourceCustomerMessageId, content, null, null));
    }

    public Optional<Message> findSource(Conversation conversation, long sourceId) {
        return messages.findByIdAndConversationIdAndAuthorType(sourceId, conversation.id(), MessageAuthorType.CUSTOMER)
            .filter(source -> Objects.equals(source.authorMemberId(), conversation.memberId())
                && Objects.equals(source.authorGuestSessionId(), conversation.guestSessionId()));
    }

    public Optional<Message> findStoredAi(long conversationId, long sourceId) {
        return messages.findByConversationIdAndSourceCustomerMessageId(conversationId, sourceId);
    }

    public Message storeGroundedAi(Conversation conversation, long sourceId, String publishedBody, long documentId, int revisionNumber) {
        return storeAi(conversation, sourceId, contentPolicy.canonicalize(publishedBody), documentId, revisionNumber);
    }

    public MessageInfo storeShipmentAnswer(Conversation conversation, long sourceId, String fixedAnswer) {
        return MessageInfo.from(storeAi(conversation, sourceId, contentPolicy.canonicalize(fixedAnswer), null, null, true, null, null));
    }

    /** 공개 상품 · 사이즈표 근거 답변(#222). 호출자가 같은 트랜잭션에서 잠근 최신 턴에만 부른다. */
    public MessageInfo storeCatalogAnswer(Conversation conversation, long sourceId, String fixedAnswer, String catalogSourceId, String evidenceHash) {
        return MessageInfo.from(storeAi(conversation, sourceId, contentPolicy.canonicalize(fixedAnswer), null, null, false, catalogSourceId, evidenceHash));
    }

    public boolean canStoreGroundedAi(String publishedBody) {
        try {
            contentPolicy.canonicalize(publishedBody);
            return true;
        } catch (ConversationException invalidContent) {
            return false;
        }
    }

    private Message storeAi(Conversation conversation, long sourceId, String canonicalContent, Long documentId, Integer revisionNumber) {
        return storeAi(conversation, sourceId, canonicalContent, documentId, revisionNumber, false, null, null);
    }

    private Message storeAi(Conversation conversation, long sourceId, String canonicalContent, Long documentId, Integer revisionNumber,
                            boolean shipmentAnswer, String catalogSourceId, String catalogEvidenceHash) {
        Conversation advanced = advanceSequence(conversation);
        Message message = new Message(ids.generateId(), conversation.id(), advanced.lastSeq(), MessageAuthorType.AI, null, null,
            MessageStatus.COMPLETED, null, canonicalContent, sourceId, documentId, revisionNumber, shipmentAnswer,
            catalogSourceId, catalogEvidenceHash);
        return messages.insertAndFlush(message);
    }

    /** 어드민 상담 메시지 읽기 — 소유자 제한 없이 고객 쪽과 같은 커서 규칙. 호출자(어드민 Processor)의 읽기 트랜잭션에 참여한다. */
    public MessagePageInfo getForAdmin(long id, long afterSeq, int size) {
        Conversation conversation = conversations.findById(id).orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
        return page(id, afterSeq, size, conversation.lastSeq(), MessageAudience.STAFF);
    }

    /**
     * 담당 상담원 메시지 저장 또는 재생(#471 A3). 대화 행을 고객 쓰기와 같은 NOWAIT 로 잠근다.
     * 같은 상담원의 같은 키는 상태와 무관하게 재생하고, 새 키는 HUMAN_ACTIVE 이고 본인이 담당일 때만 쓴다(그 밖 409 SUPPORT_023).
     */
    public MessageInfo appendForAgent(long id, long agentMemberId, String key, String raw) {
        Conversation conversation = conversations.findByIdForUpdate(id).orElseThrow(() -> new ConversationException(ConversationErrorCode.NOT_FOUND));
        return append(conversation, key, raw, MessageAuthorType.AGENT, agentMemberId, null,
            current -> current.status() == ConversationStatus.HUMAN_ACTIVE && Objects.equals(current.assigneeMemberId(), agentMemberId),
            ConversationErrorCode.NOT_ASSIGNEE).message();
    }

    private MessageAppendInfo append(Conversation conversation, String key, String raw) {
        // 비회원 이관 플래그는 진입(이관 요청)만 막는다. 이미 이관된 대화는 회원 · 비회원 소유자 모두 계속 쓴다(#471)
        return append(conversation, key, raw, MessageAuthorType.CUSTOMER, conversation.memberId(), conversation.guestSessionId(),
            current -> current.status() == ConversationStatus.AI_ACTIVE || current.status() == ConversationStatus.WAITING_AGENT
                || current.status() == ConversationStatus.HUMAN_ACTIVE,
            ConversationErrorCode.MESSAGE_STATE_UNAVAILABLE);
    }

    private MessageAppendInfo append(Conversation conversation, String key, String raw, MessageAuthorType authorType, Long authorMemberId,
                               Long authorGuestSessionId, Predicate<Conversation> writable, ConversationErrorCode unavailable) {
        contentPolicy.validateKey(key);
        contentPolicy.validateRaw(raw);
        var existing = messages.findByConversationIdAndClientMessageId(conversation.id(), key);
        if (existing.isPresent()) {
            Message found = existing.get();
            // 같은 키라도 다른 작성자(고객 ↔ 상담원)의 메시지는 재생하지 않는다
            if (!contentPolicy.matchesStored(raw, found.content()) || found.authorType() != authorType || !Objects.equals(found.authorMemberId(), authorMemberId)
                || !Objects.equals(found.authorGuestSessionId(), authorGuestSessionId)) {
                throw new ConversationException(ConversationErrorCode.MESSAGE_CONFLICT);
            }
            // 재생 판정은 마스킹된 본문을 비교하므로 원문이 처음과 다를 수 있다. 재생은 이관 · 자동 답변을 다시 열지 않으므로 원문 판정을 싣지 않는다(#471)
            return new MessageAppendInfo(MessageInfo.from(found), false, conversation.version(), false);
        }
        String content = contentPolicy.canonicalizeAuthored(raw);
        if (!writable.test(conversation)) {
            throw new ConversationException(unavailable);
        }
        // 민감 정보 판정은 새로 저장하는 고객 메시지의 마스킹 전 원문으로 한다(#471) — 결과(참 · 거짓)만 넘기고 원문은 저장 · 로그하지 않는다
        boolean sensitive = authorType == MessageAuthorType.CUSTOMER && InquiryClassifier.containsSensitiveData(raw);
        // 문의 분류(#222)는 순번을 올리는 같은 UPDATE 에 싣는다 — 버전이 한 번만 올라야 자동 답변 턴의 버전 비교가 맞는다
        Conversation advanced = advanceSequence(authorType == MessageAuthorType.CUSTOMER ? recordInquiry(conversation, content, sensitive) : conversation);
        Message message = new Message(ids.generateId(), conversation.id(), advanced.lastSeq(), authorType, authorMemberId, authorGuestSessionId,
            MessageStatus.COMPLETED, key, content);
        return new MessageAppendInfo(MessageInfo.from(messages.insertAndFlush(message)), true, advanced.version(), sensitive);
    }

    private static Conversation recordInquiry(Conversation conversation, String content, boolean sensitive) {
        var inquiry = InquiryClassifier.classify(content, sensitive);
        return conversation.recordInquiry(inquiry.category(), inquiry.urgency());
    }

    private Conversation advanceSequence(Conversation conversation) {
        Conversation advanced;
        try {
            advanced = conversation.advanceSequence();
        } catch (ArithmeticException exception) {
            throw new ConversationException(ConversationErrorCode.SEQUENCE_EXHAUSTED);
        }
        return conversations.saveAndFlush(advanced);
    }
}
