package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.SupportAdminAuditProcessor;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationAdminPresenter;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationEventRepository;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationRepository;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationAdminResponses;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationStatusChangeCommand;
import com.commercefoundry.domainlayer.conversation.application.mapper.ConversationMapperImpl;
import com.commercefoundry.domainlayer.conversation.application.model.ConversationAdminQuery;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffRequestedWindow;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationAdminFacade;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationInternalFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAdminProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAssignmentEligibilityProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationStreamTicketPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.SupportAssignmentEligibilityPort;
import com.commercefoundry.domainlayer.conversation.adapter.out.event.ConversationEventLocalPublishAdapter;
import com.commercefoundry.global.properties.SupportStreamProperties;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.MessageEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.MessageRepository;
import com.commercefoundry.domainlayer.conversation.application.mapper.MessageMapperImpl;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMessageInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationMessageInternalFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMessageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.MessageContentPolicy;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import org.springframework.dao.DataIntegrityViolationException;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.HandoffReason;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import com.commercefoundry.domainlayer.guestsession.adapter.out.crypto.GuestSessionCryptoAdapter;
import com.commercefoundry.domainlayer.guestsession.adapter.out.persistence.GuestSessionStoreAdapter;
import com.commercefoundry.domainlayer.guestsession.adapter.out.persistence.repository.GuestSessionRepository;
import com.commercefoundry.domainlayer.guestsession.application.mapper.GuestSessionMapperImpl;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.global.config.SupportServiceFeaturesConfig;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 어드민 상담 큐 · 본인 수락 · 상태 변경(#471 A2)을 실제 DB 에서 본다. Facade 는 트랜잭션 없이 Processor 의 시도별 트랜잭션을 쓴다.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({SupportServiceFeaturesConfig.class, ConversationRepositoryAdapter.class, ConversationEventRepositoryAdapter.class,
    ConversationMapperImpl.class, ConversationProcessor.class, ConversationInternalFacade.class, ConversationAdminProcessor.class,
    ConversationAdminFacade.class, ConversationAdminPresenter.class, ConversationAssignmentEligibilityProcessor.class,
    SupportAdminAuditProcessor.class, GuestSessionStoreAdapter.class,
    GuestSessionMapperImpl.class, GuestSessionCryptoAdapter.class, GuestSessionProcessor.class, MessageRepositoryAdapter.class, MessageMapperImpl.class,
    MessageContentPolicy.class, ConversationMessageProcessor.class, ConversationMessageInternalFacade.class,
    ConversationStreamProcessor.class, ConversationEventLocalPublishAdapter.class, ConversationAdminPersistenceContract.Config.class})
abstract class ConversationAdminPersistenceContract {
    protected static final Instant NOW = Instant.parse("2026-11-29T00:00:00Z");
    protected static final long ADMIN = 77L;
    protected static final long OTHER_ADMIN = 78L;
    protected static final String KEY = "12345678-1234-1234-1234-123456789abc";
    protected static final String NEXT_KEY = "12345678-1234-1234-1234-123456789abd";
    @Autowired ConversationInternalUseCase conversations;
    @Autowired ConversationAdminUseCase admin;
    @Autowired ConversationRepository repository;
    @Autowired ConversationEventRepository eventRepository;
    @Autowired GuestSessionRepository guestRepository;
    @Autowired MessageRepository messageRepository;
    @Autowired ConversationMessageInternalUseCase customerMessages;
    @Autowired GuestSessionProcessor guests;
    @Autowired PlatformTransactionManager manager;
    @Autowired Clock clock;
    @MockitoBean SupportAssignmentEligibilityPort eligibility;
    @MockitoSpyBean ConversationEventLocalPublishAdapter streamEvents;
    protected TransactionTemplate tx;

    @TestConfiguration
    static class Config {
        @Bean SnowflakeIdGenerator adminIds() { return new SnowflakeIdGenerator(1, 2); }
        @Bean Clock adminClock() { return mock(Clock.class); }
        // 실시간 전달(#470 PR-1a) — 커밋 뒤 로컬 이벤트는 실제로 내고, 티켓 저장소(Redis)만 대신한다
        @Bean ConversationStreamTicketPort adminStreamTickets() { return mock(ConversationStreamTicketPort.class); }
        @Bean SupportStreamProperties adminStream() { return new SupportStreamProperties(null, null, null, null, null, null, null); }
    }

    @BeforeEach
    void clean() {
        tx = new TransactionTemplate(manager);
        tx.executeWithoutResult(status -> {
            eventRepository.deleteAllInBatch();
            messageRepository.deleteAllInBatch();
            repository.deleteAllInBatch();
            guestRepository.deleteAllInBatch();
        });
        when(clock.instant()).thenReturn(NOW);
    }

