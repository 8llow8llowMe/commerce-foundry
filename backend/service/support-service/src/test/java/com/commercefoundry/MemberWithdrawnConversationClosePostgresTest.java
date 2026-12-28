package com.commercefoundry;

import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.AI_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.CLOSED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.HUMAN_ACTIVE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.RESOLVED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.WAITING_AGENT;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiFailureMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageMetricsClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAssignmentEligibilityClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.MessageEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationOpenCommand;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationStatusChangeCommand;
import com.commercefoundry.domainlayer.conversation.application.command.MemberWithdrawnCommand;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationWebUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.FaqDecisionPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort.OrderStage;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort.ShipmentState;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationResolutionEvidenceFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionObservationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationWithdrawalProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeRevision;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeType;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 탈퇴 종료(#1932)가 메시지 저장 · 운영자 전이 · 자동 답변과 겹칠 때 실제 행 잠금과 버전으로 본다. 시험마다 다른 회원을 쓴다. */
@SpringBootTest(classes = ConversationFaqFailureWebTest.FixtureApplication.class, properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "support.ai.enabled=true", "support.faq-answer.stream-enabled=true", "ai.enabled=false",
    "support.shipment-answer.enabled=true", "support.stream.relay.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@MockitoBean(types = {SupportAssignmentEligibilityClient.class, SupportAiUsageMetricsClient.class, SupportAiFailureMetricsClient.class, SupportAiUsageClient.class})
class MemberWithdrawnConversationClosePostgresTest {

    private static final AtomicLong MEMBERS = new AtomicLong(193_200L);
    private static final AtomicBoolean FAQ_PUBLISHED = new AtomicBoolean();
    private static final long AGENT = 99L;
    private static final long ORDER = 4_611_686_018_427_387_904L;
    private static final String QUESTION = "Is this fabric ramie?";
    private static final String ANSWER = "It is a ramie blend. Wash it in cold water. Dry it in the shade.";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    @Autowired private MemberWithdrawnEventUseCase withdrawn;
    @Autowired private ConversationWithdrawalProcessor withdrawals;
    @Autowired private ConversationWebUseCase web;
    @Autowired private ConversationAdminUseCase admin;
    @Autowired private ConversationRepositoryPort conversationPort;
    @Autowired private ConversationRepository conversations;
    @Autowired private ConversationEventRepository events;
    @Autowired private MessageRepository messages;
    @Autowired private OutboxRepository outbox;
    @Autowired private KnowledgeProcessor knowledge;
    @Autowired private ConversationMetricsProcessor metrics;
    @Autowired private ConversationResolutionEvidenceFacade evidence;
    @Autowired private ConversationAutomaticResolutionObservationProcessor automaticResolution;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Clock clock;
    @MockitoBean private FaqDecisionPort faqDecision;
    @MockitoBean private OwnedShipmentQueryPort shipments;
    @MockitoBean private ConversationEventPublishPort publisher;

    private final long member = MEMBERS.incrementAndGet();
    private final ExecutorService executor = Executors.newCachedThreadPool();

    @AfterEach
    void stopExecutor() {
        executor.shutdownNow();
    }

    @Test
    @DisplayName("상담원 메시지가 먼저 잠그면 종료는 기다렸다 닫는다 — 메시지 · 순번 · 담당자 · 이관 칸이 남고 종료 기록은 한 건이다")
    void waitsForAnAgentMessageThenCloses() throws Exception {
        long id = humanActive();
        try (Held message = new Held(() -> admin.sendMessage(id, key(), "synthetic reply", AGENT))) {
            Future<?> close = executor.submit(this::withdraw);
            awaitLockWaiter();
            assertThat(close.isDone()).isFalse();
            message.commit();
            close.get(10, SECONDS);
        }

        ConversationEntity closed = conversation(id);
        assertThat(closed.getStatus()).isEqualTo(CLOSED);
        assertThat(closed.getOpenMemberId()).isNull();
        assertThat(closed.getMemberId()).isEqualTo(member);
        assertThat(closed.getLastSeq()).isOne();
        assertThat(closed.getAssigneeMemberId()).isEqualTo(AGENT);
        assertThat(closed.getHandoffReason()).isEqualTo(HandoffReason.CUSTOMER_REQUEST);
        assertThat(messagesOf(id)).singleElement().satisfies(row -> {
            assertThat(row.getAuthorType()).isEqualTo(MessageAuthorType.AGENT);
            assertThat(row.getContent()).isEqualTo("synthetic reply");
        });
        assertThat(history(id)).extracting(ConversationEventEntity::getKind)
            .containsExactly(ConversationEventKind.HANDOFF_REQUESTED, ConversationEventKind.ASSIGNED, ConversationEventKind.STATUS_CHANGED);
        assertSystemClose(history(id).getLast(), HUMAN_ACTIVE);
        assertThat(published(id)).last().isEqualTo(ConversationStreamEvent.statusChanged(id, CLOSED, 1));
        verify(publisher).disconnectMember(member);
    }

    @Test
    @DisplayName("고객 메시지가 먼저 잠그면 저장된 뒤 닫힌다")
    void waitsForACustomerMessageThenCloses() throws Exception {
        long id = open();
        try (Held message = new Held(() -> web.append(id, member, null, key(), "synthetic question"))) {
            Future<?> close = executor.submit(this::withdraw);
            awaitLockWaiter();
            message.commit();
            close.get(10, SECONDS);
        }

        assertThat(conversation(id).getStatus()).isEqualTo(CLOSED);
        assertThat(conversation(id).getLastSeq()).isOne();
        assertThat(messagesOf(id)).extracting(MessageEntity::getContent).containsExactly("synthetic question");
        assertThat(history(id)).singleElement().satisfies(event -> assertSystemClose(event, AI_ACTIVE));
    }

    @Test
    @DisplayName("종료가 먼저 잠그면 상담원 · 고객 메시지는 바로 거절되고, 닫힌 뒤에는 저장되지 않는다")
    void rejectsMessagesDuringAndAfterTheClose() throws Exception {
        long id = humanActive();
        ThrowingCallable agentMessage = () -> admin.sendMessage(id, key(), "synthetic reply", AGENT);
        ThrowingCallable customerMessage = () -> web.append(id, member, null, key(), "synthetic question");
        try (Held close = new Held(() -> assertThat(withdrawals.close(member)).isPresent())) {
            assertRejected(agentMessage, ConversationErrorCode.LOCK_UNAVAILABLE);
            assertRejected(customerMessage, ConversationErrorCode.LOCK_UNAVAILABLE);
            close.commit();
        }

        assertRejected(agentMessage, ConversationErrorCode.NOT_ASSIGNEE);
        assertRejected(customerMessage, ConversationErrorCode.MESSAGE_STATE_UNAVAILABLE);
        assertThat(messagesOf(id)).isEmpty();
        assertThat(conversation(id).getLastSeq()).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = ConversationStatus.class, names = {"RESOLVED", "CLOSED"})
    @DisplayName("기다리는 사이 운영자가 먼저 끝냈으면 상태 · 버전 · 기록을 바꾸지 않고, 그래도 연결은 끊는다")
    void leavesATerminalStatusCommittedWhileWaiting(ConversationStatus target) throws Exception {
        long id = humanActive();
        long version = conversation(id).getVersion();
        try (Held operator = new Held(() -> admin.changeStatus(id, new ConversationStatusChangeCommand(target), AGENT))) {
            Future<?> close = executor.submit(this::withdraw);
            awaitLockWaiter();
            operator.commit();
            close.get(10, SECONDS);
        }

        assertThat(conversation(id).getStatus()).isEqualTo(target);
        assertThat(conversation(id).getVersion()).isEqualTo(version + 1);
        assertThat(history(id)).hasSize(3).last().satisfies(event -> {
            assertThat(event.getActorType()).isEqualTo(ConversationActorType.ADMIN);
            assertThat(event.getToStatus()).isEqualTo(target);
        });
        assertThat(published(id)).filteredOn(event -> event.conversationStatus() == target).hasSize(1);
        verify(publisher).disconnectMember(member);
    }

    @Test
    @DisplayName("종료와 겹친 상담원 수락은 버전 충돌 뒤 다시 읽어 SUPPORT_021 이고, 닫힌 대화의 종료는 무변경, 해결은 SUPPORT_020 이다")
    void operatorsLoseToACommittedClose() throws Exception {
        long id = waiting();
        try (Held close = new Held(() -> withdrawals.close(member))) {
            Future<?> assign = executor.submit(() -> admin.assign(id, AGENT));
            awaitLockWaiter();
            close.commit();
            assertThatExceptionOfType(ExecutionException.class).isThrownBy(() -> assign.get(10, SECONDS)).havingCause()
                .isInstanceOfSatisfying(ConversationException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ConversationErrorCode.ALREADY_TAKEN));
        }
        var closed = conversation(id);
        assertThat(closed.getStatus()).isEqualTo(CLOSED);
        assertThat(closed.getAssigneeMemberId()).isNull();

        assertThat(admin.changeStatus(id, new ConversationStatusChangeCommand(CLOSED), AGENT).conversation().status().code()).isEqualTo(CLOSED.name());
        assertRejected(() -> admin.changeStatus(id, new ConversationStatusChangeCommand(RESOLVED), AGENT), ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        assertThat(conversation(id)).usingRecursiveComparison().isEqualTo(closed);
        assertThat(history(id)).hasSize(2).last().satisfies(event -> assertSystemClose(event, WAITING_AGENT));
    }

    @Test
    @DisplayName("같은 이벤트 두 건이 겹쳐도 종료 기록은 한 건이다")
    void concurrentRedeliveryClosesOnce() throws Exception {
        long id = open();
        try (Held first = new Held(() -> withdrawals.close(member))) {
            Future<?> second = executor.submit(this::withdraw);
            awaitLockWaiter();
            first.commit();
            second.get(10, SECONDS);
        }

        assertThat(history(id)).hasSize(1);
        assertThat(conversation(id).getStatus()).isEqualTo(CLOSED);
        verify(publisher, never()).publish(any());
        verify(publisher).disconnectMember(member);
    }

    @Test
    @DisplayName("트랜잭션 상한(5초) 안에 잠금이 풀리지 않으면 롤백하고 예외를 올린다 — 신호도 보내지 않고, 풀린 뒤 다시 하면 닫힌다")
    void givesUpAfterTheTransactionTimeoutAndSucceedsOnRetry() throws Exception {
        long id = humanActive();
        var before = conversation(id);
        int recorded = history(id).size();
        try (Held holder = new Held(() -> assertThat(conversationPort.findByIdForUpdate(id)).isPresent())) {
            long startedAt = System.nanoTime();
            Future<?> close = executor.submit(this::withdraw);
            assertThat(close).failsWithin(Duration.ofSeconds(12)).withThrowableOfType(ExecutionException.class).havingCause()
                .isInstanceOfSatisfying(ConversationException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ConversationErrorCode.LOCK_UNAVAILABLE));
            assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).as("바로 실패하지 않고 기다렸다").isGreaterThan(Duration.ofSeconds(3));
            assertThat(conversation(id)).usingRecursiveComparison().isEqualTo(before);
            assertThat(history(id)).hasSize(recorded);
            verify(publisher, never()).disconnectMember(anyLong());
            holder.commit();
        }

        withdraw();

        assertThat(conversation(id).getStatus()).isEqualTo(CLOSED);
        assertThat(history(id)).hasSize(recorded + 1);
    }

    @Test
    @DisplayName("그 회원의 열린 상담만 닫는다 — 다른 회원 · 아이디 숫자가 같은 비회원 · 이미 끝난 상담은 그대로다")
    void closesOnlyTheOpenConversationOfThatMember() {
        long resolved = humanActive();
        admin.changeStatus(resolved, new ConversationStatusChangeCommand(RESOLVED), AGENT);
        long closed = waiting();
        admin.changeStatus(closed, new ConversationStatusChangeCommand(CLOSED), AGENT);
        long other = openFor(MEMBERS.incrementAndGet());
        long guest = 900_000L + member;
        conversationPort.saveAndFlush(Conversation.create(guest, null, member, ConversationLocale.EN));
        long target = open();
        List<Long> untouched = List.of(resolved, closed, other, guest);
        var before = conversations.findAllById(untouched);
        var historyBefore = untouched.stream().map(this::history).toList();

        withdraw();

        assertThat(conversation(target).getStatus()).isEqualTo(CLOSED);
        assertThat(conversations.findAllById(untouched)).usingRecursiveFieldByFieldElementComparator().containsExactlyInAnyOrderElementsOf(before);
        assertThat(untouched.stream().map(this::history).toList()).usingRecursiveComparison().isEqualTo(historyBefore);
        verify(publisher).disconnectMember(member);
    }

    @Test
    @DisplayName("커밋되지 않은 새 상담은 정리에 보이지 않아 열린 채 남고, 같은 이벤트를 다시 보내면 닫힌다")
    void missesAConversationCommittedAfterTheCloseAndClosesItOnRedelivery() throws Exception {
        var event = new MemberWithdrawnCommand(UUID.randomUUID(), member);
        AtomicLong opened = new AtomicLong();
        try (Held opening = new Held(() -> opened.set(open()))) {
            withdrawn.closeConversation(event);
            verify(publisher).disconnectMember(member);
            opening.commit();
        }
        assertThat(conversation(opened.get()).getStatus()).isEqualTo(AI_ACTIVE);

        withdrawn.closeConversation(event);

        assertThat(conversation(opened.get()).getStatus()).isEqualTo(CLOSED);
        assertThat(history(opened.get())).hasSize(1);
    }

    @Test
    @DisplayName("정리 뒤 남은 토큰으로 다시 연 상담은 열린 채 남고, 같은 이벤트를 다시 보내면 닫힌다")
    void redeliveryClosesAConversationReopenedAfterwards() {
        var event = new MemberWithdrawnCommand(UUID.randomUUID(), member);
        long first = open();
        withdrawn.closeConversation(event);
        long reopened = open();
        assertThat(reopened).isNotEqualTo(first);
        assertThat(conversation(reopened).getStatus()).isEqualTo(AI_ACTIVE);

        withdrawn.closeConversation(event);

        assertThat(conversation(reopened).getStatus()).isEqualTo(CLOSED);
        assertThat(history(first)).hasSize(1);
        verify(publisher, times(2)).disconnectMember(member);
    }

    @Test
    @DisplayName("FAQ 판정 중 닫히면 판정이 허용이어도 조각 · 답변을 보내거나 저장하지 않는다")
    void discardsAnFaqAnswerPermittedAfterTheClose() {
        publishFaq();
        long id = open();
        when(faqDecision.permitsAnswer(eq(id), anyLong(), anyString())).thenAnswer(call -> {
            onAnotherThread(this::withdraw);
            return true;
        });

        var reply = web.appendWithFaq(id, member, null, key(), QUESTION, true);

        assertThat(reply.faqAnswer()).isNull();
        assertClosedWithOnlyTheCustomerMessage(id);
        assertThat(published(id)).extracting(ConversationStreamEvent::type)
            .containsExactly(ConversationStreamEvent.Type.MESSAGE_CREATED, ConversationStreamEvent.Type.CONVERSATION_STATUS_CHANGED);
    }

    @Test
    @DisplayName("답변 조각을 보내는 중 닫히면 남은 조각 · 답변을 멈추고 보낸 조각을 거둔다")
    void discardsStreamedSentencesWhenClosedBetweenThem() {
        publishFaq();
        long id = open();
        when(faqDecision.permitsAnswer(eq(id), anyLong(), anyString())).thenReturn(true);
        doAnswer(call -> {
            ConversationStreamEvent event = call.getArgument(0);
            if (event.type() == ConversationStreamEvent.Type.ANSWER_DELTA && event.deltaIndex() == 0) {
                onAnotherThread(this::withdraw);
            }
            return null;
        }).when(publisher).publish(any());

        var reply = web.appendWithFaq(id, member, null, key(), QUESTION, true);

        assertThat(reply.faqAnswer()).isNull();
        assertClosedWithOnlyTheCustomerMessage(id);
        assertThat(published(id)).extracting(ConversationStreamEvent::type).containsExactly(ConversationStreamEvent.Type.MESSAGE_CREATED,
            ConversationStreamEvent.Type.ANSWER_DELTA, ConversationStreamEvent.Type.CONVERSATION_STATUS_CHANGED, ConversationStreamEvent.Type.ANSWER_DISCARDED);
    }

    @Test
    @DisplayName("판정이 실패하는 사이 닫히면 상담원 대기로 올리지 않는다")
    void doesNotHandOffAfterTheCloseWhenTheDecisionFails() {
        publishFaq();
        long id = open();
        when(faqDecision.permitsAnswer(eq(id), anyLong(), anyString())).thenAnswer(call -> {
            onAnotherThread(this::withdraw);
            throw new IllegalStateException("synthetic decision failure");
        });

        web.appendWithFaq(id, member, null, key(), QUESTION, true);

        assertClosedWithOnlyTheCustomerMessage(id);
        assertThat(conversation(id).getHandoffReason()).isNull();
        assertThat(handoffOutboxCount(id)).isZero();
    }

    @Test
    @DisplayName("배송 조회 중 닫히면 배송 답변을 저장하지 않는다")
    void dropsAShipmentAnswerFoundAfterTheClose() {
        long id = open();
        when(shipments.findOrder(ORDER, member)).thenReturn(Optional.of(OrderStage.SHIPPING));
        when(shipments.findShipment(ORDER, member)).thenAnswer(call -> {
            onAnotherThread(this::withdraw);
            return Optional.of(ShipmentState.IN_TRANSIT);
        });

        web.appendWithFaq(id, member, null, key(), "Track order " + ORDER, true);

        verify(shipments).findShipment(ORDER, member);
        assertClosedWithOnlyTheCustomerMessage(id);
    }

    @Test
    @DisplayName("자동 이관이 먼저 커밋됐으면 대기 상태에서 닫고, 이미 쌓인 이관 알림 한 건은 남는다")
    void closesAnAutomaticHandoffAndKeepsItsOutboxRow() {
        publishFaq();
        long id = open();
        when(faqDecision.permitsAnswer(eq(id), anyLong(), anyString())).thenThrow(new IllegalStateException("synthetic decision failure"));
        web.appendWithFaq(id, member, null, key(), QUESTION, true);
        assertThat(conversation(id).getStatus()).isEqualTo(WAITING_AGENT);

        withdraw();

        assertThat(conversation(id).getStatus()).isEqualTo(CLOSED);
        assertThat(conversation(id).getHandoffReason()).isEqualTo(HandoffReason.AI_FAILURE);
        assertThat(history(id)).hasSize(2).last().satisfies(event -> assertSystemClose(event, WAITING_AGENT));
        assertThat(handoffOutboxCount(id)).isOne();
    }

    @Test
    @DisplayName("지표 — 종료 건수와 자동 해결률 분모만 늘고, 운영자 전이 · 고객 확인에는 들지 않는다")
    void countsAsAnUnclassifiedTerminalInMetrics() {
        Instant from = clock.instant().minus(Duration.ofHours(1));
        Instant to = from.plus(Duration.ofHours(2));
        Instant asOf = from.plus(Duration.ofDays(3));
        long id = open();
        web.append(id, member, null, key(), "synthetic question");
        var countsBefore = metrics.read(from, to, asOf);
        var evidenceBefore = evidence.read(from, to, asOf);
        var automaticBefore = automaticResolution.read(from, to, asOf, 1);

        withdraw();

        var countsAfter = metrics.read(from, to, asOf);
        assertThat(countsAfter.closedCount()).isEqualTo(countsBefore.closedCount() + 1);
        assertThat(countsAfter.resolvedCount()).isEqualTo(countsBefore.resolvedCount());
        var evidenceAfter = evidence.read(from, to, asOf);
        assertThat(evidenceAfter.terminalCount()).isEqualTo(evidenceBefore.terminalCount() + 1);
        assertThat(evidenceAfter.terminalWithoutRecognizedOperatorTransitionCount())
            .isEqualTo(evidenceBefore.terminalWithoutRecognizedOperatorTransitionCount() + 1);
        assertThat(evidenceAfter.terminalWithoutRecordedResolutionCount()).isEqualTo(evidenceBefore.terminalWithoutRecordedResolutionCount() + 1);
        assertThat(evidenceAfter.operatorClosedFromHumanActiveCount()).isEqualTo(evidenceBefore.operatorClosedFromHumanActiveCount());
        assertThat(evidenceAfter.operatorClosedFromWaitingAgentCount()).isEqualTo(evidenceBefore.operatorClosedFromWaitingAgentCount());
        assertThat(evidenceAfter.customerConfirmedCount()).isEqualTo(evidenceBefore.customerConfirmedCount());
        var automaticAfter = automaticResolution.read(from, to, asOf, 1);
        assertThat(automaticAfter.maturedTerminalCount()).isEqualTo(automaticBefore.maturedTerminalCount() + 1);
        assertThat(automaticAfter.confirmedResolutionCount()).isEqualTo(automaticBefore.confirmedResolutionCount());
    }

    private void withdraw() {
        withdrawn.closeConversation(new MemberWithdrawnCommand(UUID.randomUUID(), member));
    }

    private long open() {
        return openFor(member);
    }

    private long openFor(long memberId) {
        return Long.parseLong(web.open(memberId, null, new ConversationOpenCommand(ConversationLocale.EN)).id());
    }

    private long waiting() {
        long id = open();
        web.requestHandoff(id, member, null);
        return id;
    }

    private long humanActive() {
        long id = waiting();
        admin.assign(id, AGENT);
        return id;
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private ConversationEntity conversation(long id) {
        return conversations.findById(id).orElseThrow();
    }

    private List<ConversationEventEntity> history(long id) {
        return events.findByConversationIdOrderByIdAsc(id);
    }

    private List<MessageEntity> messagesOf(long id) {
        return messages.findAll().stream().filter(row -> row.getConversationId() == id).toList();
    }

    private long handoffOutboxCount(long id) {
        return outbox.findAll().stream().filter(row -> row.getAggregateId().equals(Long.toString(id))).count();
    }

    private List<ConversationStreamEvent> published(long id) {
        var capture = ArgumentCaptor.forClass(ConversationStreamEvent.class);
        verify(publisher, atLeast(1)).publish(capture.capture());
        return capture.getAllValues().stream().filter(event -> event.conversationId() == id).toList();
    }

    private void assertClosedWithOnlyTheCustomerMessage(long id) {
        assertThat(conversation(id).getStatus()).isEqualTo(CLOSED);
        assertThat(conversation(id).getLastSeq()).isOne();
        assertThat(messagesOf(id)).extracting(MessageEntity::getAuthorType).containsExactly(MessageAuthorType.CUSTOMER);
        assertThat(history(id)).singleElement().satisfies(event -> assertSystemClose(event, AI_ACTIVE));
    }

    private static void assertSystemClose(ConversationEventEntity event, ConversationStatus from) {
        assertThat(event.getKind()).isEqualTo(ConversationEventKind.STATUS_CHANGED);
        assertThat(event.getFromStatus()).isEqualTo(from);
        assertThat(event.getToStatus()).isEqualTo(CLOSED);
        assertThat(event.getActorType()).isEqualTo(ConversationActorType.SYSTEM);
        assertThat(event.getActorMemberId()).isNull();
    }

    private static void assertRejected(ThrowingCallable request, ConversationErrorCode code) {
        assertThatExceptionOfType(ConversationException.class).isThrownBy(request)
            .satisfies(exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    /** 다른 연결에서 끝까지 커밋한다. */
    private void onAnotherThread(Runnable work) throws Exception {
        executor.submit(work).get(10, SECONDS);
    }

    /** 앞선 트랜잭션의 행 잠금을 실제로 기다리는 세션이 생길 때까지 본다. */
    private void awaitLockWaiter() {
        await().atMost(Duration.ofSeconds(4)).pollInterval(Duration.ofMillis(20)).until(() -> jdbc.queryForObject(
            "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'", Long.class) == 1);
    }

    private void publishFaq() {
        if (!FAQ_PUBLISHED.compareAndSet(false, true)) {
            return;
        }
        Instant now = clock.instant();
        var draft = knowledge.create(KnowledgeType.FAQ, KnowledgeLocale.EN,
            new KnowledgeRevision.Content(QUESTION, ANSWER, KnowledgeCategory.MATERIAL, now.minusSeconds(5), null));
        knowledge.approve(draft.documentId(), 1, draft.version(), AGENT, now);
        knowledge.publish(draft.documentId(), 1, now);
    }

    /** 다른 스레드의 트랜잭션에서 작업을 끝내고 커밋하지 않은 채 잡아 둔다. */
    private final class Held implements AutoCloseable {

        private final CountDownLatch release = new CountDownLatch(1);
        private final Future<?> transaction;

        private Held(Runnable work) throws Exception {
            CountDownLatch entered = new CountDownLatch(1);
            Callable<Void> held = () -> new TransactionTemplate(transactionManager).execute(status -> {
                work.run();
                entered.countDown();
                try {
                    assertThat(release.await(30, SECONDS)).isTrue();
                } catch (InterruptedException exception) {
                    throw new IllegalStateException(exception);
                }
                return null;
            });
            transaction = executor.submit(held);
            if (!entered.await(10, SECONDS)) {
                transaction.get(1, SECONDS);
            }
        }

        private void commit() throws Exception {
            release.countDown();
            transaction.get(10, SECONDS);
        }

        @Override
        public void close() {
            release.countDown();
        }
    }
}
