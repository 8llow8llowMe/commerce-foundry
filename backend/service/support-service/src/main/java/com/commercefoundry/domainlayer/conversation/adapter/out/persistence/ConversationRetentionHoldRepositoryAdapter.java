package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRetentionHoldRepository;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.mapper.ConversationRetentionHoldMapper;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRetentionHoldRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold;
import com.commercefoundry.persistence.util.ConstraintViolations;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ConversationRetentionHoldRepositoryAdapter implements ConversationRetentionHoldRepositoryPort {
    private final ConversationRetentionHoldRepository repository;
    private final ConversationRetentionHoldMapper mapper;

    @Override
    public List<ConversationRetentionHold> findByConversationId(long conversationId) {
        return repository.findByConversationIdOrderByIdDesc(conversationId).stream().map(mapper::toDomain).toList();
    }

    @Override
    public ConversationRetentionHold saveAndFlush(ConversationRetentionHold hold) {
        try {
            return mapper.toDomain(repository.saveAndFlush(mapper.toEntity(hold)));
        } catch (OptimisticLockingFailureException exception) {
            throw new ConversationException(ConversationErrorCode.CONCURRENTLY_CHANGED);
        } catch (DataIntegrityViolationException exception) {
            if (ConstraintViolations.violates(exception, "uk_support_conversation_retention_hold_active_conversation_id")) {
                throw new ConversationException(ConversationErrorCode.RETENTION_HOLD_CONFLICT);
            }
            throw exception;
        }
    }
}
