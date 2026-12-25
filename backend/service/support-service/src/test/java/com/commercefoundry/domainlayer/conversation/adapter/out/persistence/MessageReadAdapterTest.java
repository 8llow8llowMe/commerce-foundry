package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.mapper.ConversationMapper;
import com.commercefoundry.domainlayer.conversation.application.mapper.MessageMapper;
import com.commercefoundry.domainlayer.conversation.application.model.MessageAudience;
import jakarta.persistence.EntityManager;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;

class MessageReadAdapterTest {
    @ParameterizedTest
    @CsvSource({"MEMBER, true, true", "GUEST, true, false", "STAFF, false, false"})
    void audienceDecidesWhichAiAnswersAreReadAndPageLimitIsAppliedWithoutCount(MessageAudience audience, boolean faq, boolean shipment) {
        var repository = mock(MessageRepository.class);
        var adapter = new MessageRepositoryAdapter(repository, mock(MessageMapper.class));
        var pageable = ArgumentCaptor.forClass(Pageable.class);
        assertThat(adapter.findByConversationIdAndSequenceRange(1, 7, 20, audience, 101)).isEmpty();
        verify(repository).findByConversationIdAndSequenceRange(eq(1L), eq(7L), eq(20L), eq(faq), eq(shipment), pageable.capture());
        assertThat(pageable.getValue().getOffset()).isZero();
        assertThat(pageable.getValue().getPageSize()).isEqualTo(101);
        org.mockito.Mockito.verifyNoMoreInteractions(repository);
    }

    @Test
    void scalarProjectionDistinguishesEmptyConversationFromAbsentOwner() {
        var repository = mock(ConversationRepository.class);
        var adapter = new ConversationRepositoryAdapter(repository, mock(ConversationMapper.class), mock(EntityManager.class));
        when(repository.findLastSeqByIdAndMemberId(1, 11)).thenReturn(Optional.of(0L));
        when(repository.findLastSeqByIdAndGuestSessionId(1, 12)).thenReturn(Optional.empty());
        assertThat(adapter.findLastSeqByIdAndMemberId(1, 11)).contains(0L);
        assertThat(adapter.findLastSeqByIdAndGuestSessionId(1, 12)).isEmpty();
        verify(repository).findLastSeqByIdAndMemberId(1, 11);
        verify(repository).findLastSeqByIdAndGuestSessionId(1, 12);
        org.mockito.Mockito.verifyNoMoreInteractions(repository);
    }
}