    @Test
    void queueListsWaitingOldestFirstAndMineShowsOnlyOwnAssignments() {
        long newer = waiting(11, NOW.minusSeconds(60));
        long older = waiting(12, NOW.minusSeconds(120));
        long ai = conversations.createForMember(13, ConversationLocale.EN).id();
        var credential = guests.issue();
        long guest = conversations.createForGuest(credential.token(), ConversationLocale.KO).id();
        setHandoff(guest, ConversationStatus.WAITING_AGENT, null, NOW.minusSeconds(30));

        var queue = list(null, false, ADMIN, 0, 20);
        assertThat(queue.contents()).extracting(summary -> summary.id())
            .containsExactly(Long.toString(older), Long.toString(newer), Long.toString(guest));
        assertThat(queue.totalElements()).isEqualTo(3);
        assertThat(queue.contents().get(2).customerType().code()).isEqualTo("GUEST");
        assertThat(queue.contents().get(2).memberId()).isNull();
        assertThat(list(ConversationStatus.AI_ACTIVE, false, ADMIN, 0, 20).contents()).extracting(summary -> summary.id())
            .containsExactly(Long.toString(ai));
        assertThat(list(null, false, ADMIN, 1, 2).contents()).hasSize(1);

        admin.assign(older, ADMIN);
        when(clock.instant()).thenReturn(NOW.plusSeconds(1));
        admin.assign(newer, OTHER_ADMIN);
        assertThat(list(ConversationStatus.HUMAN_ACTIVE, true, ADMIN, 0, 20).contents()).extracting(summary -> summary.id())
            .containsExactly(Long.toString(older));
        assertThat(list(ConversationStatus.HUMAN_ACTIVE, false, ADMIN, 0, 20).contents()).hasSize(2);
    }

    @Test
    void waitWindowFiltersBeforePaginationAndPreservesTheTotalOnEveryPage() {
        Instant oldest = NOW.minus(15, ChronoUnit.MINUTES);
        Instant latest = NOW.minus(5, ChronoUnit.MINUTES);
        waiting(11, oldest.minus(1, ChronoUnit.MICROS));
        waiting(12, oldest);
        long first = waiting(13, oldest.plus(1, ChronoUnit.MICROS));
        long tiedFirst = waiting(14, NOW.minus(10, ChronoUnit.MINUTES));
        long tiedSecond = waiting(15, NOW.minus(10, ChronoUnit.MINUTES));
        long nearLatest = waiting(16, latest.minus(1, ChronoUnit.MICROS));
        long last = waiting(17, latest);
        waiting(18, latest.plus(1, ChronoUnit.MICROS));
        long active = waiting(19, latest);
        setHandoff(active, ConversationStatus.HUMAN_ACTIVE, ADMIN, latest);

        var window = new HandoffRequestedWindow(oldest, latest);
        var firstPage = admin.list(new ConversationAdminQuery(null, false, 0, 2, window, null, null), ADMIN);
        assertThat(firstPage.contents()).extracting(ConversationAdminResponses.Summary::id)
            .containsExactly(Long.toString(first), Long.toString(tiedFirst));
        assertThat(firstPage.totalElements()).isEqualTo(5);
        assertThat(firstPage.totalPages()).isEqualTo(3);

        when(clock.instant()).thenReturn(NOW.plus(1, ChronoUnit.HOURS));
        var secondPage = admin.list(new ConversationAdminQuery(null, false, 1, 2, window, null, null), ADMIN);
        assertThat(secondPage.contents()).extracting(ConversationAdminResponses.Summary::id)
            .containsExactly(Long.toString(tiedSecond), Long.toString(nearLatest));
        assertThat(secondPage.totalElements()).isEqualTo(5);

        var lastPage = admin.list(new ConversationAdminQuery(null, false, 2, 2, window, null, null), ADMIN);
        assertThat(lastPage.contents()).extracting(ConversationAdminResponses.Summary::id).containsExactly(Long.toString(last));
        assertThat(lastPage.totalElements()).isEqualTo(5);

        var outOfRange = admin.list(new ConversationAdminQuery(null, false, 3, 2, window, null, null), ADMIN);
        assertThat(outOfRange.contents()).isEmpty();
        assertThat(outOfRange.totalElements()).isEqualTo(5);
        assertThat(outOfRange.totalPages()).isEqualTo(3);
    }

