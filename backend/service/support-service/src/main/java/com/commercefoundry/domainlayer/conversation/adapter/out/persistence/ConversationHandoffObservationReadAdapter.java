package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository.HandoffWaitingRow;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffObservationCursor;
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

    /** 커서 유무로 쿼리를 나눈다 — {@code :cursor is null or ...} 한 문장은 PostgreSQL 일반 계획에서 인덱스 범위 하한을 잃는다. */
    @Override
    public List<WaitingHandoffQueryResult> findWaitingRequestedAtOrBefore(Instant requestedAtOrBefore, HandoffObservationCursor after, int limit) {
        List<HandoffWaitingRow> rows = after == null
            ? conversationRepository.findHandoffWaitingRows(ConversationStatus.WAITING_AGENT, requestedAtOrBefore, Limit.of(limit))
            : conversationRepository.findHandoffWaitingRowsAfter(ConversationStatus.WAITING_AGENT, requestedAtOrBefore,
                after.handoffRequestedAt(), after.conversationId(), Limit.of(limit));
        return rows.stream()
            .map(row -> new WaitingHandoffQueryResult(row.getConversationId(), row.getHandoffRequestedAt()))
            .toList();
    }
}
