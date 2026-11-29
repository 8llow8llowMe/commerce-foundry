package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.application.mapper.ConversationMapper;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEvent;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ConversationEventRepositoryAdapter implements ConversationEventRepositoryPort {
    private final ConversationEventRepository repository;
    private final ConversationMapper mapper;

    @Override
    public void append(long id, ConversationEvent event) {
        repository.saveAndFlush(mapper.toEventEntity(id, event));
    }

    @Override
    public List<ConversationEvent> findByConversationId(long conversationId) {
        return repository.findByConversationIdOrderByIdAsc(conversationId).stream().map(mapper::toEventDomain).toList();
    }
}
