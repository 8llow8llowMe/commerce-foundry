package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationAdminResponses;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationStatusChangeCommand;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.model.ConversationAdminQuery;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffRequestedWindow;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationAgentFirstResponseFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationActorType;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAgentFirstResponse;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.EntityManager;
import java.math.BigInteger;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(SupportMessageTestPostgres.RESOURCE_LOCK)
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ConversationMetricsReadAdapter.class, ConversationMetricsProcessor.class, ConversationAgentFirstResponseFacade.class})
@TestPropertySource(properties = {
    "spring.datasource.type=com.zaxxer.hikari.HikariDataSource",
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.jpa.properties.hibernate.session_factory.statement_inspector="
        + "com.commercefoundry.domainlayer.conversation.adapter.out.persistence.ConversationAdminPostgresPersistenceTest$SqlProbe",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
class ConversationAdminPostgresPersistenceTest extends ConversationAdminPersistenceContract {
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = SupportMessageTestPostgres.instance();

    @Autowired ConversationAgentFirstResponseFacade firstResponse;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;

    @BeforeAll
    static void verifySharedDatabaseIsEmpty(@Autowired JdbcTemplate jdbc) {
        SupportMessageTestPostgres.assertEmpty(jdbc);
    }

    @AfterAll
    static void clearCommittedRows(@Autowired JdbcTemplate jdbc, @Autowired PlatformTransactionManager transactionManager) {
        SupportMessageTestPostgres.clearCommittedRows(jdbc, transactionManager);
    }

    @Test
    void waitingConversationCannotBeResolvedWithoutAnAssignment() {
        long id = waiting(11, NOW.minusSeconds(60));
        var waiting = repository.findById(id).orElseThrow();
        var resolve = new ConversationStatusChangeCommand(ConversationStatus.RESOLVED);

        var audit = auditLines(() -> failure(() -> admin.changeStatus(id, resolve, ADMIN),
            ConversationErrorCode.TRANSITION_NOT_ALLOWED));

        var stored = repository.findById(id).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(ConversationStatus.WAITING_AGENT);
        assertThat(stored.getVersion()).isEqualTo(waiting.getVersion());
        assertThat(stored.getAssigneeMemberId()).isNull();
        assertThat(eventRepository.findByConversationIdOrderByIdAsc(id)).isEmpty();
        verifyNoInteractions(streamEvents);
        assertThat(audit).containsExactly(auditLine("CONVERSATION_STATUS_CHANGE", ADMIN, id, "FAILURE"));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void failedClosureStaysOutsideRetentionCountsAndLogsOnlyAllowedMetadata(CapturedOutput output) {
        long owner = 470_136_501L;
        long id = waiting(owner, NOW.minusSeconds(60));
        String firstBody = "fixture470-retention-email-body";
        String secondBody = "fixture470-retention-phone-body";
        String email = "fixture470-retention-mail@example.test";
        String phone = "010-0000-0470";
        customerMessages.appendForMember(id, owner, KEY, firstBody + " " + email);
        customerMessages.appendForMember(id, owner, NEXT_KEY, secondBody + " " + phone);
        assertThat(messageRepository.findByConversationIdAndClientMessageId(id, KEY).orElseThrow().getContent())
            .isEqualTo(firstBody + " [EMAIL]");
        assertThat(messageRepository.findByConversationIdAndClientMessageId(id, NEXT_KEY).orElseThrow().getContent())
            .isEqualTo(secondBody + " [PHONE]");

        var cutoff = NOW.plus(1, ChronoUnit.MICROS);
        var notACandidate = new ConversationRetentionObservation(0, 0, false);
        assertRetentionCounts(cutoff, notACandidate);
        var waiting = repository.findById(id).orElseThrow();
        assertThat(waiting.getOpenMemberId()).isEqualTo(owner);
        var close = new ConversationStatusChangeCommand(ConversationStatus.CLOSED);
        var closedEvent = ConversationStreamEvent.statusChanged(id, ConversationStatus.CLOSED, 2);
        var failureAudit = auditLine("CONVERSATION_STATUS_CHANGE", ADMIN, id, "FAILURE");
        var successAudit = auditLine("CONVERSATION_STATUS_CHANGE", ADMIN, id, "SUCCESS");

        // PostgreSQL이 이 대화의 종료 이력 INSERT를 거절하게 한다.
        jdbc.execute("""
            alter table support.support_conversation_event add constraint ck_test_reject_closing_history
            check (conversation_id <> %d or kind <> 'STATUS_CHANGED') not valid
            """.formatted(id));
        try {
            var diagnostics = logEvents("org.hibernate.orm.jdbc.error", () -> {
                var audit = auditLines(() -> assertThatThrownBy(() -> admin.changeStatus(id, close, ADMIN))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .rootCause()
                    .isInstanceOfSatisfying(SQLException.class, cause -> {
                        assertThat(cause.getSQLState()).isEqualTo("23514");
                        assertThat(cause.getMessage()).contains("ck_test_reject_closing_history");
                    }));
                assertThat(audit).containsExactly(failureAudit);
            });
            assertThat(diagnostics).extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(message -> assertThat(message).contains("SQLState: 23514"))
                .anySatisfy(message -> assertThat(message).contains("ck_test_reject_closing_history"));

            var stored = repository.findById(id).orElseThrow();
            assertThat(stored.getStatus()).isEqualTo(ConversationStatus.WAITING_AGENT);
            assertThat(stored.getVersion()).isEqualTo(waiting.getVersion());
            assertThat(stored.getOpenMemberId()).isEqualTo(waiting.getOpenMemberId());
            assertThat(stored.getLastSeq()).isEqualTo(2);
            assertThat(eventRepository.findByConversationIdOrderByIdAsc(id)).isEmpty();
            assertRetentionCounts(cutoff, notACandidate);
            verifyNoInteractions(streamEvents);
        } finally {
            jdbc.execute("alter table support.support_conversation_event drop constraint ck_test_reject_closing_history");
        }

        var audit = auditLines(() -> admin.changeStatus(id, close, ADMIN));
        var closed = repository.findById(id).orElseThrow();
        assertThat(closed.getStatus()).isEqualTo(ConversationStatus.CLOSED);
        assertThat(closed.getVersion()).isEqualTo(waiting.getVersion() + 1);
        assertThat(closed.getOpenMemberId()).isNull();
        assertThat(closed.getLastSeq()).isEqualTo(2);
        assertThat(eventRepository.findByConversationIdOrderByIdAsc(id)).singleElement().satisfies(event -> {
            assertThat(event.getKind()).isEqualTo(ConversationEventKind.STATUS_CHANGED);
            assertThat(event.getFromStatus()).isEqualTo(ConversationStatus.WAITING_AGENT);
            assertThat(event.getToStatus()).isEqualTo(ConversationStatus.CLOSED);
            assertThat(event.getActorType()).isEqualTo(ConversationActorType.ADMIN);
            assertThat(event.getActorMemberId()).isEqualTo(ADMIN);
        });
        verify(streamEvents).publish(closedEvent);
        verifyNoMoreInteractions(streamEvents);
        assertThat(audit).containsExactly(successAudit);
        assertRetentionCounts(cutoff, new ConversationRetentionObservation(1, 2, false));

        String logs = output.getAll();
        var ordinaryLogs = logs.lines()
            .filter(line -> !(line.contains(" admin.audit ") && (line.endsWith(failureAudit) || line.endsWith(successAudit))));
        assertThat(ordinaryLogs).allSatisfy(line -> assertThat(line).doesNotContain(Long.toString(id), Long.toString(owner), "actorMemberId="));
        assertThat(logs).contains("SQLState: 23514", "ck_test_reject_closing_history")
            .doesNotContain("Failing row contains", firstBody, secondBody, email, phone, "[EMAIL]", "[PHONE]", KEY, NEXT_KEY);
    }

    @Test
    void observesOneFirstAgentReplyAcrossSameKeyRetryAfterResolution() {
        long id = waiting(11, NOW.minusSeconds(60));
        customerMessages.appendForMember(id, 11, KEY, "합성 문의");
        var receiptAt = messageRepository.findByConversationIdAndClientMessageId(id, KEY).orElseThrow().getCreatedAt();
        var to = receiptAt.plusSeconds(1);
        admin.assign(id, ADMIN);
        assertThat(firstResponse.read(receiptAt, to, receiptAt.plus(1, ChronoUnit.MICROS)))
            .isEqualTo(new ConversationAgentFirstResponse(0, 1, 0, BigInteger.ZERO));

        var first = admin.sendMessage(id, NEXT_KEY, "합성 답변", ADMIN);
        var firstAgentAt = messageRepository.findByConversationIdAndClientMessageId(id, NEXT_KEY).orElseThrow().getCreatedAt();
        var asOf = firstAgentAt.plus(1, ChronoUnit.MICROS);
        var expected = new ConversationAgentFirstResponse(1, 0, 0, BigInteger.valueOf(ChronoUnit.MICROS.between(receiptAt, firstAgentAt)));
        assertThat(firstResponse.read(receiptAt, to, asOf)).isEqualTo(expected);

        admin.changeStatus(id, new ConversationStatusChangeCommand(ConversationStatus.RESOLVED), ADMIN);
        assertThat(admin.sendMessage(id, NEXT_KEY, "합성 답변", ADMIN)).isEqualTo(first);
        assertThat(messageRepository.findByConversationIdAndClientMessageId(id, NEXT_KEY).orElseThrow().getCreatedAt())
            .isEqualTo(firstAgentAt);
        assertThat(messageRepository.count()).isEqualTo(2);
        assertThat(firstResponse.read(receiptAt, to, asOf.plusSeconds(60))).isEqualTo(expected);
    }

    @Test
    void waitWindowPageAndCountUseTheSameSnapshotAcrossAnAssignment() {
        long oldest = waiting(11, NOW.minusSeconds(120));
        long next = waiting(12, NOW.minusSeconds(60));
        var query = new ConversationAdminQuery(ConversationStatus.WAITING_AGENT, false, 0, 1, new HandoffRequestedWindow(null, NOW), null, null);

        var page = interleaveBeforeStatement(sql -> sql.startsWith("select count(") && sql.contains(" from support.support_conversation "),
            () -> admin.assign(oldest, ADMIN), () -> admin.list(query, ADMIN));

        assertThat(page.contents()).extracting(ConversationAdminResponses.Summary::id).containsExactly(Long.toString(oldest));
        assertThat(page.totalElements()).isEqualTo(2);
        assertThat(page.totalPages()).isEqualTo(2);

        var refreshed = admin.list(query, ADMIN);
        assertThat(refreshed.contents()).extracting(ConversationAdminResponses.Summary::id).containsExactly(Long.toString(next));
        assertThat(refreshed.totalElements()).isEqualTo(1);
        assertThat(refreshed.totalPages()).isEqualTo(1);
    }

    @Test
    void detailSummaryAndEventsUseTheSameSnapshotAcrossAnAssignment() {
        long id = waiting(11, NOW.minusSeconds(60));

        var detail = interleaveBeforeStatement(sql -> sql.startsWith("select ") && sql.contains(" from support.support_conversation_event "),
            () -> admin.assign(id, ADMIN), () -> admin.get(id));

        assertThat(detail.conversation().status().code()).isEqualTo("WAITING_AGENT");
        assertThat(detail.conversation().assigneeMemberId()).isNull();
        assertThat(detail.events()).isEmpty();

        var refreshed = admin.get(id);
        assertThat(refreshed.conversation().status().code()).isEqualTo("HUMAN_ACTIVE");
        assertThat(refreshed.conversation().assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
        assertThat(refreshed.events()).singleElement().satisfies(event -> {
            assertThat(event.kind().code()).isEqualTo("ASSIGNED");
            assertThat(event.assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
        });
    }

    @RepeatedTest(3)
    void concurrentAcceptsHaveExactlyOneWinnerAndTheLoserGets021() throws Exception {
        long id = waiting(11, NOW.minusSeconds(60));
        var start = new CountDownLatch(1);
        List<Future<String>> attempts = new ArrayList<>();
        try (var executor = Executors.newFixedThreadPool(2)) {
            for (long actor : new long[] {ADMIN, OTHER_ADMIN}) {
                attempts.add(executor.submit(() -> {
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("start signal timed out");
                    }
                    try {
                        return admin.assign(id, actor).conversation().assigneeMemberId();
                    } catch (ConversationException exception) {
                        return exception.getErrorCode().getCode();
                    }
                }));
            }
            start.countDown();
            List<String> results = new ArrayList<>();
            for (Future<String> attempt : attempts) {
                results.add(attempt.get(20, TimeUnit.SECONDS));
            }
            assertThat(results).containsOnlyOnce(ConversationErrorCode.ALREADY_TAKEN.getCode());
            var stored = repository.findById(id).orElseThrow();
            assertThat(stored.getStatus()).isEqualTo(ConversationStatus.HUMAN_ACTIVE);
            assertThat(results).contains(Long.toString(stored.getAssigneeMemberId()));
            assertThat(eventRepository.findByConversationIdOrderByIdAsc(id)).singleElement()
                .satisfies(event -> assertThat(event.getAssigneeMemberId()).isEqualTo(stored.getAssigneeMemberId()));
        }
    }

    @Test
    void resolutionRejectsAnOverlappingReassignmentWithoutCommittingItsHistory() {
        long id = waiting(11, NOW.minusSeconds(60));
        admin.assign(id, ADMIN);
        long target = 79L;
        when(eligibility.isEligible(target)).thenReturn(true);
        var resolve = new ConversationStatusChangeCommand(ConversationStatus.RESOLVED);

        var audit = auditLines(() -> failure(() -> interleaveBeforeStatement(
            ConversationAdminPostgresPersistenceTest::updatesConversation,
            () -> admin.changeStatus(id, resolve, ADMIN), () -> admin.assignTo(id, target, OTHER_ADMIN)),
            ConversationErrorCode.ALREADY_TAKEN));

        var detail = admin.get(id);
        assertThat(detail.conversation().status().code()).isEqualTo("RESOLVED");
        assertThat(detail.conversation().assigneeMemberId()).isEqualTo(Long.toString(ADMIN));
        assertThat(detail.events()).extracting(event -> event.kind().code(), event -> event.fromStatus().code(),
                event -> event.toStatus().code(), ConversationAdminResponses.Event::actorMemberId, ConversationAdminResponses.Event::assigneeMemberId)
            .containsExactly(tuple("ASSIGNED", "WAITING_AGENT", "HUMAN_ACTIVE", Long.toString(ADMIN), Long.toString(ADMIN)),
                tuple("STATUS_CHANGED", "HUMAN_ACTIVE", "RESOLVED", Long.toString(ADMIN), null));
        verify(eligibility).isEligible(target);
        assertThat(audit).containsExactly(
            auditLine("CONVERSATION_STATUS_CHANGE", ADMIN, id, "SUCCESS"),
            auditLine("CONVERSATION_ASSIGN", OTHER_ADMIN, id, "FAILURE"));
    }

    @Test
    void resolutionRetriesAfterAnOverlappingReassignmentAndRetainsTheNewAssignee() {
        long id = waiting(11, NOW.minusSeconds(60));
        admin.assign(id, ADMIN);
        long target = 79L;
        when(eligibility.isEligible(target)).thenReturn(true);
        var resolve = new ConversationStatusChangeCommand(ConversationStatus.RESOLVED);

        var audit = auditLines(() -> {
            var resolved = interleaveBeforeStatement(ConversationAdminPostgresPersistenceTest::updatesConversation,
                () -> admin.assignTo(id, target, OTHER_ADMIN), () -> admin.changeStatus(id, resolve, ADMIN));
            assertThat(resolved.conversation().status().code()).isEqualTo("RESOLVED");
            assertThat(resolved.conversation().assigneeMemberId()).isEqualTo(Long.toString(target));
            assertThat(resolved.events()).extracting(event -> event.kind().code(), event -> event.fromStatus().code(),
                    event -> event.toStatus().code(), ConversationAdminResponses.Event::actorMemberId,
                    ConversationAdminResponses.Event::assigneeMemberId)
                .containsExactly(tuple("ASSIGNED", "WAITING_AGENT", "HUMAN_ACTIVE", Long.toString(ADMIN), Long.toString(ADMIN)),
                    tuple("ASSIGNED", "HUMAN_ACTIVE", "HUMAN_ACTIVE", Long.toString(OTHER_ADMIN), Long.toString(target)),
                    tuple("STATUS_CHANGED", "HUMAN_ACTIVE", "RESOLVED", Long.toString(ADMIN), null));
        });

        assertThat(repository.findById(id).orElseThrow().getAssigneeMemberId()).isEqualTo(target);
        verify(eligibility).isEligible(target);
        assertThat(audit).containsExactly(
            auditLine("CONVERSATION_ASSIGN", OTHER_ADMIN, id, "SUCCESS"),
            auditLine("CONVERSATION_STATUS_CHANGE", ADMIN, id, "SUCCESS"));
    }

    /** 행렬의 시작 상태. 담당자가 있는 상태는 {@link #INCUMBENT} 또는 본인({@link #ADMIN})이 맡고 있다. */
    private enum Start { AI_ACTIVE, WAITING_AGENT, HUMAN_ACTIVE_OTHER, HUMAN_ACTIVE_MINE, RESOLVED, CLOSED }

    /** 어드민 HTTP 가 낼 수 있는 조작 — 본인 수락, 지정 배정(새 운영자 · 현 담당자), 해결, 종료. */
    private enum Operation { ASSIGN_SELF, ASSIGN_TARGET, ASSIGN_INCUMBENT, RESOLVE, CLOSE }

    private static final long INCUMBENT = 80L;
    private static final long TARGET = 79L;

    /** 기대 결과: 거절(오류 코드) · 무변경 · 전이(이력 종류 · 다음 상태 · 담당자 · 행위자). */
    private record Expected(ConversationErrorCode rejection, ConversationEventKind kind, ConversationStatus to, Long assignee, Long eventActor,
                            Long eventAssignee) {
        static Expected reject(ConversationErrorCode code) {
            return new Expected(code, null, null, null, null, null);
        }

        static Expected noChange() {
            return new Expected(null, null, null, null, null, null);
        }

        static Expected assigned(long actor, long assignee) {
            return new Expected(null, ConversationEventKind.ASSIGNED, ConversationStatus.HUMAN_ACTIVE, assignee, actor, assignee);
        }

        static Expected status(ConversationStatus to, Long keptAssignee) {
            return new Expected(null, ConversationEventKind.STATUS_CHANGED, to, keptAssignee, ADMIN, null);
        }
    }

    private static Expected expected(Start start, Operation operation) {
        var taken = Expected.reject(ConversationErrorCode.ALREADY_TAKEN);
        var outsideTable = Expected.reject(ConversationErrorCode.TRANSITION_NOT_ALLOWED);
        return switch (start) {
            case AI_ACTIVE -> switch (operation) {
                case ASSIGN_SELF, ASSIGN_TARGET, ASSIGN_INCUMBENT -> taken;
                case RESOLVE, CLOSE -> outsideTable;
            };
            case WAITING_AGENT -> switch (operation) {
                case ASSIGN_SELF -> Expected.assigned(ADMIN, ADMIN);
                case ASSIGN_TARGET -> Expected.assigned(OTHER_ADMIN, TARGET);
                case ASSIGN_INCUMBENT -> Expected.assigned(OTHER_ADMIN, INCUMBENT);
                case RESOLVE -> outsideTable;
                case CLOSE -> Expected.status(ConversationStatus.CLOSED, null);
            };
            case HUMAN_ACTIVE_OTHER -> switch (operation) {
                case ASSIGN_SELF -> taken;
                case ASSIGN_TARGET -> Expected.assigned(OTHER_ADMIN, TARGET);
                case ASSIGN_INCUMBENT -> Expected.noChange();
                case RESOLVE -> Expected.status(ConversationStatus.RESOLVED, INCUMBENT);
                case CLOSE -> Expected.status(ConversationStatus.CLOSED, INCUMBENT);
            };
            case HUMAN_ACTIVE_MINE -> switch (operation) {
                case ASSIGN_SELF -> Expected.noChange();
                case ASSIGN_TARGET -> Expected.assigned(OTHER_ADMIN, TARGET);
                case ASSIGN_INCUMBENT -> Expected.assigned(OTHER_ADMIN, INCUMBENT);
                case RESOLVE -> Expected.status(ConversationStatus.RESOLVED, ADMIN);
                case CLOSE -> Expected.status(ConversationStatus.CLOSED, ADMIN);
            };
            // RESOLVED → CLOSED 는 시스템 전용이라 어드민 종료는 표 밖이다
            case RESOLVED -> switch (operation) {
                case ASSIGN_SELF, ASSIGN_TARGET, ASSIGN_INCUMBENT -> taken;
                case RESOLVE -> Expected.noChange();
                case CLOSE -> outsideTable;
            };
            case CLOSED -> switch (operation) {
                case ASSIGN_SELF, ASSIGN_TARGET, ASSIGN_INCUMBENT -> taken;
                case RESOLVE -> outsideTable;
                case CLOSE -> Expected.noChange();
            };
        };
    }

    @Test
    void everyAdminOperationFromEveryStatusFollowsTheTableAndRecordsExactlyOneHistoryRowPerChange() {
        when(eligibility.isEligible(TARGET)).thenReturn(true);
        when(eligibility.isEligible(INCUMBENT)).thenReturn(true);
        Instant requestedAt = NOW.minusSeconds(60);
        long owner = 471_215_000L;
        int changes = 0;
        for (Start start : Start.values()) {
            for (Operation operation : Operation.values()) {
                String label = start + " by " + operation;
                long id = seed(++owner, start, requestedAt);
                var before = repository.findById(id).orElseThrow();
                Expected expected = expected(start, operation);
                clearInvocations(streamEvents);

                var audit = auditLines(() -> {
                    if (expected.rejection() != null) {
                        failure(() -> perform(id, operation), expected.rejection());
                    } else {
                        perform(id, operation);
                    }
                });

                var stored = repository.findById(id).orElseThrow();
                var history = eventRepository.findByConversationIdOrderByIdAsc(id);
                assertThat(stored.getLastSeq()).as(label).isEqualTo(before.getLastSeq());
                assertThat(stored.getHandoffReason()).as(label).isEqualTo(before.getHandoffReason());
                assertThat(stored.getHandoffRequestedAt()).as(label).isEqualTo(before.getHandoffRequestedAt());
                assertThat(audit).as(label).containsExactly(auditLine(auditAction(operation), actor(operation), id,
                    expected.rejection() == null ? "SUCCESS" : "FAILURE"));
                if (expected.kind() == null) {
                    // 거절 · 무변경: 행 · 버전 · 담당자 · 이력이 그대로다
                    assertThat(stored.getStatus()).as(label).isEqualTo(before.getStatus());
                    assertThat(stored.getVersion()).as(label).isEqualTo(before.getVersion());
                    assertThat(stored.getAssigneeMemberId()).as(label).isEqualTo(before.getAssigneeMemberId());
                    assertThat(history).as(label).isEmpty();
                    if (expected.rejection() != null) {
                        verifyNoInteractions(streamEvents);
                    }
                    continue;
                }
                changes++;
                assertThat(stored.getStatus()).as(label).isEqualTo(expected.to());
                assertThat(stored.getVersion()).as(label).isEqualTo(before.getVersion() + 1);
                assertThat(stored.getAssigneeMemberId()).as(label).isEqualTo(expected.assignee());
                assertThat(history).as(label).singleElement().satisfies(event -> {
                    assertThat(event.getKind()).isEqualTo(expected.kind());
                    assertThat(event.getFromStatus()).isEqualTo(before.getStatus());
                    assertThat(event.getToStatus()).isEqualTo(expected.to());
                    assertThat(event.getActorType()).isEqualTo(ConversationActorType.ADMIN);
                    assertThat(event.getActorMemberId()).isEqualTo(expected.eventActor());
                    assertThat(event.getAssigneeMemberId()).isEqualTo(expected.eventAssignee());
                    assertThat(event.getReason()).isNull();
                    assertThat(event.getOccurredAt()).isEqualTo(NOW);
                });
                verify(streamEvents).publish(ConversationStreamEvent.statusChanged(id, expected.to(), 0));
            }
        }
        // 행렬 밖의 이력이 끼지 않았다 — 전이 수만큼만 이력이 있다
        assertThat(changes).isEqualTo(11);
        assertThat(eventRepository.count()).isEqualTo(changes);
    }

    private long seed(long owner, Start start, Instant requestedAt) {
        long id = conversations.createForMember(owner, ConversationLocale.KO).id();
        switch (start) {
            case AI_ACTIVE -> { }
            case WAITING_AGENT -> setHandoff(id, ConversationStatus.WAITING_AGENT, null, requestedAt);
            case HUMAN_ACTIVE_OTHER -> setHandoff(id, ConversationStatus.HUMAN_ACTIVE, INCUMBENT, requestedAt);
            case HUMAN_ACTIVE_MINE -> setHandoff(id, ConversationStatus.HUMAN_ACTIVE, ADMIN, requestedAt);
            case RESOLVED -> setHandoff(id, ConversationStatus.RESOLVED, INCUMBENT, requestedAt);
            case CLOSED -> setHandoff(id, ConversationStatus.CLOSED, INCUMBENT, requestedAt);
        }
        return id;
    }

    private void perform(long id, Operation operation) {
        switch (operation) {
            case ASSIGN_SELF -> admin.assign(id, ADMIN);
            case ASSIGN_TARGET -> admin.assignTo(id, TARGET, OTHER_ADMIN);
            case ASSIGN_INCUMBENT -> admin.assignTo(id, INCUMBENT, OTHER_ADMIN);
            case RESOLVE -> admin.changeStatus(id, new ConversationStatusChangeCommand(ConversationStatus.RESOLVED), ADMIN);
            case CLOSE -> admin.changeStatus(id, new ConversationStatusChangeCommand(ConversationStatus.CLOSED), ADMIN);
        }
    }

    private static long actor(Operation operation) {
        return operation == Operation.ASSIGN_TARGET || operation == Operation.ASSIGN_INCUMBENT ? OTHER_ADMIN : ADMIN;
    }

    private static String auditAction(Operation operation) {
        return operation == Operation.RESOLVE || operation == Operation.CLOSE ? "CONVERSATION_STATUS_CHANGE" : "CONVERSATION_ASSIGN";
    }

    private void assertRetentionCounts(Instant cutoff, ConversationRetentionObservation expected) {
        var audit = auditLines(() -> assertThat(ConversationRetentionObservation.observe(entityManager, manager, cutoff, 1)).isEqualTo(expected));
        assertThat(audit).isEmpty();
    }

    private static boolean updatesConversation(String sql) {
        return sql.startsWith("update support.support_conversation set ") && sql.contains(" and version=?");
    }

    private static String auditLine(String action, long actor, long conversationId, String result) {
        return "action=" + action + " actorMemberId=" + actor + " target=conversation:" + conversationId + " result=" + result;
    }

    private static List<String> auditLines(Runnable action) {
        var events = logEvents(AdminAuditLog.LOGGER_NAME, action);
        assertThat(events).allSatisfy(event -> assertThat(event.getThrowableProxy()).isNull());
        return events.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private static List<ILoggingEvent> logEvents(String loggerName, Runnable action) {
        var logger = (Logger) LoggerFactory.getLogger(loggerName);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
            return List.copyOf(appender.list);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private <T> T interleaveBeforeStatement(Predicate<String> statement, Runnable competingRequest, Supplier<T> request) {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            SqlProbe.BEFORE_STATEMENT.set(sql -> {
                if (statement.test(sql)) {
                    SqlProbe.BEFORE_STATEMENT.remove();
                    // 중단된 SQL을 실행하기 전에 별도 연결에서 경쟁 요청을 커밋한다.
                    assertThat(executor.submit(competingRequest)).succeedsWithin(10, TimeUnit.SECONDS);
                }
            });
            try {
                return request.get();
            } finally {
                assertThat(SqlProbe.BEFORE_STATEMENT.get()).as("expected SQL statement intercepted").isNull();
            }
        } finally {
            SqlProbe.BEFORE_STATEMENT.remove();
        }
    }

    public static class SqlProbe implements StatementInspector {
        private static final ThreadLocal<Consumer<String>> BEFORE_STATEMENT = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            var callback = BEFORE_STATEMENT.get();
            if (callback != null) {
                callback.accept(sql);
            }
            return sql;
        }
    }
}