    @Test
    void minimumOnlyWaitWindowExcludesUnknownAndFutureRequestsAndKeepsTheAssigneeFilter() {
        long older = waiting(11, NOW.minus(30, ChronoUnit.MINUTES));
        long atAsOf = waiting(12, NOW);
        waiting(13, NOW.plus(1, ChronoUnit.MICROS));
        waiting(14, null);
        var noMaximum = new HandoffRequestedWindow(null, NOW);

        var queue = admin.list(new ConversationAdminQuery(ConversationStatus.WAITING_AGENT, false, 0, 20, noMaximum, null, null), ADMIN);
        assertThat(queue.contents()).extracting(ConversationAdminResponses.Summary::id).containsExactly(Long.toString(older), Long.toString(atAsOf));
        assertThat(queue.totalElements()).isEqualTo(2);
        assertThat(list(ConversationStatus.WAITING_AGENT, false, ADMIN, 0, 20).totalElements()).isEqualTo(4);

        var mine = admin.list(new ConversationAdminQuery(ConversationStatus.WAITING_AGENT, true, 0, 20, noMaximum, null, null), ADMIN);
        assertThat(mine.contents()).isEmpty();
        assertThat(mine.totalElements()).isZero();
    }

    @Test
    void inquiryFilterCombinesWithEveryQueueConditionAndLeavesOutUnclassifiedConversations() {
        long delivery = inquiry(11, NOW.minus(40, ChronoUnit.MINUTES), "배송 언제 와요");
        long deliveryIncident = inquiry(12, NOW.minus(30, ChronoUnit.MINUTES), "오배송 됐어요");
        long orderChange = inquiry(13, NOW.minus(20, ChronoUnit.MINUTES), "주문 취소해 주세요");
        long lateDelivery = inquiry(14, NOW.minus(10, ChronoUnit.MINUTES), "택배 조회하고 싶어요");
        long unclassified = waiting(15, NOW.minus(50, ChronoUnit.MINUTES));

        assertThat(ids(filtered(null, false, 0, 20, null, null, null))).containsExactly(unclassified, delivery, deliveryIncident, orderChange, lateDelivery);
        assertFiltered(filtered(null, false, 0, 20, null, InquiryCategory.DELIVERY, null), 3, delivery, deliveryIncident, lateDelivery);
        assertFiltered(filtered(null, false, 0, 20, null, null, InquiryUrgency.NORMAL), 2, delivery, lateDelivery);
        assertFiltered(filtered(null, false, 0, 20, null, InquiryCategory.DELIVERY, InquiryUrgency.URGENT), 1, deliveryIncident);
        assertFiltered(filtered(null, false, 0, 20, null, InquiryCategory.SIZE, null), 0);
        // 페이지마다 같은 조건의 전체 건수
        assertFiltered(filtered(null, false, 0, 2, null, InquiryCategory.DELIVERY, null), 3, delivery, deliveryIncident);
        assertFiltered(filtered(null, false, 1, 2, null, InquiryCategory.DELIVERY, null), 3, lateDelivery);
        assertFiltered(filtered(null, false, 2, 2, null, InquiryCategory.DELIVERY, null), 3);

        var window = new HandoffRequestedWindow(NOW.minus(40, ChronoUnit.MINUTES), NOW.minus(15, ChronoUnit.MINUTES));
        assertFiltered(filtered(null, false, 0, 20, window, InquiryCategory.DELIVERY, null), 1, deliveryIncident);
        assertFiltered(filtered(null, false, 0, 20, window, null, InquiryUrgency.ELEVATED), 1, orderChange);

        admin.assign(delivery, ADMIN);
        admin.assign(deliveryIncident, OTHER_ADMIN);
        admin.assign(orderChange, ADMIN);
        assertFiltered(filtered(ConversationStatus.HUMAN_ACTIVE, true, 0, 20, null, InquiryCategory.DELIVERY, null), 1, delivery);
        assertFiltered(filtered(ConversationStatus.HUMAN_ACTIVE, false, 0, 20, null, InquiryCategory.DELIVERY, null), 2, delivery, deliveryIncident);
        assertFiltered(filtered(ConversationStatus.HUMAN_ACTIVE, true, 0, 20, window, InquiryCategory.ORDER, InquiryUrgency.ELEVATED), 1, orderChange);
        assertFiltered(filtered(null, false, 0, 20, null, InquiryCategory.DELIVERY, null), 1, lateDelivery);

        var summary = admin.get(deliveryIncident).conversation();
        assertThat(summary.category().name()).isEqualTo("배송");
        assertThat(summary.urgency().name()).isEqualTo("긴급");
        assertThat(admin.get(unclassified).conversation().category()).isNull();
        assertThat(admin.get(unclassified).conversation().urgency()).isNull();
    }

