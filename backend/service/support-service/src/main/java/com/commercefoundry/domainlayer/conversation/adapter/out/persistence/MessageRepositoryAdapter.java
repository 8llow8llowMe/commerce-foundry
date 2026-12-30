package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.mapper.MessageMapper;
import com.commercefoundry.domainlayer.conversation.application.model.MessageAudience;
import com.commercefoundry.domainlayer.conversation.application.port.out.MessageRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.MessageQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.ErasedMessageContent;
import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.persistence.util.ConstraintViolations;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.PageRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class MessageRepositoryAdapter implements MessageRepositoryPort {
    private final MessageRepository repository;
    private final MessageMapper mapper;

    @Override
    public Optional<Message> findByConversationIdAndClientMessageId(long conversationId, String clientMessageId) {
        return repository.findByConversationIdAndClientMessageId(conversationId, clientMessageId).map(mapper::toDomain);
    }

    @Override
    public Optional<Message> findByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType) {
        return repository.findByIdAndConversationIdAndAuthorType(id, conversationId, authorType).map(mapper::toDomain);
    }

    @Override
    public Optional<Message> findByConversationIdAndSourceCustomerMessageId(long conversationId, long sourceCustomerMessageId) {
        return repository.findByConversationIdAndSourceCustomerMessageId(conversationId, sourceCustomerMessageId).map(mapper::toDomain);
    }

    @Override
    public boolean existsByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType) {
        return repository.existsByIdAndConversationIdAndAuthorType(id, conversationId, authorType);
    }

    @Override
    public boolean existsErasedContent(long conversationId) {
        return repository.existsByConversationIdAndContentIn(conversationId, ErasedMessageContent.all());
    }

    @Override
    public List<Message> findByIdsAndAuthorType(Collection<Long> ids, MessageAuthorType authorType) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return repository.findByIdInAndAuthorType(ids, authorType).stream().map(mapper::toDomain).toList();
    }

    @Override
    public List<MessageQueryResult> findByConversationIdAndAuthorTypeInSequenceRange(long conversationId, MessageAuthorType authorType, long afterSeq,
                                                                                    long lastSeq, int limit) {
        return repository.findByConversationIdAndAuthorTypeInSequenceRange(conversationId, authorType, afterSeq, lastSeq, Limit.of(limit)).stream()
            .map(row -> new MessageQueryResult(mapper.toDomain(row), row.getCreatedAt())).toList();
    }

    @Override
    public List<Message> findByConversationIdAndSequenceRange(long conversationId, long afterSeq, long lastSeq,
                                                              MessageAudience audience, int limit) {
        return repository.findByConversationIdAndSequenceRange(conversationId, afterSeq, lastSeq, audience.readsFaqAnswers(),
            audience.readsShipmentAnswers(), PageRequest.of(0, limit)).stream().map(mapper::toDomain).toList();
    }

    @Override
    public Message insertAndFlush(Message message) {
        try {
            return mapper.toDomain(repository.saveAndFlush(mapper.toEntity(message)));
        } catch (DataIntegrityViolationException exception) {
            if (ConstraintViolations.violates(exception, "uk_support_message_conversation_id_seq")
                || ConstraintViolations.violates(exception, "uk_support_message_conversation_id_client_message_id")
                || ConstraintViolations.violates(exception, "uk_support_message_conversation_id_source_customer_message_id")) {
                throw new ConversationException(ConversationErrorCode.MESSAGE_CONFLICT);
            }
            throw exception;
        }
    }
}
