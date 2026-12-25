package com.commercefoundry.domainlayer.conversation.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.MessagePageInfo;
import com.commercefoundry.domainlayer.conversation.application.model.MessageAudience;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationStreamTicketPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationChannel;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import com.commercefoundry.global.properties.SupportStreamProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class ConversationStreamProcessorTest {

    private static final long CONVERSATION = 11L;
    private static final long MEMBER = 7L;
    private static final ConversationInfo OPEN = new ConversationInfo(CONVERSATION, ConversationLocale.KO, ConversationChannel.WEB,
        ConversationStatus.HUMAN_ACTIVE, 3);

    private final ConversationProcessor conversations = mock(ConversationProcessor.class);
    private final ConversationMessageProcessor messages = mock(ConversationMessageProcessor.class);
    private final ConversationStreamTicketPort tickets = mock(ConversationStreamTicketPort.class);
    private final ConversationEventPublishPort events = mock(ConversationEventPublishPort.class);
    private final ConversationStreamProcessor processor = processor(new SupportStreamProperties(null, null, null, null, null, null, null));

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void issuedTicketsAreUnguessable43CharacterTokensStoredWithConfiguredTtl() {
        ConversationStreamGrant grant = ConversationStreamGrant.member(CONVERSATION, MEMBER);
        Set<String> issued = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            issued.add(processor.issue(grant));
        }
        assertThat(issued).hasSize(20).allSatisfy(ticket -> assertThat(ticket).matches("[A-Za-z0-9_-]{43}"));
        verify(tickets, org.mockito.Mockito.times(20)).save(anyString(), eq(grant), eq(Duration.ofSeconds(60)));
    }

    @Test
    void consumeRejectsMalformedTicketsWithoutTouchingRedisAndDelegatesValidOnes() {
        for (String bad : new String[] {null, "", "short", "a".repeat(44), "a".repeat(42) + "+", "a".repeat(42) + "="}) {
            assertThat(processor.consume(bad)).isEmpty();
        }
        verifyNoInteractions(tickets);

        String ticket = "A".repeat(43);
        ConversationStreamGrant grant = ConversationStreamGrant.member(CONVERSATION, MEMBER);
        when(tickets.consume(ticket)).thenReturn(Optional.of(grant)).thenReturn(Optional.empty());
        assertThat(processor.consume(ticket)).contains(grant);
        assertThat(processor.consume(ticket)).as("1회용").isEmpty();
    }

    @Test
    void snapshotWalksPagesFromCursorAndRechecksMemberOwnership() {
        ConversationInfo upperBound = detail(104);
        when(conversations.getForMember(CONVERSATION, MEMBER)).thenReturn(upperBound);
        when(messages.readOwnedPage(upperBound, 2, 100, MessageAudience.MEMBER)).thenReturn(page(3, 102, true, 102));
        when(messages.readOwnedPage(upperBound, 102, 100, MessageAudience.MEMBER)).thenReturn(page(103, 104, false, 104));

        var snapshot = processor.snapshot(ConversationStreamGrant.member(CONVERSATION, MEMBER), 2);

        assertThat(snapshot.conversation()).isEqualTo(upperBound);
        assertThat(snapshot.messages()).extracting(MessageInfo::seq).containsExactlyElementsOf(LongStream.rangeClosed(3, 104).boxed().toList());
        assertThat(snapshot.truncated()).isFalse();
        verify(conversations, never()).getForGuest(anyLong(), any());
    }

    @Test
    void snapshotStopsAtConfiguredCapAndMarksTruncated() {
        ConversationStreamProcessor capped = processor(new SupportStreamProperties(null, null, null, null, null, 150, null));
        ConversationInfo upperBound = detail(210);
        when(conversations.getForMember(CONVERSATION, MEMBER)).thenReturn(upperBound);
        when(messages.readOwnedPage(upperBound, 0, 100, MessageAudience.MEMBER)).thenReturn(page(1, 100, true, 100));
        when(messages.readOwnedPage(upperBound, 100, 100, MessageAudience.MEMBER)).thenReturn(page(101, 200, true, 200));

        var snapshot = capped.snapshot(ConversationStreamGrant.member(CONVERSATION, MEMBER), -5);

        assertThat(snapshot.messages()).hasSize(150);
        assertThat(snapshot.messages().getLast().seq()).isEqualTo(150);
        assertThat(snapshot.truncated()).isTrue();
        verify(messages, never()).readOwnedPage(upperBound, 200, 100, MessageAudience.MEMBER);
    }

    @Test
    void guestSnapshotUsesGuestIdentityFromTicketGrant() {
        Instant expires = Instant.parse("2026-11-30T00:00:00Z");
        GuestSessionIdentity guest = new GuestSessionIdentity(55L, expires);
        when(conversations.getForGuest(CONVERSATION, guest)).thenReturn(OPEN);
        when(messages.readOwnedPage(OPEN, 0, 100, MessageAudience.GUEST)).thenReturn(page(1, 3, false, 3));

        var snapshot = processor.snapshot(ConversationStreamGrant.guest(CONVERSATION, 55L, expires), 0);

        assertThat(snapshot.messages()).hasSize(3);
        verify(conversations, never()).getForMember(anyLong(), anyLong());
    }

    @Test
    void publishWaitsForCommitAndIsDroppedOnRollback() {
        ConversationStreamEvent event = ConversationStreamProcessor.statusChanged(OPEN);

        TransactionSynchronizationManager.initSynchronization();
        processor.publishAfterCommit(event);
        verifyNoInteractions(events);
        List<TransactionSynchronization> registered = TransactionSynchronizationManager.getSynchronizations();
        registered.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        verifyNoInteractions(events);
        registered.forEach(TransactionSynchronization::afterCommit);
        verify(events).publish(event);
        TransactionSynchronizationManager.clearSynchronization();

        ConversationStreamEvent direct = ConversationStreamProcessor.statusChanged(OPEN);
        processor.publishAfterCommit(direct);
        verify(events, org.mockito.Mockito.times(2)).publish(event);
    }

    @Test
    void messageEventCarriesStoredMaskedContentOnly() {
        MessageInfo stored = new MessageInfo(500L, CONVERSATION, 4, MessageAuthorType.CUSTOMER, MessageStatus.COMPLETED, "전화 010-****-****");
        ConversationStreamEvent event = ConversationStreamProcessor.messageCreated(stored);
        assertThat(event.content()).isEqualTo("전화 010-****-****");
        assertThat(event.seq()).isEqualTo(4);
        assertThat(event.toString()).doesNotContain("010");

        ArgumentCaptor<ConversationStreamEvent> captor = ArgumentCaptor.forClass(ConversationStreamEvent.class);
        processor.publishAfterCommit(event);
        verify(events).publish(captor.capture());
        assertThat(captor.getValue().messageId()).isEqualTo(500L);
    }

    private ConversationStreamProcessor processor(SupportStreamProperties properties) {
        return new ConversationStreamProcessor(conversations, messages, tickets, events, properties);
    }

    private static ConversationInfo detail(long lastSeq) {
        return new ConversationInfo(CONVERSATION, ConversationLocale.KO, ConversationChannel.WEB, ConversationStatus.HUMAN_ACTIVE, lastSeq);
    }

    private static MessagePageInfo page(long fromSeq, long toSeq, boolean hasNext, long nextCursor) {
        List<MessageInfo> list = new ArrayList<>();
        for (long seq = fromSeq; seq <= toSeq; seq++) {
            list.add(new MessageInfo(1000 + seq, CONVERSATION, seq, MessageAuthorType.CUSTOMER, MessageStatus.COMPLETED, "m" + seq));
        }
        return new MessagePageInfo(list, hasNext, nextCursor, toSeq);
    }
}
