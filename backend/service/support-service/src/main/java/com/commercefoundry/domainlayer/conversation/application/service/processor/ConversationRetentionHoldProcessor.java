package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionHoldsInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionHoldsInfo.Placed;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRetentionHoldRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.MessageRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReleaseReason;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 대화별 보존 보류 · 해제(#470). 보류 행을 쓰는 곳은 여기뿐이다.
 *
 * <p>쓰기 순서는 <b>대화 행 잠금 → 보류 조회 → 판정 → 저장 → 지운 본문 확인</b>이다. 정리도 같은 대화 행을 잠근 뒤 보류를 다시 읽고 지우므로 둘의 순서가
 * 그 행에서 정해진다 — 보류가 먼저면 정리가 그 대화를 빼고, 정리가 먼저면 보류는 기다렸다가 {@code contentErased=true} 로 알린다.
 * 정리는 묶음 전체를 잠깐 잠그므로 바로 실패하지 않고 기다린다. 대화 행은 잠그기만 하고 바꾸지 않는다.
 */
@Component
@RequiredArgsConstructor
public class ConversationRetentionHoldProcessor {

    /** 잠금 대기를 포함한 상한(초). 그 안에 잠그지 못하면 SUPPORT_012 다. */
    private static final int TIMEOUT_SECONDS = 5;

    private final ConversationRepositoryPort conversations;
    private final ConversationRetentionHoldRepositoryPort holds;
    private final MessageRepositoryPort messages;
    private final SnowflakeIdGenerator ids;
    private final Clock clock;

    /** 보류와 지운 본문을 같은 스냅숏에서 읽는다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ConversationRetentionHoldsInfo get(long conversationId) {
        requireFound(conversations.findById(conversationId));
        return state(conversationId);
    }

    /**
     * READ_COMMITTED 로 고정한다 — 잠금 메서드가 잠그기 전에 대화가 있는지 먼저 조회해서, REPEATABLE_READ 면 기다리는 사이 커밋된 보류 · 삭제가 보이지 않는다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = TIMEOUT_SECONDS)
    public Placed place(long conversationId, ConversationRetentionHoldReason reason, long actorMemberId) {
        requireFound(conversations.findByIdForUpdateWaiting(conversationId));
        Optional<ConversationRetentionHold> active = holds.findByConversationId(conversationId).stream().filter(ConversationRetentionHold::active).findFirst();
        if (active.isEmpty()) {
            holds.saveAndFlush(ConversationRetentionHold.place(ids.generateId(), conversationId, reason, actorMemberId, clock.instant()));
        } else if (active.get().reason() != reason) {
            throw new ConversationException(ConversationErrorCode.RETENTION_HOLD_CONFLICT);
        }
        return new Placed(state(conversationId), active.isEmpty());
    }

    /** 보류 아이디로 푼다 — 화면을 연 뒤 다른 운영자가 새로 건 보류를 풀지 않는다. 격리 수준의 까닭은 {@link #place} 와 같다. */
    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = TIMEOUT_SECONDS)
    public ConversationRetentionHoldsInfo release(long conversationId, long holdId, ConversationRetentionHoldReleaseReason reason, long actorMemberId) {
        requireFound(conversations.findByIdForUpdateWaiting(conversationId));
        ConversationRetentionHold hold = holds.findByConversationId(conversationId).stream().filter(candidate -> candidate.id() == holdId).findFirst()
            .orElseThrow(() -> new ConversationException(ConversationErrorCode.RETENTION_HOLD_NOT_FOUND));
        if (hold.active()) {
            holds.saveAndFlush(hold.release(reason, actorMemberId, clock.instant()));
        } else if (hold.release().reason() != reason) {
            throw new ConversationException(ConversationErrorCode.RETENTION_HOLD_CONFLICT);
        }
        return state(conversationId);
    }

    private ConversationRetentionHoldsInfo state(long conversationId) {
        return new ConversationRetentionHoldsInfo(conversationId, messages.existsErasedContent(conversationId), holds.findByConversationId(conversationId));
    }

    private static void requireFound(Optional<Conversation> conversation) {
        if (conversation.isEmpty()) {
            throw new ConversationException(ConversationErrorCode.NOT_FOUND);
        }
    }
}
