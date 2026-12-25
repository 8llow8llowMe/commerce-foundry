package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.presenter.ConversationWebPresenter;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationOpenCommand;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationAdminSummaryInfo;
import com.commercefoundry.domainlayer.conversation.application.mapper.ConversationMapperImpl;
import com.commercefoundry.domainlayer.conversation.application.mapper.MessageMapperImpl;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffRequestedWindow;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMessageInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationInternalFacade;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationMessageInternalFacade;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationWebFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAdminProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffNoticeProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationResolutionProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationStreamTicketPort;
import com.commercefoundry.domainlayer.conversation.adapter.out.event.ConversationEventLocalPublishAdapter;
import com.commercefoundry.global.properties.SupportBusinessHoursProperties;
import com.commercefoundry.global.properties.SupportStreamProperties;
import com.commercefoundry.domainlayer.conversation.application.service.processor.MessageContentPolicy;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReasonDetail;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import com.commercefoundry.domainlayer.guestsession.adapter.out.crypto.GuestSessionCryptoAdapter;
import com.commercefoundry.domainlayer.guestsession.adapter.out.persistence.GuestSessionStoreAdapter;
import com.commercefoundry.domainlayer.guestsession.adapter.out.persistence.repository.GuestSessionRepository;
import com.commercefoundry.domainlayer.guestsession.application.mapper.GuestSessionMapperImpl;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.global.config.SupportServiceFeaturesConfig;
import com.commercefoundry.global.properties.SupportStoreProperties;
import com.commercefoundry.domainlayer.conversation.adapter.out.event.ConversationHandoffEventAdapter;
import com.commercefoundry.global.messaging.JpaOutboxStore;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.outbox.OutboxStore;
import com.commercefoundry.messaging.publish.EventPublisher;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 고객 · 비회원 상담원 이관 요청 · 취소(#471 A1)의 판정 순서, 전이 기록, 같은 트랜잭션 롤백, DB check 를 H2 · PostgreSQL 에서 같이 본다.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({SupportServiceFeaturesConfig.class, ConversationRepositoryAdapter.class, ConversationEventRepositoryAdapter.class,
    ConversationMapperImpl.class, ConversationProcessor.class, ConversationInternalFacade.class, ConversationHandoffProcessor.class,
    ConversationResolutionProcessor.class, ConversationAdminProcessor.class,
    ConversationWebFacade.class, ConversationWebPresenter.class, GuestSessionStoreAdapter.class, GuestSessionMapperImpl.class,
    GuestSessionCryptoAdapter.class, GuestSessionProcessor.class, MessageRepositoryAdapter.class, MessageMapperImpl.class,
    MessageContentPolicy.class, ConversationMessageProcessor.class, ConversationMessageInternalFacade.class,
    JpaOutboxStore.class, ConversationHandoffEventAdapter.class,
    ConversationStreamProcessor.class, ConversationEventLocalPublishAdapter.class, ConversationHandoffPersistenceContract.Config.class})
abstract class ConversationHandoffPersistenceContract {
    protected static final String KEY = "12345678-1234-1234-1234-123456789abc";
    protected static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");
    protected static final long MEMBER = 11L;
    private static final long ADMIN = 77L;
    @Autowired ConversationInternalUseCase conversations;
    @Autowired ConversationMessageInternalUseCase messages;
    @Autowired ConversationWebUseCase web;
    @Autowired ConversationAdminProcessor admin;
    @Autowired ConversationMessageProcessor messageProcessor;
    @Autowired ConversationRepository repository;
    @Autowired ConversationEventRepository eventRepository;
    @Autowired MessageRepository messageRepository;
    @Autowired OutboxRepository outboxRepository;
    @MockitoSpyBean ConversationHandoffEventAdapter handoffEventAdapter;
    @MockitoSpyBean ConversationEventLocalPublishAdapter streamEvents;
    @Autowired GuestSessionRepository guestRepository;
    @Autowired GuestSessionProcessor guests;
    @Autowired SupportStoreProperties store;
    @Autowired PlatformTransactionManager manager;
    @Autowired Clock clock;
    protected TransactionTemplate tx;

    @TestConfiguration
    static class Config {
        @Bean SnowflakeIdGenerator handoffIds() { return new SnowflakeIdGenerator(1, 1); }
        @Bean Clock handoffClock() { return mock(Clock.class); }
        @Bean SupportStoreProperties handoffStore() { return mock(SupportStoreProperties.class); }
        // 상담 영업시간(#471)은 기본 꺼짐 — 안내 없이 기존 응답 모양이다
        @Bean ConversationHandoffNoticeProcessor handoffNotices(Clock clock) {
            return new ConversationHandoffNoticeProcessor(new SupportBusinessHoursProperties(false, null, null, null, null), clock);
        }
        // 실시간 전달(#470 PR-1a) — 커밋 뒤 로컬 이벤트는 실제로 내고, 티켓 저장소(Redis)만 대신한다
        @Bean ConversationStreamTicketPort handoffStreamTickets() { return mock(ConversationStreamTicketPort.class); }
        @Bean SupportStreamProperties handoffStream() { return new SupportStreamProperties(null, null, null, null, null, null, null); }
        // 실제 outbox(JPA) 저장소로 발행해 이관 전이와 같은 트랜잭션인지 본다(#471-B)
        @Bean EventPublisher handoffEventPublisher(OutboxStore outboxStore, Clock handoffClock) {
            return new EventPublisher(() -> outboxStore, new EventEnvelopeCodec(65_536), "support", handoffClock);
        }
    }