    /** 분류는 순번을 올리는 UPDATE 한 번에 실린다 — 버전이 메시지마다 1만 오른다. 재생 · 상담원 메시지는 분류를 바꾸지 않는다(#222). */
    @Test
    void customerMessagesAccumulateTheInquiryWithOneVersionStepAndReplaysChangeNothing() {
        long id = conversations.createForMember(11, ConversationLocale.KO).id();
        assertInquiry(id, 0, null, null);

        customerMessages.appendForMember(id, 11, KEY, "배송 언제 와요");
        assertInquiry(id, 1, InquiryCategory.DELIVERY, InquiryUrgency.NORMAL);
        customerMessages.appendForMember(id, 11, NEXT_KEY, "감사합니다");
        assertInquiry(id, 2, InquiryCategory.DELIVERY, InquiryUrgency.NORMAL);
        // 원문에서만 드러난 민감 정보(공개 시험 카드번호)
        customerMessages.appendForMember(id, 11, "12345678-1234-1234-1234-123456789abe", "주문 카드 번호 4111-1111-1111-1111 이에요");
        assertInquiry(id, 3, InquiryCategory.ORDER, InquiryUrgency.ELEVATED);
        customerMessages.appendForMember(id, 11, KEY, "배송 언제 와요");
        assertInquiry(id, 3, InquiryCategory.ORDER, InquiryUrgency.ELEVATED);

        setHandoff(id, ConversationStatus.WAITING_AGENT, null, NOW);
        admin.assign(id, ADMIN);
        long version = repository.findById(id).orElseThrow().getVersion();
        admin.sendMessage(id, "12345678-1234-1234-1234-123456789abf", "오배송 건은 바로 교환해 드릴게요", ADMIN);
        assertInquiry(id, version + 1, InquiryCategory.ORDER, InquiryUrgency.ELEVATED);
    }

