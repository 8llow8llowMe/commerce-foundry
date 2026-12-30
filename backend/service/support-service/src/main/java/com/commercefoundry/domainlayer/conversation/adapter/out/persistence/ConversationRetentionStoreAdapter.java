package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRetentionRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRetentionRepository.CustomerContentRow;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRetentionRepository.LastEndedRow;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRetentionRepository.MessageCountRow;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRetentionStorePort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionCutoffs;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionSubject;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionSubject.AgentTrace;
import com.commercefoundry.domainlayer.conversation.domain.model.ErasedMessageContent;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ConversationRetentionStoreAdapter implements ConversationRetentionStorePort {
    private final ConversationRetentionRepository repository;

    @Override
    public List<Long> findCandidateIds(ConversationRetentionCutoffs cutoffs, long afterConversationId, int limit) {
        return repository.findCandidateIds(afterConversationId, cutoffs.disputeRecord(), cutoffs.memberInquiry(), cutoffs.guestInquiry(),
            ErasedMessageContent.all(), Limit.of(limit));
    }

    @Override
    public List<ConversationRetentionSubject> findSubjects(Collection<Long> conversationIds) {
        return conversationIds.isEmpty() ? List.of() : toSubjects(repository.findByIds(conversationIds));
    }

    @Override
    public List<ConversationRetentionSubject> lockSubjects(Collection<Long> conversationIds) {
        return conversationIds.isEmpty() ? List.of() : toSubjects(repository.tryLockByIds(conversationIds));
    }

    @Override
    public Map<Long, List<String>> findCustomerContents(Collection<Long> conversationIds) {
        if (conversationIds.isEmpty()) {
            return Map.of();
        }
        return repository.findCustomerContents(conversationIds).stream().collect(Collectors.groupingBy(CustomerContentRow::getConversationId,
            Collectors.mapping(CustomerContentRow::getContent, Collectors.toList())));
    }

    @Override
    public int eraseContents(Collection<Long> conversationIds, ConversationLocale locale, Instant erasedAt) {
        return conversationIds.isEmpty() ? 0
            : repository.eraseContents(conversationIds, ErasedMessageContent.forLocale(locale), ErasedMessageContent.all(), erasedAt);
    }

    @Override
    public long countUndated() {
        return repository.countUndated(ErasedMessageContent.all());
    }

    /** 기록 · 보류 · 메시지는 대화 행을 읽은(잠근) 뒤에 읽는다 — READ_COMMITTED 라 잠금을 얻기 직전에 커밋된 전이 · 보류까지 보인다. */
    private List<ConversationRetentionSubject> toSubjects(List<ConversationEntity> conversations) {
        if (conversations.isEmpty()) {
            return List.of();
        }
        List<Long> ids = conversations.stream().map(ConversationEntity::getId).toList();
        Map<Long, Instant> lastEndedAt = repository.findLastEndedAt(ids).stream()
            .collect(Collectors.toMap(LastEndedRow::getConversationId, LastEndedRow::getLastEndedAt));
        Set<Long> handedOff = new HashSet<>(repository.findHandedOffIds(ids));
        Set<Long> held = new HashSet<>(repository.findHeldIds(ids));
        Map<Long, MessageCountRow> messages = repository.countMessages(ids, ErasedMessageContent.all()).stream()
            .collect(Collectors.toMap(MessageCountRow::getConversationId, Function.identity()));
        return conversations.stream().map(conversation -> {
            MessageCountRow counts = messages.get(conversation.getId());
            var agentTrace = new AgentTrace(conversation.getAssigneeMemberId() != null, conversation.getHandoffReason() != null,
                handedOff.contains(conversation.getId()), counts != null && counts.getAgentMessages() > 0);
            return new ConversationRetentionSubject(conversation.getId(), conversation.getMemberId() != null, conversation.getLocale(),
                conversation.getStatus(), conversation.getInquiryCategory(), conversation.getInquiryUrgency(), lastEndedAt.get(conversation.getId()),
                agentTrace, counts == null ? 0 : counts.getRemainingMessages(), held.contains(conversation.getId()));
        }).toList();
    }
}