    @BeforeEach
    void clean() {
        tx = new TransactionTemplate(manager);
        tx.executeWithoutResult(status -> {
            outboxRepository.deleteAllInBatch();
            eventRepository.deleteAllInBatch();
            messageRepository.deleteAllInBatch();
            repository.deleteAllInBatch();
            guestRepository.deleteAllInBatch();
        });
        when(clock.instant()).thenReturn(NOW);
        when(store.guestHandoff()).thenReturn(false);
    }

    @Test
    void memberRequestRecordsHandoffOnceAndCancelReturnsToAiOnce() {
        var conversation = conversations.createForMember(MEMBER, ConversationLocale.KO);

        assertThat(web.requestHandoff(conversation.id(), MEMBER, null).status()).isEqualTo("WAITING_AGENT");
        var waiting = repository.findById(conversation.id()).orElseThrow();
        assertThat(waiting.getHandoffReason()).isEqualTo(HandoffReason.CUSTOMER_REQUEST);
        assertThat(waiting.getHandoffRequestedAt()).isEqualTo(NOW);
        assertThat(waiting.getAssigneeMemberId()).isNull();
        var requested = eventRepository.findByConversationIdOrderByIdAsc(conversation.id());
        assertThat(requested).singleElement().satisfies(event -> {
            assertThat(event.getKind()).isEqualTo(ConversationEventKind.HANDOFF_REQUESTED);
            assertThat(event.getFromStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
            assertThat(event.getToStatus()).isEqualTo(ConversationStatus.WAITING_AGENT);
            assertThat(event.getActorType()).isEqualTo(ConversationActorType.CUSTOMER);
            assertThat(event.getActorMemberId()).isEqualTo(MEMBER);
            assertThat(event.getReason()).isEqualTo(HandoffReason.CUSTOMER_REQUEST);
            assertThat(event.getOccurredAt()).isEqualTo(NOW);
        });

        // 이관 알림 outbox 한 행 — 대화 아이디 키, 멱등 키(이관 기록 아이디), 고객 정보 없음 (#471-B)
        long handoffId = requested.getFirst().getId();
        assertThat(outboxRepository.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getAggregateType()).isEqualTo("conversation");
            assertThat(row.getAggregateId()).isEqualTo(Long.toString(conversation.id()));
            assertThat(row.getEventType()).isEqualTo("conversation-handoff-requested");
            assertThat(row.getSchemaVersion()).isEqualTo(1);
            assertThat(row.getPublishedAt()).isNull();
            assertThat(row.getPayload()).contains("\"conversationId\":\"" + conversation.id() + "\"", "\"handoffId\":\"" + handoffId + "\"",
                    "\"reason\":\"CUSTOMER_REQUEST\"", "\"requestedBy\":\"CUSTOMER\"")
                .doesNotContain("memberId", "guestSession", "content", "token");
        });

        // 응답 유실 뒤 재요청: 200 무변경, 기록 · 버전 · 알림이 늘지 않는다
        assertThat(web.requestHandoff(conversation.id(), MEMBER, null).status()).isEqualTo("WAITING_AGENT");
        assertThat(eventRepository.count()).isEqualTo(1);
        assertThat(outboxRepository.count()).isEqualTo(1);
        assertThat(repository.findById(conversation.id()).orElseThrow().getVersion()).isEqualTo(waiting.getVersion());

        when(clock.instant()).thenReturn(NOW.plusSeconds(30));
        assertThat(web.cancelHandoff(conversation.id(), MEMBER, null).status()).isEqualTo("AI_ACTIVE");
        var cancelled = repository.findById(conversation.id()).orElseThrow();
        assertThat(cancelled.getHandoffReason()).isNull();
        assertThat(cancelled.getHandoffRequestedAt()).isNull();
        assertThat(eventRepository.findByConversationIdOrderByIdAsc(conversation.id())).hasSize(2).last().satisfies(event -> {
            assertThat(event.getKind()).isEqualTo(ConversationEventKind.HANDOFF_CANCELLED);
            assertThat(event.getReason()).isNull();
            assertThat(event.getOccurredAt()).isEqualTo(NOW.plusSeconds(30));
        });

