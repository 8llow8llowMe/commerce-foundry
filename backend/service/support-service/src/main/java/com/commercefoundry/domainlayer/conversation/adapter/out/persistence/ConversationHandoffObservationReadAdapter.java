package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationHandoffObservationReadPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.WaitingHandoffQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ConversationHandoffObservationReadAdapter implements ConversationHandoffObservationReadPort {
    private final ConversationRepository conversationRepository;

    @Override
    public List<WaitingHandoffQueryResult> findWaitingRequestedAtOrBefore(Instant requestedAtOrBefore, int limit) {
        return conversationRepository.findHandoffWaitingRows(ConversationStatus.WAITING_AGENT, requestedAtOrBefore, Limit.of(limit)).stream()
            .map(row -> new WaitingHandoffQueryResult(row.getConversationId(), row.getHandoffRequestedAt()))
            .toList();
    }
}
