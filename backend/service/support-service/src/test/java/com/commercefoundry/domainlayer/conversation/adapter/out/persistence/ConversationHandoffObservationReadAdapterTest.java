package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository.HandoffWaitingRow;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffObservationCursor;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.WaitingHandoffQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Limit;

/** 커서 유무로 쿼리를 고른다 — 실제 질의는 {@code ConversationHandoffObservationPostgresTest} 가 본다. */
class ConversationHandoffObservationReadAdapterTest {

    private static final Instant CUTOFF = Instant.parse("2026-12-16T09:15:00Z");

    private final ConversationRepository repository = mock(ConversationRepository.class);
    private final ConversationHandoffObservationReadAdapter adapter = new ConversationHandoffObservationReadAdapter(repository);

    @Test
    void firstPageReadsFromTheStartOfTheIndex() {
        when(repository.findHandoffWaitingRows(ConversationStatus.WAITING_AGENT, CUTOFF, Limit.of(11)))
            .thenReturn(List.of(row(7L, "2026-12-16T07:00:00Z")));

        var rows = adapter.findWaitingRequestedAtOrBefore(CUTOFF, null, 11);

        assertThat(rows).containsExactly(new WaitingHandoffQueryResult(7L, Instant.parse("2026-12-16T07:00:00Z")));
        verify(repository).findHandoffWaitingRows(ConversationStatus.WAITING_AGENT, CUTOFF, Limit.of(11));
        verifyNoMoreInteractions(repository);
    }

    @Test
    void nextPageReadsAfterTheCursorKey() {
        var cursor = new HandoffObservationCursor(Instant.parse("2026-12-16T07:00:00.123456789Z"), 7L);
        Instant truncated = Instant.parse("2026-12-16T07:00:00.123456Z");
        when(repository.findHandoffWaitingRowsAfter(ConversationStatus.WAITING_AGENT, CUTOFF, truncated, 7L, Limit.of(3)))
            .thenReturn(List.of(row(8L, "2026-12-16T07:00:00.123456Z"), row(5L, "2026-12-16T08:00:00Z")));

        var rows = adapter.findWaitingRequestedAtOrBefore(CUTOFF, cursor, 3);

        assertThat(rows).containsExactly(
            new WaitingHandoffQueryResult(8L, truncated), new WaitingHandoffQueryResult(5L, Instant.parse("2026-12-16T08:00:00Z")));
        verify(repository).findHandoffWaitingRowsAfter(ConversationStatus.WAITING_AGENT, CUTOFF, truncated, 7L, Limit.of(3));
        verifyNoMoreInteractions(repository);
    }

    private static HandoffWaitingRow row(long id, String requestedAt) {
        return new HandoffWaitingRow() {
            @Override
            public Long getConversationId() {
                return id;
            }

            @Override
            public Instant getHandoffRequestedAt() {
                return Instant.parse(requestedAt);
            }
        };
    }
}