        assertThat(web.cancelHandoff(conversation.id(), MEMBER, null).status()).isEqualTo("AI_ACTIVE");
        assertThat(eventRepository.count()).isEqualTo(2);
        // 취소는 알리지 않는다. 다시 이관하면 새 회차(다른 handoffId)로 한 행 더
        assertThat(outboxRepository.count()).isEqualTo(1);
        web.requestHandoff(conversation.id(), MEMBER, null);
        assertThat(outboxRepository.findAll()).hasSize(2).extracting(row -> row.getPayload().contains("\"handoffId\":\"" + handoffId + "\""))
            .containsExactlyInAnyOrder(true, false);
    }

    @Test
    void ownershipPrecedesStateAndClosedOrAcceptedConversationsRejectChanges() {
        var member = conversations.createForMember(MEMBER, ConversationLocale.KO);
        var credential = guests.issue();
        var guest = conversations.createForGuest(credential.token(), ConversationLocale.KO);
        setState(member.id(), ConversationStatus.CLOSED);

        failure(() -> web.requestHandoff(member.id(), 12L, null), ConversationErrorCode.NOT_FOUND);
        failure(() -> web.requestHandoff(member.id(), null, credential.token()), ConversationErrorCode.NOT_FOUND);
        failure(() -> web.requestHandoff(guest.id(), MEMBER, null), ConversationErrorCode.NOT_FOUND);
        failure(() -> web.cancelHandoff(member.id(), 12L, null), ConversationErrorCode.NOT_FOUND);
        failure(() -> web.requestHandoff(member.id(), 0L, null), ConversationErrorCode.INVALID_OWNER);

        for (ConversationStatus terminal : new ConversationStatus[] {ConversationStatus.RESOLVED, ConversationStatus.CLOSED}) {
            setState(member.id(), terminal);
            failure(() -> web.requestHandoff(member.id(), MEMBER, null), ConversationErrorCode.TRANSITION_NOT_ALLOWED);
            failure(() -> web.cancelHandoff(member.id(), MEMBER, null), ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        }

        // 상담원이 이미 수락한 대화: 이관 재요청은 무변경 200, 취소는 거절한다
        setState(member.id(), ConversationStatus.HUMAN_ACTIVE);
        assertThat(web.requestHandoff(member.id(), MEMBER, null).status()).isEqualTo("HUMAN_ACTIVE");
        failure(() -> web.cancelHandoff(member.id(), MEMBER, null), ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        assertThat(eventRepository.count()).isZero();
        assertThat(outboxRepository.count()).isZero();
    }

    @Test
    void customerResolutionIsStoredWithItsEventAndStopsFurtherAnswers() {
        long memberId = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        long question = messages.appendForMember(memberId, MEMBER, KEY, "hello").id();
        long answer = storeAnswer(memberId, question);
        assertThat(web.confirmResolved(memberId, MEMBER, null, answer).status()).isEqualTo("RESOLVED");
        assertThat(web.confirmResolved(memberId, MEMBER, null, answer).status()).isEqualTo("RESOLVED");

        var credential = guests.issue();
        long guestId = conversations.createForGuest(credential.token(), ConversationLocale.KO).id();
        long guestQuestion = messages.appendForGuest(guestId, credential.token(), KEY, "hello").id();
        long guestAnswer = tx.execute(status -> messageProcessor.storeGroundedAi(
            messageProcessor.lockForGuest(guestId, guests.resolveForUpdate(credential.token())), guestQuestion, "answer", 10, 1).id());
        assertThat(web.confirmResolved(guestId, null, credential.token(), guestAnswer).status()).isEqualTo("RESOLVED");

        assertThat(eventRepository.findByConversationIdOrderByIdAsc(memberId)).singleElement().satisfies(event -> {
            assertThat(event.getKind()).isEqualTo(ConversationEventKind.STATUS_CHANGED);
            assertThat(event.getFromStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
            assertThat(event.getToStatus()).isEqualTo(ConversationStatus.RESOLVED);
            assertThat(event.getActorType()).isEqualTo(ConversationActorType.CUSTOMER);
            assertThat(event.getActorMemberId()).isEqualTo(MEMBER);
            assertThat(event.getOccurredAt()).isEqualTo(NOW);
        });
        assertThat(eventRepository.findByConversationIdOrderByIdAsc(guestId)).singleElement().satisfies(event -> {
            assertThat(event.getActorType()).isEqualTo(ConversationActorType.GUEST);
            assertThat(event.getActorMemberId()).isNull();
        });
        var stored = repository.findById(memberId).orElseThrow();
        assertThat(stored.getAssigneeMemberId()).isNull();
        assertThat(stored.getOpenMemberId()).isNull();
        assertThat(stored.getHandoffReason()).isNull();
        assertThat(outboxRepository.count()).isZero();

        // 확인 뒤에는 고객 메시지도 AI 답변도 저장되지 않아 확인한 답변이 마지막 순번으로 남는다
        failure(() -> messages.appendForMember(memberId, MEMBER, "12345678-1234-1234-1234-123456789abd", "more"),
            ConversationErrorCode.MESSAGE_STATE_UNAVAILABLE);
        failure(() -> tx.executeWithoutResult(status -> messageProcessor.appendAiForMember(memberId, MEMBER, question, "late")),
            ConversationErrorCode.MESSAGE_STATE_UNAVAILABLE);
        assertThat(repository.findById(memberId).orElseThrow().getLastSeq()).isEqualTo(messageRepository.findById(answer).orElseThrow().getSeq());
    }

    @Test
    void callerRollbackUndoesTheResolutionAndItsEvents() {
        long id = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        long answer = storeAnswer(id, messages.appendForMember(id, MEMBER, KEY, "hello").id());
        clearInvocations(streamEvents);

        tx.executeWithoutResult(status -> {
            web.confirmResolved(id, MEMBER, null, answer);
            status.setRollbackOnly();
        });

        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(eventRepository.count()).isZero();
        verifyNoInteractions(streamEvents);
    }

    protected long storeAnswer(long conversationId, long questionId) {
        return tx.execute(status -> messageProcessor.storeGroundedAi(messageProcessor.lockForMember(conversationId, MEMBER), questionId, "answer",
            10, 1).id());
    }

    @Test
    void guestFlagBlocksOnlyHandoffEntry() {
        var credential = guests.issue();
        var guest = conversations.createForGuest(credential.token(), ConversationLocale.KO);

        failure(() -> web.requestHandoff(guest.id(), null, credential.token()), ConversationErrorCode.GUEST_HANDOFF_DISABLED);
        assertThat(repository.findById(guest.id()).orElseThrow().getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(eventRepository.count()).isZero();

        when(store.guestHandoff()).thenReturn(true);
        assertThat(web.requestHandoff(guest.id(), null, credential.token()).status()).isEqualTo("WAITING_AGENT");
        assertThat(eventRepository.findByConversationIdOrderByIdAsc(guest.id())).singleElement().satisfies(event -> {
            assertThat(event.getActorType()).isEqualTo(ConversationActorType.GUEST);
            assertThat(event.getActorMemberId()).isNull();
        });
        assertThat(outboxRepository.findAll()).singleElement()
            .satisfies(row -> assertThat(row.getPayload()).contains("\"requestedBy\":\"GUEST\"").doesNotContain(credential.token()));

        // 플래그가 꺼져도 이미 이관된 대화는 소유자가 계속 쓰고, 취소할 수 있다
        when(store.guestHandoff()).thenReturn(false);
        assertThat(messages.appendForGuest(guest.id(), credential.token(), KEY, "hello").seq()).isEqualTo(1);
        assertThat(web.requestHandoff(guest.id(), null, credential.token()).status()).isEqualTo("WAITING_AGENT");
        assertThat(web.cancelHandoff(guest.id(), null, credential.token()).status()).isEqualTo("AI_ACTIVE");
        assertThat(eventRepository.count()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({"RESOLVED,false", "CLOSED,false", "RESOLVED,true", "CLOSED,true"})
    void followUpCreatesASeparateConversationAndRequestsHandoffOnlyOnce(ConversationStatus terminal, boolean guestOwner) {
        Long memberId = guestOwner ? null : MEMBER;
        String guestToken = guestOwner ? guests.issue().token() : null;
        when(store.guestHandoff()).thenReturn(guestOwner);
        var original = web.open(memberId, guestToken, new ConversationOpenCommand(ConversationLocale.KO));
        long originalId = Long.parseLong(original.id());
        var originalMessage = web.appendWithFaq(originalId, memberId, guestToken, KEY, "Original question.", false);
        web.requestHandoff(originalId, memberId, guestToken);
        ConversationStatus beforeTerminal = ConversationStatus.WAITING_AGENT;
        if (terminal == ConversationStatus.RESOLVED) {
            admin.assign(originalId, ADMIN, NOW);
            beforeTerminal = ConversationStatus.HUMAN_ACTIVE;
        }
        admin.changeStatus(originalId, terminal, ADMIN, NOW);

        var terminalRow = repository.findById(originalId).orElseThrow();
        assertThat(terminalRow.getOpenMemberId()).isNull();
        assertThat(terminalRow.getOpenGuestSessionId()).isNull();
        var originalEvents = eventRepository.findByConversationIdOrderByIdAsc(originalId);
        var terminalEvent = originalEvents.getLast();
        assertThat(terminalEvent.getKind()).isEqualTo(ConversationEventKind.STATUS_CHANGED);
        assertThat(terminalEvent.getFromStatus()).isEqualTo(beforeTerminal);
        assertThat(terminalEvent.getToStatus()).isEqualTo(terminal);
        failure(() -> web.requestHandoff(originalId, memberId, guestToken), ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        failure(() -> web.appendWithFaq(originalId, memberId, guestToken, "12345678-1234-1234-1234-123456789abd",
            "Late question.", false), ConversationErrorCode.MESSAGE_STATE_UNAVAILABLE);
        assertThat(web.appendWithFaq(originalId, memberId, guestToken, KEY, "Original question.", false)).isEqualTo(originalMessage);

        var next = web.open(memberId, guestToken, new ConversationOpenCommand(ConversationLocale.EN));
        long nextId = Long.parseLong(next.id());
        assertThat(next.id()).isNotEqualTo(original.id());
        assertThat(next.locale()).isEqualTo("EN");
        assertThat(next.status()).isEqualTo("AI_ACTIVE");
        assertThat(next.lastSeq()).isZero();
        assertThat(web.open(memberId, guestToken, new ConversationOpenCommand(ConversationLocale.KO))).isEqualTo(next);
        assertThat(repository.count()).isEqualTo(2);
        assertThat(eventRepository.findByConversationIdOrderByIdAsc(nextId)).isEmpty();

        var followUp = web.appendWithFaq(nextId, memberId, guestToken, KEY, "Follow-up question.", false);
        assertThat(followUp.seq()).isOne();
        assertThat(followUp.id()).isNotEqualTo(originalMessage.id());
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        var waiting = web.requestHandoff(nextId, memberId, guestToken);
        assertThat(waiting.status()).isEqualTo("WAITING_AGENT");
        var waitingVersion = repository.findById(nextId).orElseThrow().getVersion();
        assertThat(web.requestHandoff(nextId, memberId, guestToken)).isEqualTo(waiting);
        assertThat(repository.findById(nextId).orElseThrow().getVersion()).isEqualTo(waitingVersion);
        verify(streamEvents).publish(ConversationStreamEvent.statusChanged(nextId, ConversationStatus.WAITING_AGENT, 1));
        assertThat(eventRepository.findByConversationIdOrderByIdAsc(nextId)).singleElement().satisfies(event -> {
            assertThat(event.getKind()).isEqualTo(ConversationEventKind.HANDOFF_REQUESTED);
            assertThat(event.getOccurredAt()).isEqualTo(NOW.plusSeconds(60));
            assertThat(event.getActorType()).isEqualTo(guestOwner ? ConversationActorType.GUEST : ConversationActorType.CUSTOMER);
        });
        assertThat(outboxRepository.findAll()).extracting(row -> row.getAggregateId())
            .containsExactlyInAnyOrder(original.id(), next.id());
        assertThat(repository.findById(originalId).orElseThrow().getVersion()).isEqualTo(terminalRow.getVersion());
        assertThat(web.get(originalId, memberId, guestToken).status()).isEqualTo(terminal.name());
        assertThat(web.messages(originalId, memberId, guestToken, 0, 20).messages())
            .extracting(message -> message.content()).containsExactly("Original question.");
        assertThat(eventRepository.findByConversationIdOrderByIdAsc(originalId))
            .extracting(ConversationEventEntity::getId).containsExactlyElementsOf(originalEvents.stream().map(ConversationEventEntity::getId).toList());
    }

    @Test
    void waitObservationUsesCurrentCommittedHandoffRoundAndExcludesAssignedAndEndedConversations() {
        long newer = conversations.createForMember(12L, ConversationLocale.KO).id();
        long oldest = requestHandoffForMember(13L);
        long requeued = requestHandoffForMember(MEMBER);
        long assigned = requestHandoffForMember(14L);
        long closed = requestHandoffForMember(15L);
        long resolved = requestHandoffForMember(16L);

        Instant cutoff = NOW.plusSeconds(60);
        when(clock.instant()).thenReturn(cutoff);
        web.requestHandoff(newer, 12L, null);
        web.cancelHandoff(requeued, MEMBER, null);
        admin.assign(assigned, ADMIN, cutoff);
        admin.changeStatus(closed, ConversationStatus.CLOSED, ADMIN, cutoff);
        admin.assign(resolved, ADMIN, cutoff);
        admin.changeStatus(resolved, ConversationStatus.RESOLVED, ADMIN, cutoff);

        Instant newRoundAt = cutoff.plus(1, ChronoUnit.MICROS);
        when(clock.instant()).thenReturn(newRoundAt);
        web.requestHandoff(requeued, MEMBER, null);

        var events = eventRepository.findByConversationIdOrderByIdAsc(requeued);
        assertThat(events).extracting(ConversationEventEntity::getKind)
            .containsExactly(ConversationEventKind.HANDOFF_REQUESTED, ConversationEventKind.HANDOFF_CANCELLED, ConversationEventKind.HANDOFF_REQUESTED);
        assertThat(events).extracting(ConversationEventEntity::getOccurredAt).containsExactly(NOW, cutoff, newRoundAt);

        var fixedObservation = observeWaitingThrough(cutoff);
        assertThat(fixedObservation.getContent()).extracting(ConversationAdminSummaryInfo::id).containsExactly(oldest, newer);
        assertThat(fixedObservation.getTotalElements()).isEqualTo(2);

        var laterObservation = observeWaitingThrough(newRoundAt);
        assertThat(laterObservation.getContent()).extracting(ConversationAdminSummaryInfo::id).containsExactly(oldest, newer, requeued);
        assertThat(laterObservation.getContent()).extracting(ConversationAdminSummaryInfo::handoffRequestedAt)
            .containsExactly(NOW, cutoff, newRoundAt);
        assertThat(laterObservation.getTotalElements()).isEqualTo(3);
    }

    @Test
    void callerRollbackUndoesTransitionAndEventTogether() {
        var conversation = conversations.createForMember(MEMBER, ConversationLocale.KO);
        var before = repository.findById(conversation.id()).orElseThrow();
        var observer = new TransactionTemplate(manager);
        observer.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
        observer.setReadOnly(true);
        var rollback = new IllegalStateException("rollback");
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            web.requestHandoff(conversation.id(), MEMBER, null);
            Page<ConversationAdminSummaryInfo> beforeCommit = observer.execute(read -> observeWaitingThrough(NOW));
            assertThat(beforeCommit.getContent()).isEmpty();
            assertThat(beforeCommit.getTotalElements()).isZero();
            throw rollback;
        })).isSameAs(rollback);
        var after = repository.findById(conversation.id()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(after.getHandoffReason()).isNull();
        assertThat(after.getVersion()).isEqualTo(before.getVersion());
        assertThat(eventRepository.count()).isZero();
        // 이관 전이와 outbox 쓰기는 같은 트랜잭션이다 — 롤백되면 알림 행도 없다 (#471-B)
        assertThat(outboxRepository.count()).isZero();
        assertThat(observeWaitingThrough(NOW).getContent()).isEmpty();
    }

    @Test
    void outboxFailureRollsBackTheTransitionAndEvent() {
        var conversation = conversations.createForMember(MEMBER, ConversationLocale.KO);
        // outbox 발행이 실패하면(여기서는 읽기 전용 트랜잭션이라 EventPublisher 가 거절) 같은 트랜잭션의 전이 · 기록도 남지 않는다
        var readOnly = new TransactionTemplate(manager);
        readOnly.setReadOnly(true);
        assertThatThrownBy(() -> readOnly.executeWithoutResult(status -> web.requestHandoff(conversation.id(), MEMBER, null)))
            .isInstanceOf(RuntimeException.class);
        assertThat(repository.findById(conversation.id()).orElseThrow().getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(eventRepository.count()).isZero();
        assertThat(outboxRepository.count()).isZero();
    }

    @Test
    void onlyNewCustomerMessagesCanTriggerSystemHandoff() {
        var conversation = conversations.createForMember(MEMBER, ConversationLocale.KO);
        web.append(conversation.id(), MEMBER, null, KEY, "배송은 언제 오나요?");
        assertThat(eventRepository.count()).isZero();

        String refundKey = "12345678-1234-1234-1234-123456789abd";
        web.appendWithFaq(conversation.id(), MEMBER, null, refundKey, "환불 승인해 주세요", true);
        assertThat(eventRepository.findByConversationIdOrderByIdAsc(conversation.id())).singleElement().satisfies(event -> {
            assertThat(event.getActorType()).isEqualTo(ConversationActorType.SYSTEM);
            assertThat(event.getReason()).isEqualTo(HandoffReason.AI_DECISION);
            assertThat(event.getToStatus()).isEqualTo(ConversationStatus.WAITING_AGENT);
        });
        assertThat(outboxRepository.findAll()).singleElement()
            .satisfies(row -> assertThat(row.getPayload()).contains("\"requestedBy\":\"SYSTEM\"")
                .doesNotContain("환불", "EXCHANGE_RETURN", "ELEVATED", "inquiry"));

        web.cancelHandoff(conversation.id(), MEMBER, null);
        web.appendWithFaq(conversation.id(), MEMBER, null, refundKey, "환불 승인해 주세요", true);
        assertThat(repository.findById(conversation.id()).orElseThrow().getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);

        setState(conversation.id(), ConversationStatus.HUMAN_ACTIVE);
        web.append(conversation.id(), MEMBER, null, "12345678-1234-1234-1234-123456789abe", "상품이 파손됐어요");
        assertThat(repository.findById(conversation.id()).orElseThrow().getStatus()).isEqualTo(ConversationStatus.HUMAN_ACTIVE);
        assertThat(messageRepository.count()).isEqualTo(3);
        assertThat(eventRepository.count()).isEqualTo(2);
        assertThat(outboxRepository.count()).isEqualTo(1);
    }

    @Test
    void guestPolicySkipsAutomaticHandoffWithoutRejectingMessage() {
        var credential = guests.issue();
        var conversation = conversations.createForGuest(credential.token(), ConversationLocale.EN);

        web.append(conversation.id(), null, credential.token(), KEY, "Wrong item received");
        assertThat(repository.findById(conversation.id()).orElseThrow().getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(messageRepository.count()).isEqualTo(1);
        assertThat(outboxRepository.count()).isZero();

        when(store.guestHandoff()).thenReturn(true);
        web.append(conversation.id(), null, credential.token(), "12345678-1234-1234-1234-123456789abd", "Wrong item received");
        assertThat(repository.findById(conversation.id()).orElseThrow().getStatus()).isEqualTo(ConversationStatus.WAITING_AGENT);
        assertThat(eventRepository.count()).isEqualTo(1);
        assertThat(outboxRepository.count()).isEqualTo(1);
    }

    @Test
    void automaticHandoffOutboxFailureRollsBackMessageSequenceAndTransition() {
        var conversation = conversations.createForMember(MEMBER, ConversationLocale.KO);
        String content = "상품이 파손됐어요";
        doAnswer(call -> {
            call.callRealMethod();
            assertThat(outboxRepository.count()).isOne();
            throw new IllegalStateException("synthetic outbox failure");
        }).doCallRealMethod().when(handoffEventAdapter).handoffRequested(anyLong(), any());

        assertThatThrownBy(() -> web.appendWithFaq(conversation.id(), MEMBER, null, KEY, content, true))
            .isInstanceOf(IllegalStateException.class).hasMessage("synthetic outbox failure");
        var after = repository.findById(conversation.id()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
        assertThat(after.getLastSeq()).isZero();
        assertThat(messageRepository.count()).isZero();
        assertThat(eventRepository.count()).isZero();
        assertThat(outboxRepository.count()).isZero();

        assertThat(web.appendWithFaq(conversation.id(), MEMBER, null, KEY, content, true).seq()).isOne();
        assertThat(repository.findById(conversation.id()).orElseThrow().getStatus()).isEqualTo(ConversationStatus.WAITING_AGENT);
        assertThat(messageRepository.count()).isOne();
        assertThat(eventRepository.count()).isOne();
        assertThat(outboxRepository.count()).isOne();
    }

    @Test
    void databaseChecksRejectInconsistentHandoffAndEventRows() {
        var conversation = conversations.createForMember(MEMBER, ConversationLocale.KO);
        var current = repository.findById(conversation.id()).orElseThrow();
        invalid(() -> repository.saveAndFlush(conversationRow(current, ConversationStatus.WAITING_AGENT, null, HandoffReason.CUSTOMER_REQUEST, null)));
        invalid(() -> repository.saveAndFlush(conversationRow(current, ConversationStatus.WAITING_AGENT, null, null, NOW)));
        invalid(() -> repository.saveAndFlush(conversationRow(current, ConversationStatus.HUMAN_ACTIVE, 0L, null, null)));

        long id = conversation.id();
        invalid(() -> eventRepository.saveAndFlush(event(1, id, ConversationEventKind.HANDOFF_REQUESTED, ConversationActorType.CUSTOMER, MEMBER, null, null)));
        invalid(() -> eventRepository.saveAndFlush(event(2, id, ConversationEventKind.HANDOFF_CANCELLED, ConversationActorType.CUSTOMER, MEMBER, null,
            HandoffReason.CUSTOMER_REQUEST)));
        invalid(() -> eventRepository.saveAndFlush(event(3, id, ConversationEventKind.HANDOFF_REQUESTED, ConversationActorType.ADMIN, null, null,
            HandoffReason.AI_DECISION)));
        invalid(() -> eventRepository.saveAndFlush(event(4, id, ConversationEventKind.HANDOFF_REQUESTED, ConversationActorType.GUEST, MEMBER, null,
            HandoffReason.CUSTOMER_REQUEST)));
        invalid(() -> eventRepository.saveAndFlush(event(5, id, ConversationEventKind.STATUS_CHANGED, ConversationActorType.ADMIN, 77L, 77L, null)));
        invalid(() -> eventRepository.saveAndFlush(event(6, id, ConversationEventKind.ASSIGNED, ConversationActorType.ADMIN, 77L, null, null)));
        tx.executeWithoutResult(status -> eventRepository.saveAndFlush(event(7, id, ConversationEventKind.HANDOFF_REQUESTED, ConversationActorType.CUSTOMER,
            MEMBER, null, HandoffReason.CUSTOMER_REQUEST)));
        assertThat(eventRepository.count()).isEqualTo(1);
    }

    /** 세부 사유는 AI_DECISION 이관 기록에만 저장 · 조회되고, 원문에서만 드러난 민감 정보도 남는다. 사고는 민감 정보보다 앞선다(#1783). */
    @Test
    void reasonDetailRoundTripsForAiDecisionsOnly() {
        long rawOnly = conversations.createForMember(MEMBER, ConversationLocale.EN).id();
        var stored = web.append(rawOnly, MEMBER, null, KEY, "Account number 4321 7643 23456");
        assertThat(stored.content()).isEqualTo("Account number [CARD]");
        assertThat(admin.get(rawOnly).events()).singleElement()
            .satisfies(event -> assertThat(event.reasonDetail()).isEqualTo(HandoffReasonDetail.SENSITIVE_INFO));
        // 대화에 남는 분류는 이관 판정과 같은 값이고 이관 전이에도 남는다(#222)
        assertThat(admin.get(rawOnly).conversation().urgency()).isEqualTo(InquiryUrgency.ELEVATED);

        long incident = conversations.createForMember(12L, ConversationLocale.EN).id();
        web.append(incident, 12L, null, KEY, "The item arrived damaged. Account number 4321 7643 23456");
        assertThat(admin.get(incident).events()).singleElement()
            .satisfies(event -> assertThat(event.reasonDetail()).isEqualTo(HandoffReasonDetail.INCIDENT));
        assertThat(admin.get(incident).conversation().urgency()).isEqualTo(InquiryUrgency.URGENT);
        assertThat(admin.get(incident).conversation().category()).isEqualTo(InquiryCategory.DELIVERY);

        long requested = requestHandoffForMember(13L);
        assertThat(admin.get(requested).events()).singleElement().satisfies(event -> {
            assertThat(event.reason()).isEqualTo(HandoffReason.CUSTOMER_REQUEST);
            assertThat(event.reasonDetail()).isNull();
        });
    }

    @Test
    void readsAiDecisionRowsWrittenBeforeTheDetailColumn() {
        long id = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        tx.executeWithoutResult(status -> eventRepository.saveAndFlush(
            event(1, id, ConversationEventKind.HANDOFF_REQUESTED, ConversationActorType.SYSTEM, null, null, HandoffReason.AI_DECISION)));

        assertThat(admin.get(id).events()).singleElement().satisfies(event -> {
            assertThat(event.reason()).isEqualTo(HandoffReason.AI_DECISION);
            assertThat(event.reasonDetail()).isNull();
        });
    }

    @Test
    void databaseChecksRejectDetailOutsideAiDecisionHandoffs() {
        long id = conversations.createForMember(MEMBER, ConversationLocale.KO).id();
        invalid(() -> eventRepository.saveAndFlush(detailed(1, id, ConversationEventKind.HANDOFF_REQUESTED, HandoffReason.AI_FAILURE)));
        invalid(() -> eventRepository.saveAndFlush(detailed(2, id, ConversationEventKind.HANDOFF_REQUESTED, HandoffReason.CUSTOMER_REQUEST)));
        invalid(() -> eventRepository.saveAndFlush(detailed(3, id, ConversationEventKind.STATUS_CHANGED, null)));
        tx.executeWithoutResult(status ->
            eventRepository.saveAndFlush(detailed(4, id, ConversationEventKind.HANDOFF_REQUESTED, HandoffReason.AI_DECISION)));
        assertThat(eventRepository.count()).isEqualTo(1);
    }

    private long requestHandoffForMember(long memberId) {
        long id = conversations.createForMember(memberId, ConversationLocale.KO).id();
        web.requestHandoff(id, memberId, null);
        return id;
    }

    private Page<ConversationAdminSummaryInfo> observeWaitingThrough(Instant cutoff) {
        return admin.list(ConversationStatus.WAITING_AGENT, null, 0, 20, new HandoffRequestedWindow(null, cutoff), null, null);
    }

    protected void setState(long id, ConversationStatus state) {
        tx.executeWithoutResult(status -> {
            var current = repository.findById(id).orElseThrow();
            repository.saveAndFlush(conversationRow(current, state, current.getAssigneeMemberId(), current.getHandoffReason(),
                current.getHandoffRequestedAt()));
        });
    }

    protected void failure(Runnable operation, ConversationErrorCode code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ConversationException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(code);
            assertThat(error.getCause()).isNull();
        });
    }

    private void invalid(Runnable write) {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> write.run())).isInstanceOf(DataIntegrityViolationException.class);
    }

    private static ConversationEntity conversationRow(ConversationEntity current, ConversationStatus state, Long assignee, HandoffReason reason,
                                                      Instant requestedAt) {
        return ConversationEntity.builder().id(current.getId()).memberId(current.getMemberId()).guestSessionId(current.getGuestSessionId())
            .locale(current.getLocale()).channel(current.getChannel()).status(state).lastSeq(current.getLastSeq()).version(current.getVersion())
            .assigneeMemberId(assignee).handoffReason(reason).handoffRequestedAt(requestedAt)
            .inquiryCategory(current.getInquiryCategory()).inquiryUrgency(current.getInquiryUrgency()).build();
    }

    private static ConversationEventEntity detailed(long id, long conversationId, ConversationEventKind kind, HandoffReason reason) {
        return ConversationEventEntity.builder().id(id).conversationId(conversationId).kind(kind).fromStatus(ConversationStatus.AI_ACTIVE)
            .toStatus(ConversationStatus.WAITING_AGENT).actorType(ConversationActorType.SYSTEM).reason(reason)
            .reasonDetail(HandoffReasonDetail.COMPLAINT).occurredAt(NOW).build();
    }

    private static ConversationEventEntity event(long id, long conversationId, ConversationEventKind kind, ConversationActorType actor, Long actorMember,
                                                 Long assignee, HandoffReason reason) {
        return ConversationEventEntity.builder().id(id).conversationId(conversationId).kind(kind).fromStatus(ConversationStatus.AI_ACTIVE)
            .toStatus(ConversationStatus.WAITING_AGENT).actorType(actor).actorMemberId(actorMember).assigneeMemberId(assignee).reason(reason)
            .occurredAt(NOW).build();
    }
}