    @Test
    void databaseRejectsAHalfFilledInquiry() {
        long id = conversations.createForMember(11, ConversationLocale.KO).id();
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            var current = repository.findById(id).orElseThrow();
            repository.saveAndFlush(ConversationEntity.builder().id(id).memberId(current.getMemberId()).locale(current.getLocale())
                .channel(current.getChannel()).status(current.getStatus()).lastSeq(current.getLastSeq()).version(current.getVersion())
                .inquiryCategory(InquiryCategory.ORDER).build());
        })).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void designatedAssignmentAndReassignmentPersistActorAndTarget() {
        long id = waiting(11, NOW.minusSeconds(60));
        when(eligibility.isEligible(OTHER_ADMIN)).thenReturn(true);
        when(eligibility.isEligible(ADMIN)).thenReturn(true);

        var assigned = admin.assignTo(id, OTHER_ADMIN, ADMIN);
        assertThat(assigned.conversation().assigneeMemberId()).isEqualTo(Long.toString(OTHER_ADMIN));
        assertThat(assigned.events()).singleElement().satisfies(event -> {
            assertThat(event.kind().code()).isEqualTo("ASSIGNED");
            assertThat(event.fromStatus().code()).isEqualTo("WAITING_AGENT");
            assertThat(event.toStatus().code()).isEqualTo("HUMAN_ACTIVE");
            assertThat(event.actorMemberId()).isEqualTo(Long.toString(ADMIN));
            assertThat(event.assigneeMemberId()).isEqualTo(Long.toString(OTHER_ADMIN));
        });

        var reassigned = admin.assignTo(id, ADMIN, OTHER_ADMIN);
        assertThat(reassigned.conversation().assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
        assertThat(reassigned.events()).hasSize(2);
        var event = reassigned.events().getLast();
        assertThat(event.kind().code()).isEqualTo("ASSIGNED");
        assertThat(event.fromStatus().code()).isEqualTo("HUMAN_ACTIVE");
        assertThat(event.toStatus().code()).isEqualTo("HUMAN_ACTIVE");
        assertThat(event.actorMemberId()).isEqualTo(Long.toString(OTHER_ADMIN));
        assertThat(event.assigneeMemberId()).isEqualTo(Long.toString(ADMIN));

        var version = repository.findById(id).orElseThrow().getVersion();
        assertThat(admin.assignTo(id, ADMIN, OTHER_ADMIN).events()).hasSize(2);
        assertThat(repository.findById(id).orElseThrow().getVersion()).isEqualTo(version);
    }

    @Test
    void selfAcceptanceWinsAgainstOverlappingDesignatedAssignment() throws Exception {
        long id = waiting(11, NOW.minusSeconds(60));
        var lookupStarted = new CountDownLatch(1);
        var completeLookup = new CountDownLatch(1);
        when(eligibility.isEligible(OTHER_ADMIN)).thenAnswer(invocation -> {
            lookupStarted.countDown();
            assertThat(completeLookup.await(5, TimeUnit.SECONDS)).isTrue();
            return true;
        });

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var designated = executor.submit(() -> failure(() -> admin.assignTo(id, OTHER_ADMIN, 99L), ConversationErrorCode.ALREADY_TAKEN));
            try {
                assertThat(lookupStarted.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(admin.assign(id, ADMIN).conversation().assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
            } finally {
                completeLookup.countDown();
            }
            designated.get(5, TimeUnit.SECONDS);
        }

        assertThat(admin.get(id).conversation().assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
        assertThat(eventRepository.count()).isEqualTo(1);
    }

    @Test
    void onlyOneOverlappingReassignmentCanReplaceTheIncumbent() throws Exception {
        long id = waiting(11, NOW.minusSeconds(60));
        admin.assign(id, ADMIN);
        long otherTarget = 99L;
        var lookupStarted = new CountDownLatch(1);
        var completeLookup = new CountDownLatch(1);
        when(eligibility.isEligible(otherTarget)).thenAnswer(invocation -> {
            lookupStarted.countDown();
            assertThat(completeLookup.await(5, TimeUnit.SECONDS)).isTrue();
            return true;
        });
        when(eligibility.isEligible(OTHER_ADMIN)).thenReturn(true);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var later = executor.submit(() -> failure(() -> admin.assignTo(id, otherTarget, ADMIN), ConversationErrorCode.ALREADY_TAKEN));
            try {
                assertThat(lookupStarted.await(5, TimeUnit.SECONDS)).isTrue();
                var winner = admin.assignTo(id, OTHER_ADMIN, ADMIN);
                assertThat(winner.conversation().status().code()).isEqualTo("HUMAN_ACTIVE");
                assertThat(winner.conversation().assigneeMemberId()).isEqualTo(Long.toString(OTHER_ADMIN));
            } finally {
                completeLookup.countDown();
            }
            later.get(5, TimeUnit.SECONDS);
        }

        var detail = admin.get(id);
        assertThat(detail.conversation().assigneeMemberId()).isEqualTo(Long.toString(OTHER_ADMIN));
        assertThat(detail.events()).hasSize(2);
        assertThat(detail.events().getLast().assigneeMemberId()).isEqualTo(Long.toString(OTHER_ADMIN));
    }

    @Test
    void assignIsSelfIdempotentAndOthersLose() {
        long id = waiting(11, NOW.minusSeconds(60));
        var assigned = admin.assign(id, ADMIN);
        assertThat(assigned.conversation().status().code()).isEqualTo("HUMAN_ACTIVE");
        assertThat(assigned.conversation().assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
        assertThat(assigned.events()).singleElement().satisfies(event -> {
            assertThat(event.kind().code()).isEqualTo("ASSIGNED");
            assertThat(event.actorType().code()).isEqualTo("ADMIN");
            assertThat(event.actorMemberId()).isEqualTo(Long.toString(ADMIN));
            assertThat(event.assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
            assertThat(event.occurredAt()).isEqualTo(NOW);
        });
        var version = repository.findById(id).orElseThrow().getVersion();

        // 응답 유실 뒤 본인 재요청: 무변경
        assertThat(admin.assign(id, ADMIN).conversation().assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
        assertThat(repository.findById(id).orElseThrow().getVersion()).isEqualTo(version);
        assertThat(eventRepository.count()).isEqualTo(1);

        failure(() -> admin.assign(id, OTHER_ADMIN), ConversationErrorCode.ALREADY_TAKEN);
        long ai = conversations.createForMember(12, ConversationLocale.KO).id();
        failure(() -> admin.assign(ai, ADMIN), ConversationErrorCode.ALREADY_TAKEN);
        failure(() -> admin.assign(9_999L, ADMIN), ConversationErrorCode.NOT_FOUND);
        failure(() -> admin.get(9_999L), ConversationErrorCode.NOT_FOUND);
        assertThat(eventRepository.count()).isEqualTo(1);
    }

    @Test
    void statusChangesFollowTheTransitionTableAndRecordEvents() {
        long waitingToClose = waiting(11, NOW.minusSeconds(60));
        var closed = changeStatus(waitingToClose, ConversationStatus.CLOSED, ADMIN);
        assertThat(closed.conversation().status().code()).isEqualTo("CLOSED");
        assertThat(closed.events()).singleElement().satisfies(event -> {
            assertThat(event.kind().code()).isEqualTo("STATUS_CHANGED");
            assertThat(event.fromStatus().code()).isEqualTo("WAITING_AGENT");
            assertThat(event.toStatus().code()).isEqualTo("CLOSED");
        });
        // 같은 상태 재요청은 무변경, 종료 뒤 해결은 표 밖
        assertThat(changeStatus(waitingToClose, ConversationStatus.CLOSED, ADMIN).events()).hasSize(1);
        failure(() -> changeStatus(waitingToClose, ConversationStatus.RESOLVED, ADMIN), ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        verify(streamEvents).publish(ConversationStreamEvent.statusChanged(waitingToClose, ConversationStatus.CLOSED, 0));

        long active = waiting(12, NOW.minusSeconds(30));
        admin.assign(active, ADMIN);
        var resolved = changeStatus(active, ConversationStatus.RESOLVED, OTHER_ADMIN);
        assertThat(resolved.conversation().status().code()).isEqualTo("RESOLVED");
        assertThat(resolved.conversation().assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
        assertThat(resolved.events()).extracting(event -> event.kind().code()).containsExactly("ASSIGNED", "STATUS_CHANGED");
        assertThat(resolved.events().get(1).actorMemberId()).isEqualTo(Long.toString(OTHER_ADMIN));
        var resolvedVersion = repository.findById(active).orElseThrow().getVersion();
        assertThat(changeStatus(active, ConversationStatus.RESOLVED, OTHER_ADMIN).events()).isEqualTo(resolved.events());
        assertThat(repository.findById(active).orElseThrow().getVersion()).isEqualTo(resolvedVersion);
        failure(() -> changeStatus(active, ConversationStatus.CLOSED, ADMIN), ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        verify(streamEvents).publish(ConversationStreamEvent.statusChanged(active, ConversationStatus.RESOLVED, 0));

        long ai = conversations.createForMember(13, ConversationLocale.KO).id();
        failure(() -> changeStatus(ai, ConversationStatus.RESOLVED, ADMIN), ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        failure(() -> changeStatus(ai, ConversationStatus.CLOSED, ADMIN), ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        assertThat(repository.findById(ai).orElseThrow().getStatus()).isEqualTo(ConversationStatus.AI_ACTIVE);
    }

    @Test
    void detailShowsHandoffHistoryWithoutMessageBodies() {
        long id = waiting(11, NOW.minusSeconds(60));
        tx.executeWithoutResult(status -> eventRepository.saveAndFlush(
            com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEventEntity.builder().id(1L).conversationId(id)
                .kind(ConversationEventKind.HANDOFF_REQUESTED).fromStatus(ConversationStatus.AI_ACTIVE).toStatus(ConversationStatus.WAITING_AGENT)
                .actorType(ConversationActorType.CUSTOMER).actorMemberId(11L).reason(HandoffReason.CUSTOMER_REQUEST).occurredAt(NOW.minusSeconds(60))
                .build()));
        var detail = admin.get(id);
        assertThat(detail.conversation().handoffReason().name()).isEqualTo("고객 요청");
        assertThat(detail.conversation().handoffRequestedAt()).isEqualTo(NOW.minusSeconds(60));
        assertThat(detail.events()).singleElement().satisfies(event -> {
            assertThat(event.kind().name()).isEqualTo("상담원 연결 요청");
            assertThat(event.actorType().name()).isEqualTo("회원 고객");
            assertThat(event.reason().code()).isEqualTo("CUSTOMER_REQUEST");
        });
    }

    @Test
    void onlyTheAssignedAgentWritesWhileHumanActiveAndReplaysSurviveClosing() {
        long id = waiting(11, NOW.minusSeconds(60));
        failure(() -> admin.sendMessage(id, KEY, "안녕하세요", ADMIN), ConversationErrorCode.NOT_ASSIGNEE);
        admin.assign(id, ADMIN);
        failure(() -> admin.sendMessage(id, KEY, "안녕하세요", OTHER_ADMIN), ConversationErrorCode.NOT_ASSIGNEE);

        var sent = admin.sendMessage(id, KEY, "연락처 010-1234-5678 로 안내드릴게요", ADMIN);
        assertThat(sent.seq()).isEqualTo(1);
        assertThat(sent.authorType().code()).isEqualTo("AGENT");
        assertThat(sent.content()).isEqualTo("연락처 [PHONE] 로 안내드릴게요");
        var stored = messageRepository.findByConversationIdAndClientMessageId(id, KEY).orElseThrow();
        assertThat(stored.getAuthorType()).isEqualTo(MessageAuthorType.AGENT);
        assertThat(stored.getAuthorMemberId()).isEqualTo(ADMIN);
        assertThat(stored.getAuthorGuestSessionId()).isNull();

        // 같은 키 재생은 종료 뒤에도 같은 메시지, 다른 본문은 충돌, 새 키는 거절
        changeStatus(id, ConversationStatus.RESOLVED, ADMIN);
        assertThat(admin.sendMessage(id, KEY, "연락처 010-9999-8888 로 안내드릴게요", ADMIN)).isEqualTo(sent);
        failure(() -> admin.sendMessage(id, KEY, "다른 본문", ADMIN), ConversationErrorCode.MESSAGE_CONFLICT);
        failure(() -> admin.sendMessage(id, NEXT_KEY, "추가 안내", ADMIN), ConversationErrorCode.NOT_ASSIGNEE);
        failure(() -> admin.sendMessage(9_999L, NEXT_KEY, "추가 안내", ADMIN), ConversationErrorCode.NOT_FOUND);
        failure(() -> admin.sendMessage(id, "not-a-uuid", "추가 안내", ADMIN), ConversationErrorCode.INVALID_MESSAGE_KEY);
        assertThat(messageRepository.count()).isEqualTo(1);
    }

    @Test
    void customerAndAgentShareOneSequenceAndKeysDoNotCrossAuthors() {
        long id = waiting(11, NOW.minusSeconds(60));
        admin.assign(id, ADMIN);
        customerMessages.appendForMember(id, 11, KEY, "문의드려요");
        failure(() -> admin.sendMessage(id, KEY, "문의드려요", ADMIN), ConversationErrorCode.MESSAGE_CONFLICT);
        admin.sendMessage(id, NEXT_KEY, "확인해 드릴게요", ADMIN);
        failure(() -> customerMessages.appendForMember(id, 11, NEXT_KEY, "확인해 드릴게요"), ConversationErrorCode.MESSAGE_CONFLICT);

        var page = admin.messages(id, 0, 20);
        assertThat(page.messages()).extracting(message -> message.authorType().code()).containsExactly("CUSTOMER", "AGENT");
        assertThat(page.messages()).extracting(ConversationAdminResponses.Message::seq).containsExactly(1L, 2L);
        assertThat(page.lastSeq()).isEqualTo(2);
        assertThat(page.hasNext()).isFalse();
        assertThat(admin.messages(id, 0, 1).nextCursor()).isEqualTo(1);
        assertThat(customerMessages.getForMember(id, 11, 0, 20).messages()).extracting(message -> message.authorType())
            .containsExactly(MessageAuthorType.CUSTOMER, MessageAuthorType.AGENT);
        failure(() -> admin.messages(id, 3, 20), ConversationErrorCode.INVALID_MESSAGE_CURSOR);
        failure(() -> admin.messages(id, 0, 101), ConversationErrorCode.INVALID_MESSAGE_PAGE_SIZE);
        failure(() -> admin.messages(9_999L, 0, 20), ConversationErrorCode.NOT_FOUND);
    }

    @Test
    void databaseRejectsAgentMessageWithoutAgentMember() {
        long id = conversations.createForMember(11, ConversationLocale.KO).id();
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> messageRepository.saveAndFlush(MessageEntity.builder().id(500L).conversationId(id)
            .seq(1).authorType(MessageAuthorType.AGENT).authorGuestSessionId(6L).status(MessageStatus.COMPLETED).clientMessageId(KEY).content("x").build())))
            .isInstanceOf(DataIntegrityViolationException.class);
        tx.executeWithoutResult(status -> messageRepository.saveAndFlush(MessageEntity.builder().id(501L).conversationId(id).seq(1)
            .authorType(MessageAuthorType.AGENT).authorMemberId(ADMIN).status(MessageStatus.COMPLETED).clientMessageId(KEY).content("x").build()));
        assertThat(messageRepository.count()).isEqualTo(1);
    }

    /** 직전 대화(#1783) — 같은 회원의 앞선 대화 중 가장 최근 1건. 다른 회원 · 이후 대화는 고르지 않는다. */
    @Test
    void memberDetailCarriesOnlyTheirClosestEarlierConversation() {
        long first = ended(conversations.createForMember(11, ConversationLocale.KO).id());
        long second = waiting(11, NOW.minusSeconds(60));
        admin.assign(second, ADMIN);
        changeStatus(second, ConversationStatus.RESOLVED, ADMIN);
        long other = conversations.createForMember(12, ConversationLocale.KO).id();
        long third = conversations.createForMember(11, ConversationLocale.EN).id();
        assertThat(third).isGreaterThan(other);

        assertThat(admin.get(first).previousConversation()).isNull();
        assertThat(admin.get(second).previousConversation().id()).isEqualTo(Long.toString(first));
        assertThat(admin.get(other).previousConversation()).isNull();
        assertThat(admin.get(third).previousConversation()).isEqualTo(admin.get(second).conversation()).satisfies(previous -> {
            assertThat(previous.id()).isEqualTo(Long.toString(second));
            assertThat(previous.status().code()).isEqualTo("RESOLVED");
            assertThat(previous.memberId()).isEqualTo("11");
            assertThat(previous.assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
        });
        // 쓰기 응답도 다시 읽은 상세라 같은 칸을 싣는다
        setHandoff(third, ConversationStatus.WAITING_AGENT, null, NOW);
        assertThat(admin.assign(third, ADMIN).previousConversation().id()).isEqualTo(Long.toString(second));
    }

    /** 비회원은 같은 세션 안에서만 잇는다. 회원 아이디와 비회원 세션 아이디의 숫자가 같아도 서로의 대화를 고르지 않는다(#1783). */
    @Test
    void guestDetailStaysInsideItsSessionEvenWhenAMemberHasTheSameNumber() {
        var guest = guests.issue();
        var stranger = guests.issue();
        long guestFirst = ended(conversations.createForGuest(guest.token(), ConversationLocale.KO).id());
        long sameNumber = repository.findById(guestFirst).orElseThrow().getGuestSessionId();
        long memberFirst = ended(conversations.createForMember(sameNumber, ConversationLocale.KO).id());
        long strangerFirst = ended(conversations.createForGuest(stranger.token(), ConversationLocale.KO).id());
        long guestSecond = conversations.createForGuest(guest.token(), ConversationLocale.KO).id();
        long memberSecond = conversations.createForMember(sameNumber, ConversationLocale.KO).id();
        long strangerSecond = conversations.createForGuest(stranger.token(), ConversationLocale.KO).id();

        assertThat(admin.get(guestFirst).previousConversation()).isNull();
        assertThat(admin.get(memberFirst).previousConversation()).isNull();
        assertThat(admin.get(guestSecond).previousConversation()).satisfies(previous -> {
            assertThat(previous.id()).isEqualTo(Long.toString(guestFirst));
            assertThat(previous.customerType().code()).isEqualTo("GUEST");
            assertThat(previous.memberId()).isNull();
        });
        assertThat(admin.get(memberSecond).previousConversation().id()).isEqualTo(Long.toString(memberFirst));
        assertThat(admin.get(strangerSecond).previousConversation().id()).isEqualTo(Long.toString(strangerFirst));
    }

    private long inquiry(long memberId, Instant requestedAt, String content) {
        long id = conversations.createForMember(memberId, ConversationLocale.KO).id();
        customerMessages.appendForMember(id, memberId, KEY, content);
        setHandoff(id, ConversationStatus.WAITING_AGENT, null, requestedAt);
        return id;
    }

    private PageResponse<ConversationAdminResponses.Summary> filtered(ConversationStatus status, boolean mine, int page, int size,
                                                                      HandoffRequestedWindow window, InquiryCategory category, InquiryUrgency urgency) {
        return admin.list(new ConversationAdminQuery(status, mine, page, size, window, category, urgency), ADMIN);
    }

    private static List<Long> ids(PageResponse<ConversationAdminResponses.Summary> page) {
        return page.contents().stream().map(summary -> Long.valueOf(summary.id())).toList();
    }

    private static void assertFiltered(PageResponse<ConversationAdminResponses.Summary> page, long total, Long... expected) {
        assertThat(ids(page)).containsExactly(expected);
        assertThat(page.totalElements()).isEqualTo(total);
    }

    private void assertInquiry(long id, long version, InquiryCategory category, InquiryUrgency urgency) {
        var stored = repository.findById(id).orElseThrow();
        assertThat(stored.getVersion()).isEqualTo(version);
        assertThat(stored.getInquiryCategory()).isEqualTo(category);
        assertThat(stored.getInquiryUrgency()).isEqualTo(urgency);
    }

    private long ended(long id) {
        setHandoff(id, ConversationStatus.WAITING_AGENT, null, NOW);
        changeStatus(id, ConversationStatus.CLOSED, ADMIN);
        return id;
    }

    private PageResponse<ConversationAdminResponses.Summary> list(ConversationStatus status, boolean mine, long actor, int page, int size) {
        return admin.list(new ConversationAdminQuery(status, mine, page, size, null, null, null), actor);
    }

    private ConversationAdminResponses.Detail changeStatus(long id, ConversationStatus target, long actor) {
        return admin.changeStatus(id, new ConversationStatusChangeCommand(target), actor);
    }

    /** 회원 대화를 만들고 상담원 대기로 둔다(고객 이관 경로는 #471 A1 계약이 본다). */
    protected long waiting(long memberId, Instant requestedAt) {
        long id = conversations.createForMember(memberId, ConversationLocale.KO).id();
        setHandoff(id, ConversationStatus.WAITING_AGENT, null, requestedAt);
        return id;
    }

    protected void setHandoff(long id, ConversationStatus state, Long assignee, Instant requestedAt) {
        tx.executeWithoutResult(status -> {
            var current = repository.findById(id).orElseThrow();
            repository.saveAndFlush(ConversationEntity.builder().id(id).memberId(current.getMemberId()).guestSessionId(current.getGuestSessionId())
                .locale(current.getLocale()).channel(current.getChannel()).status(state).lastSeq(current.getLastSeq()).version(current.getVersion())
                .assigneeMemberId(assignee).handoffReason(requestedAt == null ? null : HandoffReason.CUSTOMER_REQUEST)
                .handoffRequestedAt(requestedAt).inquiryCategory(current.getInquiryCategory()).inquiryUrgency(current.getInquiryUrgency()).build());
        });
    }

    protected void failure(Runnable operation, ConversationErrorCode code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ConversationException.class, error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }
}
