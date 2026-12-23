package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.AiUsage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.Recontact;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationMetricsAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationDailyMetricsUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiFailurePort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiUsagePort;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationAgentFirstResponseFacade;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationDailyMetricsFacade;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationDailyQualityObservationTestSupport;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationMetricsAdminFacade;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationResolutionEvidenceFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAiResponseProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAiUsageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionObservationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAutomaticResolutionProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationDailyMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactObservationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRecontactProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAgentFirstResponse;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAgentFirstResponse.AverageMicros;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Group;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Observation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAiUsage.Tokens;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationFirstResponseTiming;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactCounts;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRecontactRate;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationResolutionEvidence;
import com.commercefoundry.domainlayer.guestsession.adapter.out.persistence.GuestSessionStoreAdapter;
import com.commercefoundry.domainlayer.guestsession.application.mapper.GuestSessionMapperImpl;
import com.commercefoundry.domainlayer.guestsession.application.port.out.GuestSessionCryptoPort;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.global.properties.SupportAutomaticResolutionMetricsProperties;
import com.commercefoundry.global.properties.SupportRecontactMetricsProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false",
    "spring.datasource.hikari.connection-init-sql=SET TIME ZONE 'America/New_York'"
})
@Import({ConversationMetricsReadAdapter.class, ConversationMetricsProcessor.class,
    ConversationDailyQualityObservationTestSupport.class, ConversationAgentFirstResponseFacade.class, ConversationResolutionEvidenceFacade.class,
    ConversationDailyMetricsFacade.class, ConversationDailyMetricsProcessor.class, ConversationDailyMetricsStoreAdapter.class,
    ConversationMetricsAdminFacade.class, ConversationMetricsAdminPresenter.class, ConversationAiUsageProcessor.class, ConversationAiResponseProcessor.class,
    ConversationRecontactObservationProcessor.class, ConversationRecontactProcessor.class,
    ConversationAutomaticResolutionProcessor.class, ConversationAutomaticResolutionObservationProcessor.class,
    GuestSessionStoreAdapter.class, GuestSessionMapperImpl.class, GuestSessionProcessor.class})
@EnableConfigurationProperties({SupportRecontactMetricsProperties.class, SupportAutomaticResolutionMetricsProperties.class})
class ConversationRecontactObservationPostgresTest {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
        .withInitScript("ddl/support-schema.sql");

    // 서머타임이 시작되므로 실제 24시간 후 뉴욕의 현지 시각은 25시간 전진한다.
    private static final Instant FROM = Instant.parse("2026-03-07T17:00:00Z");
    private static final Instant TO = FROM.plus(Duration.ofHours(1));
    private static final Instant WINDOW_END = FROM.plus(Duration.ofDays(1));
    private static final Instant AS_OF = FROM.plus(Duration.ofDays(2));

    private static final LocalDate SEOUL_DATE = LocalDate.of(2026, 12, 1);
    private static final Instant DAY_START = Instant.parse("2026-11-30T15:00:00Z");
    private static final Instant DAY_END = DAY_START.plus(Duration.ofDays(1));
    private static final long REVIEW_FEEDBACK_ID = 2201;

    @Autowired JdbcTemplate jdbc;
    @Autowired ConversationDailyQualityObservationTestSupport dailyQuality;
    @Autowired ConversationDailyMetricsUseCase dailyMetrics;
    @Autowired ConversationDailyMetricsProcessor storedMetrics;
    @Autowired ConversationMetricsAdminFacade adminMetrics;
    @MockitoSpyBean ConversationMetricsReadAdapter metricsReadAdapter;
    @Autowired ConversationResolutionEvidenceFacade resolutionEvidence;
    @Autowired ConversationMetricsProcessor metrics;
    @Autowired ConversationRecontactObservationProcessor recontactObservation;
    @Autowired ConversationAutomaticResolutionObservationProcessor automaticObservation;
    @Autowired GuestSessionProcessor guestSessions;
    @Autowired ConversationMetricsAdminPresenter presenter;
    @Autowired ConversationAiUsageProcessor aiUsage;
    @Autowired ConversationAiResponseProcessor aiResponse;
    @MockitoBean GuestSessionCryptoPort crypto;
    @MockitoBean SnowflakeIdGenerator ids;
    @MockitoBean Clock clock;
    @MockitoBean ConversationAiUsagePort ledger;
    @MockitoBean ConversationAiFailurePort aiFailures;

    @AfterEach
    void clearFixtures() {
        jdbc.update("delete from support.support_cs_daily_metrics");
        jdbc.update("delete from support.support_cs_message_feedback where id = ?", REVIEW_FEEDBACK_ID);
        jdbc.update("delete from support.support_conversation_event");
        jdbc.update("delete from support.support_message");
        jdbc.update("delete from support.support_conversation");
        jdbc.update("delete from support.support_guest_session");
    }

    @Test
    void reconcilesQualitySourcesWithTheStoredRollupAcrossLedgerFailureAndReplay() {
        var nextDate = SEOUL_DATE.plusDays(1);
        var nearMidnight = DAY_END.minus(1, ChronoUnit.MICROS);
        var beforeMaturity = DAY_END.minusNanos(1);
        var nextCutoff = DAY_END.plus(1, ChronoUnit.MICROS);
        var originalKey = Map.of(SEOUL_DATE, DAY_END);
        var nextKey = Map.of(SEOUL_DATE, nextCutoff);
        var capturedAt = DAY_END.plusSeconds(10);
        var zeroCost = new Group("support-faq", null, "fixture-model", "USD", new Tokens(4, 0, 0, 0), 0L, 0L, null, null);
        var savedCost = new Observation(capturedAt, List.of(zeroCost));
        when(clock.instant()).thenReturn(capturedAt, capturedAt.plusSeconds(10));
        when(ledger.read(originalKey)).thenReturn(Optional.of(Map.of(SEOUL_DATE, List.of(zeroCost))))
            .thenReturn(Optional.empty());
        when(ledger.read(nextKey)).thenReturn(Optional.empty())
            .thenReturn(Optional.of(Map.of(SEOUL_DATE, List.of())));

        origin(1, Owner.member(1), DAY_START);
        received(2, Owner.member(2), DAY_START);
        agentReply(2, DAY_START);
        aiReply(2, 3, 201, DAY_START, AiOrigin.INTERNAL);
        received(3, Owner.member(3), nearMidnight);
        aiReply(3, 2, 301, DAY_END, AiOrigin.SHIPMENT);
        received(4, Owner.member(4), DAY_END);
        Timestamp midnight = Timestamp.from(DAY_END);
        jdbc.update("""
            insert into support.support_conversation_event
                (id, conversation_id, kind, from_status, to_status, actor_type, actor_member_id,
                 reason, occurred_at, created_at, updated_at)
            values (30, 3, 'HANDOFF_REQUESTED', 'AI_ACTIVE', 'WAITING_AGENT', 'CUSTOMER', 3, 'CUSTOMER_REQUEST', ?, ?, ?)
            """, midnight, midnight, midnight);

        var pending = dailyQuality.read(SEOUL_DATE, beforeMaturity, 1);
        assertThat(pending.asOf()).isEqualTo(beforeMaturity);
        assertThat(pending.counts()).isEqualTo(new ConversationMetricsCounts(2, 0, 1, 0, 0));
        assertThat(pending.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(1, 1, 0, BigInteger.ZERO));
        assertThat(pending.firstResponse().averageMicros()).contains(new AverageMicros(BigInteger.ZERO, 1));
        assertThat(pending.aiFirstResponse()).isEqualTo(new ConversationFirstResponseTiming(0, 2, 0, BigInteger.ZERO));
        assertThat(pending.aiFirstResponse().averageMicros()).isEmpty();
        assertThat(pending.recontact().recontactRate()).isEmpty();
        assertThat(storedMetrics.read(SEOUL_DATE, nextDate)).isEmpty();
        verifyNoInteractions(ledger);

        var first = new ConversationDailyMetrics(SEOUL_DATE, DAY_END, pending.counts(), savedCost);
        assertThat(dailyMetrics.rebuild(SEOUL_DATE, beforeMaturity)).isEqualTo(first);
        var mature = dailyQuality.read(SEOUL_DATE, DAY_END, 1);
        assertThat(mature.counts()).isEqualTo(first.counts());
        assertThat(mature.aiFirstResponse()).isEqualTo(pending.aiFirstResponse());
        assertThat(mature.recontact().recontactRate()).contains(new ConversationRecontactRate(0, 1));

        // 컷오프 이전 시각을 가진 원천이 첫 저장 이후에 커밋된다.
        message(2, Owner.member(2), 4, DAY_START);
        aiReply(2, 5, 204, DAY_START, AiOrigin.FAQ);
        received(5, Owner.member(1), DAY_START.plusSeconds(1));
        var updated = dailyQuality.read(SEOUL_DATE, DAY_END, 1);
        assertThat(updated.counts()).isEqualTo(new ConversationMetricsCounts(3, 0, 1, 0, 0));
        assertThat(updated.aiFirstResponse()).isEqualTo(new ConversationFirstResponseTiming(1, 2, 0, BigInteger.ZERO));
        assertThat(updated.aiFirstResponse().averageMicros())
            .contains(new ConversationFirstResponseTiming.AverageMicros(BigInteger.ZERO, 1));
        assertThat(updated.recontact().recontactRate()).contains(new ConversationRecontactRate(1, 1));
        assertThat(storedMetrics.read(SEOUL_DATE, nextDate)).containsExactly(first);

        var replayed = new ConversationDailyMetrics(SEOUL_DATE, DAY_END, updated.counts(), savedCost);
        assertThat(dailyMetrics.rebuild(SEOUL_DATE, DAY_END)).isEqualTo(replayed);
        assertThat(storedMetrics.read(SEOUL_DATE, nextDate)).containsExactly(replayed);
        var day = adminMetrics.readDaily(SEOUL_DATE, nextDate).days().getFirst();
        assertThat(day.asOf()).isEqualTo(DAY_END);
        assertThat(day.receivedCount()).isEqualTo(3L);
        assertThat(day.terminalCount()).isEqualTo(1L);
        assertThat(day.handoffRate()).isEqualByComparingTo("0");
        assertThat(day.recontactRate()).isNull();
        assertThat(day.automaticResolutionRate()).isNull();
        assertThat(day.aiUsage().status()).isEqualTo(AiUsage.Status.OBSERVED);
        assertThat(day.aiUsage().capturedAt()).isEqualTo(capturedAt);
        assertThat(day.aiUsage().groups()).singleElement().satisfies(group -> assertThat(group.settledCostMicros()).isZero());
        verify(ledger, times(2)).read(originalKey);

        var afterMidnight = DAY_END.plusNanos(1);
        var advanced = dailyQuality.read(SEOUL_DATE, afterMidnight, 1);
        assertThat(advanced.asOf()).isEqualTo(afterMidnight);
        assertThat(advanced.counts()).isEqualTo(new ConversationMetricsCounts(3, 1, 1, 0, 0));
        assertThat(advanced.aiFirstResponse()).isEqualTo(new ConversationFirstResponseTiming(2, 1, 0, BigInteger.ONE));
        var uncaptured = new ConversationDailyMetrics(SEOUL_DATE, nextCutoff, advanced.counts());
        assertThat(dailyMetrics.rebuild(SEOUL_DATE, afterMidnight)).isEqualTo(uncaptured);
        assertThat(storedMetrics.read(SEOUL_DATE, nextDate)).containsExactly(uncaptured);

        var recovered = new ConversationDailyMetrics(SEOUL_DATE, nextCutoff, advanced.counts(),
            new Observation(capturedAt.plusSeconds(10), List.of()));
        assertThat(dailyMetrics.rebuild(SEOUL_DATE, nextCutoff)).isEqualTo(recovered);
        assertThat(dailyMetrics.rebuild(SEOUL_DATE, DAY_END)).isEqualTo(recovered);
        assertThat(storedMetrics.read(SEOUL_DATE, nextDate)).containsExactly(recovered);
        verify(ledger, times(2)).read(nextKey);
    }

    @Test
    void reconcilesEachSeoulDateAfterBackfillingTheMissingFirstReceipt() {
        var nextDate = SEOUL_DATE.plusDays(1);
        var missingDate = nextDate.plusDays(1);
        var reportEnd = missingDate.plusDays(1);
        var nextDayEnd = DAY_END.plus(Duration.ofDays(1));
        var cutoff = nextDayEnd.plusSeconds(11);
        var receivedAt = DAY_END.minusSeconds(20);
        Timestamp handoffAt = Timestamp.from(DAY_END.plusSeconds(1));
        Timestamp assignedAt = Timestamp.from(DAY_END.plusSeconds(2));
        Owner owner = Owner.member(7);

        // 부분 집계에는 이관·수락·답변·해결이 남아 있지만 첫 고객 메시지가 아직 없다.
        conversation(1, owner);
        jdbc.update("""
            insert into support.support_conversation_event
                (id, conversation_id, kind, from_status, to_status, actor_type, actor_member_id,
                 assignee_member_id, reason, occurred_at, created_at, updated_at)
            values (10, 1, 'HANDOFF_REQUESTED', 'AI_ACTIVE', 'WAITING_AGENT', 'CUSTOMER', 7, null, 'CUSTOMER_REQUEST', ?, ?, ?),
                   (11, 1, 'ASSIGNED', 'WAITING_AGENT', 'HUMAN_ACTIVE', 'ADMIN', 1, 99, null, ?, ?, ?)
            """, handoffAt, handoffAt, handoffAt, assignedAt, assignedAt, assignedAt);
        agentReply(1, DAY_END.plusSeconds(5));
        terminal(12, 1, "HUMAN_ACTIVE", "RESOLVED", DAY_END.plusSeconds(10));
        received(2, owner, DAY_END.plusSeconds(30));
        aiReply(2, 2, 201, DAY_END.plusSeconds(40), AiOrigin.INTERNAL);
        jdbc.update("update support.support_conversation set status = 'AI_ACTIVE', open_member_id = member_id where id = 2");

        var firstBefore = dailyQuality.read(SEOUL_DATE, cutoff, 1);
        var nextBefore = dailyQuality.read(nextDate, cutoff, 1);
        assertThat(firstBefore.counts()).isEqualTo(new ConversationMetricsCounts(0, 0, 0, 0, 0));
        assertThat(firstBefore.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(0, 0, 0, BigInteger.ZERO));
        assertThat(nextBefore.counts()).isEqualTo(new ConversationMetricsCounts(1, 0, 0, 0, 0));
        assertThat(nextBefore.aiFirstResponse()).isEqualTo(new ConversationFirstResponseTiming(0, 1, 0, BigInteger.ZERO));
        assertThat(nextBefore.recontact().recontactRate()).isEmpty();
        var noResolution = new ConversationResolutionEvidence(0, 0, 0, 0, 0, 0);
        assertThat(resolutionEvidence.read(DAY_END, nextDayEnd, cutoff)).isEqualTo(noResolution);

        Timestamp reviewedAt = Timestamp.from(DAY_END.plusSeconds(50));
        assertThat(jdbc.update("""
            insert into support.support_cs_message_feedback
                (id, conversation_id, message_id, reviewer_member_id, reason, created_at, updated_at)
            values (?, 2, 202, 99, 'NO_EVIDENCE', ?, ?)
            """, REVIEW_FEEDBACK_ID, reviewedAt, reviewedAt)).isOne();
        assertThat(dailyQuality.read(nextDate, cutoff, 1)).isEqualTo(nextBefore);
        assertThat(resolutionEvidence.read(DAY_END, nextDayEnd, cutoff)).isEqualTo(noResolution);

        when(clock.instant()).thenReturn(cutoff);
        when(ledger.read(Map.of(SEOUL_DATE, cutoff))).thenReturn(Optional.of(Map.of(SEOUL_DATE, List.of())));
        when(ledger.read(Map.of(nextDate, cutoff))).thenReturn(Optional.of(Map.of(nextDate, List.of())));
        var emptyUsage = new Observation(cutoff, List.of());
        var firstSaved = new ConversationDailyMetrics(SEOUL_DATE, cutoff, firstBefore.counts(), emptyUsage);
        var nextSaved = new ConversationDailyMetrics(nextDate, cutoff, nextBefore.counts(), emptyUsage);
        assertThat(dailyMetrics.rebuild(SEOUL_DATE, cutoff)).isEqualTo(firstSaved);
        assertThat(dailyMetrics.rebuild(nextDate, cutoff)).isEqualTo(nextSaved);
        assertThat(storedMetrics.read(SEOUL_DATE, reportEnd)).containsExactly(firstSaved, nextSaved);
        var reportBefore = adminMetrics.readDaily(SEOUL_DATE, reportEnd).days();
        assertThat(reportBefore.getFirst().receivedCount()).isZero();
        assertThat(reportBefore.getFirst().handoffRate()).isNull();
        assertThat(reportBefore.get(1).terminalCount()).isZero();
        assertThat(reportBefore.getLast().terminalCount()).isNull();

        message(1, owner, 1, receivedAt);
        var firstAfter = dailyQuality.read(SEOUL_DATE, cutoff, 1);
        var nextAfter = dailyQuality.read(nextDate, cutoff, 1);
        assertThat(firstAfter.counts()).isEqualTo(new ConversationMetricsCounts(1, 1, 0, 0, 0));
        assertThat(firstAfter.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(1, 0, 0, BigInteger.valueOf(25_000_000)));
        assertThat(firstAfter.recontact().recontactRate()).isEmpty();
        assertThat(nextAfter.counts()).isEqualTo(new ConversationMetricsCounts(1, 0, 1, 0, 0));
        assertThat(nextAfter.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(0, 1, 0, BigInteger.ZERO));
        assertThat(nextAfter.aiFirstResponse()).isEqualTo(nextBefore.aiFirstResponse());
        assertThat(nextAfter.recontact().recontactRate()).contains(new ConversationRecontactRate(1, 1));
        assertThat(resolutionEvidence.read(DAY_START, DAY_END, cutoff)).isEqualTo(noResolution);
        assertThat(resolutionEvidence.read(DAY_END, nextDayEnd, cutoff)).isEqualTo(new ConversationResolutionEvidence(1, 1, 1, 0, 0, 0));
        assertThat(storedMetrics.read(SEOUL_DATE, reportEnd)).containsExactly(firstSaved, nextSaved);
        assertThat(adminMetrics.readDaily(SEOUL_DATE, reportEnd).days()).isEqualTo(reportBefore);

        var firstRebuilt = new ConversationDailyMetrics(SEOUL_DATE, cutoff, firstAfter.counts(), emptyUsage);
        assertThat(dailyMetrics.rebuild(SEOUL_DATE, cutoff)).isEqualTo(firstRebuilt);
        assertThat(storedMetrics.read(SEOUL_DATE, reportEnd)).containsExactly(firstRebuilt, nextSaved);
        var partial = adminMetrics.readDaily(SEOUL_DATE, reportEnd).days();
        assertThat(partial.getFirst().receivedCount()).isOne();
        assertThat(partial.getFirst().handoffRequestedCount()).isOne();
        assertThat(partial.getFirst().handoffRate()).isEqualByComparingTo("1");
        assertThat(partial.get(1)).isEqualTo(reportBefore.get(1));
        assertThat(partial.getLast()).isEqualTo(reportBefore.getLast());

        var nextRebuilt = new ConversationDailyMetrics(nextDate, cutoff, nextAfter.counts(), emptyUsage);
        assertThat(dailyMetrics.rebuild(nextDate, cutoff)).isEqualTo(nextRebuilt);
        assertThat(storedMetrics.read(SEOUL_DATE, reportEnd)).containsExactly(firstRebuilt, nextRebuilt);
        assertThat(adminMetrics.readDaily(SEOUL_DATE, reportEnd).days()).satisfiesExactly(first -> {
            assertThat(first).isEqualTo(partial.getFirst());
            assertThat(first.metricDate()).isEqualTo(SEOUL_DATE);
            assertThat(first.terminalCount()).isZero();
        }, next -> {
            assertThat(next.metricDate()).isEqualTo(nextDate);
            assertThat(next.asOf()).isEqualTo(cutoff);
            assertThat(next.receivedCount()).isOne();
            assertThat(next.handoffRequestedCount()).isZero();
            assertThat(next.handoffRate()).isEqualByComparingTo("0");
            assertThat(next.terminalCount()).isOne();
            assertThat(next.resolvedCount()).isOne();
            assertThat(next.closedCount()).isZero();
            assertThat(next.unconfirmedAiClosureCandidateCount()).isZero();
            assertThat(next.automaticResolutionRate()).isNull();
            assertThat(next.recontactRate()).isNull();
        }, missing -> {
            assertThat(missing.metricDate()).isEqualTo(missingDate);
            assertThat(missing.asOf()).isNull();
            assertThat(missing.receivedCount()).isNull();
            assertThat(missing.handoffRequestedCount()).isNull();
            assertThat(missing.handoffRate()).isNull();
            assertThat(missing.terminalCount()).isNull();
        });
    }

    @Test
    void keepsReceiptAndFirstTerminalCohortsSeparateAndUsesTheExactMaturityCutoff() {
        Owner returning = Owner.member(1);
        origin(1, returning, DAY_START);
        agentReply(1, DAY_START.plusSeconds(1));
        terminal(12, 1, "RESOLVED", "CLOSED", DAY_START.plusSeconds(2));
        received(2, Owner.member(2), DAY_START.minusSeconds(1));
        terminal(21, 2, "HUMAN_ACTIVE", "CLOSED", DAY_START.plusSeconds(1));
        received(101, returning, DAY_START.plusSeconds(100));
        Instant openReceipt = DAY_START.plusSeconds(200);
        received(3, Owner.member(3), openReceipt);
        agentReply(3, openReceipt);
        jdbc.update("update support.support_conversation set status = 'CLOSED' where id in (1, 2)");
        jdbc.update("update support.support_conversation set status = 'AI_ACTIVE', open_member_id = member_id where id in (3, 101)");

        Instant justBeforeMaturity = DAY_END.minusNanos(1);
        var pending = dailyQuality.read(SEOUL_DATE, justBeforeMaturity, 1);
        assertThat(pending.metricDate()).isEqualTo(SEOUL_DATE);
        assertThat(pending.asOf()).isEqualTo(justBeforeMaturity);
        assertThat(pending.observationDays()).isEqualTo(1);
        assertThat(pending.counts()).isEqualTo(new ConversationMetricsCounts(2, 0, 1, 1, 0));
        assertThat(pending.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(1, 1, 0, BigInteger.ZERO));
        assertThat(pending.firstResponse().averageMicros()).contains(new AverageMicros(BigInteger.ZERO, 1));
        assertThat(pending.recontact().recontactRate()).isEmpty();

        var exactMaturity = dailyQuality.read(SEOUL_DATE, DAY_END, 1);
        assertThat(exactMaturity.counts()).isEqualTo(pending.counts());
        assertThat(exactMaturity.firstResponse()).isEqualTo(pending.firstResponse());
        assertThat(exactMaturity.recontact().recontactRate()).contains(new ConversationRecontactRate(1, 1));

        Instant bothMature = DAY_END.plusSeconds(1);
        var complete = dailyQuality.read(SEOUL_DATE, bothMature, 1);
        assertThat(complete.recontact().recontactRate()).contains(new ConversationRecontactRate(1, 2));
        var previousDay = dailyQuality.read(SEOUL_DATE.minusDays(1), bothMature, 1);
        assertThat(previousDay.counts()).isEqualTo(new ConversationMetricsCounts(2, 0, 0, 0, 0));
        assertThat(previousDay.firstResponse().averageMicros()).contains(new AverageMicros(BigInteger.valueOf(2_000_000), 1));
        assertThat(previousDay.recontact().recontactRate()).isEmpty();
    }

    @Test
    void lateCommitBetweenSourceReadsAppearsOnlyInTheNextObservation() {
        Owner returning = Owner.member(1);
        origin(1, returning, DAY_START);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
            try (var writer = Executors.newSingleThreadExecutor()) {
                writer.submit(() -> received(101, returning, DAY_START.plusSeconds(1))).get(10, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).doCallRealMethod().when(metricsReadAdapter).findAgentResponseSamples(DAY_START, DAY_END, DAY_END, 0L, 500);

        var first = dailyQuality.read(SEOUL_DATE, DAY_END, 1);
        assertThat(first.counts()).isEqualTo(new ConversationMetricsCounts(0, 0, 1, 0, 0));
        assertThat(first.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(0, 0, 0, BigInteger.ZERO));
        assertThat(first.firstResponse().averageMicros()).isEmpty();
        assertThat(first.recontact().recontactRate()).contains(new ConversationRecontactRate(0, 1));

        var next = dailyQuality.read(SEOUL_DATE, DAY_END, 1);
        assertThat(next.counts()).isEqualTo(new ConversationMetricsCounts(1, 0, 1, 0, 0));
        assertThat(next.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(0, 1, 0, BigInteger.ZERO));
        assertThat(next.recontact().recontactRate()).contains(new ConversationRecontactRate(1, 1));
    }

    @Test
    void observesCommittedFaqAndShipmentOnReceiptDayWithExclusiveMicrosecondCutoff() {
        Instant cutoff = DAY_END.plusSeconds(5);
        received(1, Owner.guest(1), DAY_START);
        aiReply(1, 2, 101, DAY_START, AiOrigin.FAQ);
        received(2, Owner.member(2), DAY_END.minus(1, ChronoUnit.MICROS));
        aiReply(2, 2, 201, cutoff, AiOrigin.SHIPMENT);
        received(3, Owner.member(3), DAY_START.minus(1, ChronoUnit.MICROS));
        aiReply(3, 2, 301, DAY_START, AiOrigin.FAQ);
        received(4, Owner.member(4), DAY_END);
        aiReply(4, 2, 401, DAY_END, AiOrigin.SHIPMENT);

        var empty = dailyQuality.read(SEOUL_DATE, DAY_START, 1);
        assertThat(empty.aiFirstResponse().receivedCount()).isZero();
        assertThat(empty.aiFirstResponse().averageMicros()).isEmpty();

        var atCutoff = dailyQuality.read(SEOUL_DATE, cutoff, 1);
        assertThat(atCutoff.counts().receivedCount()).isEqualTo(2);
        assertThat(atCutoff.aiFirstResponse()).isEqualTo(new ConversationFirstResponseTiming(1, 1, 0, BigInteger.ZERO));
        assertThat(atCutoff.aiFirstResponse().averageMicros())
            .contains(new ConversationFirstResponseTiming.AverageMicros(BigInteger.ZERO, 1));

        var afterCutoff = dailyQuality.read(SEOUL_DATE, cutoff.plusNanos(1), 1);
        assertThat(afterCutoff.asOf()).isEqualTo(cutoff.plusNanos(1));
        assertThat(afterCutoff.aiFirstResponse()).isEqualTo(new ConversationFirstResponseTiming(2, 0, 0, BigInteger.valueOf(5_000_001)));
        assertThat(dailyQuality.read(SEOUL_DATE.plusDays(1), cutoff, 1).aiFirstResponse())
            .isEqualTo(new ConversationFirstResponseTiming(1, 0, 0, BigInteger.ZERO));
    }

    @Test
    void measuresTheFirstEligibleAiSequenceFromReceiptEvenWhenItAnswersALaterTurn() {
        Owner member = Owner.member(1);
        received(1, member, DAY_START);
        aiReply(1, 2, 101, DAY_START, AiOrigin.INTERNAL);
        message(1, member, 3, DAY_START.plusSeconds(1));
        aiReply(1, 4, 103, DAY_START.plusSeconds(10), AiOrigin.FAQ);
        message(1, member, 5, DAY_START.plusSeconds(2));
        aiReply(1, 6, 105, DAY_START.plusSeconds(7), AiOrigin.SHIPMENT);

        Owner other = Owner.member(2);
        received(2, other, DAY_START.plusSeconds(2));
        aiReply(2, 2, 201, DAY_START.plusSeconds(1), AiOrigin.FAQ);
        message(2, other, 3, DAY_START.plusSeconds(3));
        aiReply(2, 4, 203, DAY_START.plusSeconds(4), AiOrigin.SHIPMENT);

        var result = dailyQuality.read(SEOUL_DATE, DAY_END, 1).aiFirstResponse();
        assertThat(result).isEqualTo(new ConversationFirstResponseTiming(1, 0, 1, BigInteger.valueOf(10_000_000)));
        assertThat(result.observedReplyCount()).isEqualTo(2);
        assertThat(result.averageMicros()).contains(new ConversationFirstResponseTiming.AverageMicros(BigInteger.valueOf(10_000_000), 1));
    }

    @Test
    void leavesUnpublishedAndUnattributableAiRowsUnobserved() {
        for (int id = 1; id <= 6; id++) {
            received(id, Owner.member(id), DAY_START);
        }
        received(7, Owner.guest(7), DAY_START);
        aiReply(1, 2, 101, DAY_START, AiOrigin.INTERNAL);
        aiReply(2, 2, 101, DAY_START, AiOrigin.FAQ); // 다른 대화
        aiReply(3, 2, 999, DAY_START, AiOrigin.FAQ); // 존재하지 않는 원본
        agentReply(4, DAY_START);
        aiReply(4, 3, 402, DAY_START, AiOrigin.FAQ);
        message(5, Owner.member(99), 2, DAY_START);
        aiReply(5, 3, 502, DAY_START, AiOrigin.FAQ);
        message(6, Owner.member(6), 2, DAY_END);
        aiReply(6, 3, 602, DAY_START, AiOrigin.SHIPMENT);
        aiReply(7, 2, 701, DAY_START, AiOrigin.SHIPMENT); // 비회원 이력에 배송 답변이 노출되지 않는다

        var result = dailyQuality.read(SEOUL_DATE, DAY_END, 1);
        assertThat(result.counts().receivedCount()).isEqualTo(7);
        assertThat(result.aiFirstResponse()).isEqualTo(new ConversationFirstResponseTiming(0, 7, 0, BigInteger.ZERO));
        assertThat(result.aiFirstResponse().averageMicros()).isEmpty();
    }

    @Test
    void seesAnAiReplyCommittedAfterReceiptReadOnlyInTheNextSnapshot() {
        received(1, Owner.member(1), DAY_START);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
            try (var writer = Executors.newSingleThreadExecutor()) {
                writer.submit(() -> aiReply(1, 2, 101, DAY_START, AiOrigin.SHIPMENT)).get(10, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).doCallRealMethod().when(metricsReadAdapter).findAiResponseSamples(DAY_START, DAY_END, DAY_END, 0L, 500);

        var first = dailyQuality.read(SEOUL_DATE, DAY_END, 1);
        assertThat(first.counts().receivedCount()).isOne();
        assertThat(first.aiFirstResponse()).isEqualTo(new ConversationFirstResponseTiming(0, 1, 0, BigInteger.ZERO));
        assertThat(first.aiFirstResponse().averageMicros()).isEmpty();

        var next = dailyQuality.read(SEOUL_DATE, DAY_END, 1);
        assertThat(next.counts()).isEqualTo(first.counts());
        assertThat(next.aiFirstResponse()).isEqualTo(new ConversationFirstResponseTiming(1, 0, 0, BigInteger.ZERO));
        assertThat(next.aiFirstResponse().averageMicros()).contains(new ConversationFirstResponseTiming.AverageMicros(BigInteger.ZERO, 1));
    }

    @Test
    void theAdminDayObservesEachMatureSeoulDateInItsOwnSnapshotWithGuestSessions() {
        // 서울 2026-12-01 에 첫 종료한 대화만 그 날짜에 귀속한다. N = 1 이면 관측은 다음 자정 + 24시간에 끝난다.
        var observedAt = DAY_END.plus(Duration.ofDays(1));
        origin(1, Owner.member(1), DAY_START);
        received(101, Owner.member(1), DAY_START.plusSeconds(10));
        origin(2, Owner.member(2), DAY_END.minus(1, ChronoUnit.MICROS));
        session(13, DAY_END.minus(1, ChronoUnit.MICROS).plus(Duration.ofDays(1)), null);
        origin(3, Owner.guest(13), DAY_START.plusSeconds(1));
        session(14, DAY_START.plusSeconds(1).plus(Duration.ofDays(1)).minus(1, ChronoUnit.MICROS), null);
        origin(4, Owner.guest(14), DAY_START.plusSeconds(1));
        origin(5, Owner.member(5), DAY_END);
        origin(6, Owner.member(6), DAY_START.minus(1, ChronoUnit.MICROS));

        var days = enabledAdminMetrics(1, observedAt).readDaily(SEOUL_DATE.minusDays(1), SEOUL_DATE.plusDays(2)).days();

        assertThat(days.get(0).recontact()).isEqualTo(new Recontact(Recontact.Status.OBSERVED, 1, 1L, 0L, 0L, new BigDecimal("0.0000")));
        // 14 는 세션이 창 끝 1마이크로초 전에 만료돼 분모에서 빠지고 따로 센다.
        assertThat(days.get(1).recontact()).isEqualTo(new Recontact(Recontact.Status.OBSERVED, 1, 3L, 1L, 1L, new BigDecimal("0.3333")));
        assertThat(days.get(1).recontactRate()).isEqualTo(new BigDecimal("0.3333"));
        assertThat(days.get(2).recontact()).isEqualTo(new Recontact(Recontact.Status.OBSERVING, 1, null, null, null, null));
        assertThat(enabledAdminMetrics(1, observedAt.minusNanos(1)).readDaily(SEOUL_DATE, SEOUL_DATE.plusDays(1)).days().getFirst().recontact())
            .isEqualTo(new Recontact(Recontact.Status.OBSERVING, 1, null, null, null, null));
        assertThat(recontactObservation.read(DAY_START, DAY_END, observedAt, 1, guestSessions::observationUntil))
            .isEqualTo(new ConversationRecontactCounts(3, 1, 1));
    }

    @Test
    void withTheDefaultSevenDayWindowADayOfOnlyGuestTerminalsHasNoEligibleTerminalsAndReportsTheExcludedGuests() {
        // 비회원 세션은 발급 후 7일(GuestSessionProcessor.LIFETIME)에 만료하고 종료는 발급 뒤라, N = 7 의 창 끝은 언제나 만료보다 늦다.
        var observedAt = DAY_END.plus(Duration.ofDays(7));
        for (long id = 21; id <= 23; id++) {
            var issuedAt = DAY_START.minusSeconds(id);
            session(id, issuedAt.plus(Duration.ofDays(7)), null);
            origin(id, Owner.guest(id), DAY_START.plusSeconds(id));
        }
        received(121, Owner.guest(21), DAY_START.plus(Duration.ofDays(1)));

        var day = enabledAdminMetrics(7, observedAt).readDaily(SEOUL_DATE, SEOUL_DATE.plusDays(1)).days().getFirst();

        assertThat(day.recontact()).isEqualTo(new Recontact(Recontact.Status.NO_ELIGIBLE_TERMINALS, 7, 0L, 0L, 3L, null));
        assertThat(day.recontactRate()).isNull();
    }

    @Test
    void countsTheFirstTerminalInTheHalfOpenCohortAndOneRecontactBeyondTo() {
        Owner returning = Owner.member(1);
        origin(1, returning, FROM);
        terminal(11, 1, "HUMAN_ACTIVE", "CLOSED", FROM);
        terminal(12, 1, "RESOLVED", "CLOSED", FROM.plusSeconds(10));
        received(101, returning, TO.plusSeconds(1));
        received(102, returning, TO.plusSeconds(2));

        origin(2, Owner.member(2), TO);
        origin(3, Owner.member(3), FROM.minus(1, ChronoUnit.MICROS));
        terminal(31, 3, "RESOLVED", "CLOSED", FROM.plusSeconds(1));
        Owner notYetObserved = Owner.member(4);
        conversation(4, notYetObserved);
        terminal(40, 4, "HUMAN_ACTIVE", "RESOLVED", FROM);
        message(4, notYetObserved, 1, AS_OF);

        assertThat(recontactObservation.read(FROM, TO, AS_OF, 1, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(1, 1, 0));
        assertThat(recontactObservation.read(FROM.plusNanos(1), TO, AS_OF, 1, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(0, 0, 0));
        assertThat(recontactObservation.read(FROM, TO.plusNanos(1), AS_OF, 1, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(2, 1, 0));
        assertThat(recontactObservation.read(FROM, TO, AS_OF.plusNanos(1), 1, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(2, 1, 0));

        var existingCounts = metrics.read(FROM, TO, AS_OF);
        assertThat(existingCounts.resolvedCount()).isEqualTo(1);
        assertThat(existingCounts.closedCount()).isZero();
    }

    @Test
    void requiresElapsedWindowMaturityAndKeepsStrictEndpointsAcrossDst() {
        assertThat(jdbc.queryForObject("show timezone", String.class)).isEqualTo("America/New_York");
        for (int id = 1; id <= 6; id++) {
            origin(id, Owner.member(id), FROM);
        }
        received(101, Owner.member(1), FROM);
        received(102, Owner.member(2), WINDOW_END);
        received(103, Owner.member(3), WINDOW_END.minus(1, ChronoUnit.MICROS));
        received(104, Owner.member(4), WINDOW_END.plus(1, ChronoUnit.MICROS));
        message(5, Owner.member(5), 2, FROM.plusSeconds(1));
        received(106, Owner.member(6), FROM.minusSeconds(1));
        message(106, Owner.member(6), 2, FROM.plusSeconds(1));

        var pending = recontactObservation.read(FROM, TO, WINDOW_END.minusNanos(1), 1, guestSessions::observationUntil);
        assertThat(pending).isEqualTo(new ConversationRecontactCounts(0, 0, 0));
        assertThat(pending.recontactRate()).isEmpty();

        var complete = recontactObservation.read(FROM, TO, WINDOW_END, 1, guestSessions::observationUntil);
        assertThat(complete).isEqualTo(new ConversationRecontactCounts(6, 1, 0));
        assertThat(complete.recontactRate()).contains(new ConversationRecontactRate(1, 6));
        assertThat(recontactObservation.read(FROM, TO, AS_OF, 1, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(6, 1, 0));
        assertThat(recontactObservation.read(FROM, TO, AS_OF, 2, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(6, 3, 0));
    }

    @Test
    void usesTheLowestObservedCustomerSequenceRatherThanTheEarliestTimestamp() {
        Owner owner = Owner.member(1);
        origin(1, owner, FROM);
        received(101, owner, AS_OF);
        message(101, owner, 2, FROM.plusSeconds(1));

        assertThat(recontactObservation.read(FROM, TO, AS_OF, 1, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(1, 1, 0));
        assertThat(recontactObservation.read(FROM, TO, AS_OF.plusNanos(1), 1, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(1, 0, 0));
    }

    @Test
    void requiresWholeWindowGuestEligibilityAndMatchesOwnersWithinTheirType() {
        Instant beforeEnd = WINDOW_END.minus(1, ChronoUnit.MICROS);
        Instant afterEnd = WINDOW_END.plus(1, ChronoUnit.MICROS);
        session(11, beforeEnd, afterEnd);
        session(12, WINDOW_END, afterEnd);
        session(13, afterEnd, beforeEnd);
        session(14, afterEnd, WINDOW_END);
        session(16, afterEnd, null);
        session(17, afterEnd, null);
        session(18, afterEnd, null);
        for (int id = 11; id <= 15; id++) {
            Owner guest = Owner.guest(id);
            origin(id, guest, FROM);
            received(100 + id, guest, FROM.plusSeconds(1));
        }

        origin(16, Owner.guest(16), FROM);
        received(116, Owner.member(16), FROM.plusSeconds(1));
        received(117, Owner.guest(17), FROM.plusSeconds(1));
        origin(18, Owner.member(18), FROM);
        received(118, Owner.guest(18), FROM.plusSeconds(1));

        // 11 · 13 은 창 끝 전 만료 · 폐기, 15 는 세션 기록이 없어 분모에서 빠진다.
        assertThat(recontactObservation.read(FROM, TO, AS_OF, 1, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(4, 2, 3));
    }

    @Test
    void countsEveryTerminalOnceAcrossKeysetPages() {
        jdbc.update("""
            insert into support.support_conversation
                (id, created_at, updated_at, channel, last_seq, locale, member_id, status, version)
            select id, ?, ?, 'WEB', 1, 'KO', id, 'RESOLVED', 0
            from generate_series(1, 501) as ids(id)
            """, Timestamp.from(FROM), Timestamp.from(FROM));
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, author_member_id, client_message_id, status, content, created_at, updated_at)
            select id * 100 + 1, id, 1, 'CUSTOMER', id, '00000000-0000-0000-0000-' || lpad(id::text, 12, '0'), 'COMPLETED', 'fixture', ?, ?
            from generate_series(1, 501) as ids(id)
            """, Timestamp.from(FROM.minusSeconds(1)), Timestamp.from(FROM.minusSeconds(1)));
        jdbc.update("""
            insert into support.support_conversation_event
                (id, conversation_id, kind, from_status, to_status, actor_type, actor_member_id, occurred_at, created_at, updated_at)
            select id, id, 'STATUS_CHANGED', 'HUMAN_ACTIVE', 'RESOLVED', 'ADMIN', 1, ?, ?, ?
            from generate_series(1, 501) as ids(id)
            """, Timestamp.from(FROM), Timestamp.from(FROM), Timestamp.from(FROM));
        received(601, Owner.member(500), FROM.plusSeconds(1));
        received(602, Owner.member(501), FROM.plusSeconds(1));

        assertThat(recontactObservation.read(FROM, TO, AS_OF, 1, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(501, 2, 0));
    }

    @Test
    void validatesInputsAndReturnsZeroForAnEmptyStoredCohort() {
        assertInvalid(FROM, TO, AS_OF, 0);
        assertInvalid(FROM, TO, AS_OF, -1);
        assertInvalid(TO, FROM, AS_OF, 1);
        assertInvalid(FROM, FROM.plus(Duration.ofDays(31)).plusNanos(1), AS_OF, 1);
        assertInvalid(FROM, TO, Instant.parse("+10000-01-01T00:00:00Z"), 1);

        origin(1, Owner.member(1), FROM);
        assertThat(recontactObservation.read(FROM, TO, AS_OF, Integer.MAX_VALUE, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(0, 0, 0));
        assertThat(recontactObservation.read(FROM.plusNanos(1), FROM.plusNanos(2), AS_OF, 1, guestSessions::observationUntil)).isEqualTo(new ConversationRecontactCounts(0, 0, 0));
    }

    /** 기본(꺼짐) 설정의 빈과 같은 구성으로 관측을 켠 어드민 일별 지표 Facade — 날짜 반복 · 판정 · 관측을 실제 경로로 지난다. */
    private ConversationMetricsAdminFacade enabledAdminMetrics(int observationDays, Instant now) {
        var properties = new SupportRecontactMetricsProperties(true, observationDays);
        return new ConversationMetricsAdminFacade(storedMetrics, aiUsage, aiResponse, new ConversationRecontactProcessor(properties),
            recontactObservation, new ConversationAutomaticResolutionProcessor(new SupportAutomaticResolutionMetricsProperties(null), properties),
            automaticObservation, guestSessions, presenter, Clock.fixed(now, ZoneOffset.UTC));
    }

    private void assertInvalid(Instant from, Instant to, Instant asOf, int days) {
        assertThatExceptionOfType(ConversationMetricsException.class)
            .isThrownBy(() -> recontactObservation.read(from, to, asOf, days, guestSessions::observationUntil))
            .satisfies(exception -> assertThat(exception.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.INVALID_WINDOW));
    }

    private void origin(long id, Owner owner, Instant terminalAt) {
        received(id, owner, terminalAt.minusSeconds(1));
        terminal(id * 10, id, "HUMAN_ACTIVE", "RESOLVED", terminalAt);
    }

    private void received(long id, Owner owner, Instant createdAt) {
        conversation(id, owner);
        message(id, owner, 1, createdAt);
    }

    private void conversation(long id, Owner owner) {
        jdbc.update("""
            insert into support.support_conversation
                (id, created_at, updated_at, channel, last_seq, locale, member_id, guest_session_id, status, version)
            values (?, ?, ?, 'WEB', 0, 'KO', ?, ?, 'RESOLVED', 0)
            """, id, Timestamp.from(FROM), Timestamp.from(FROM), owner.memberId(), owner.guestSessionId());
    }

    private void message(long id, Owner owner, long seq, Instant createdAt) {
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, author_member_id, author_guest_session_id,
                 client_message_id, status, content, created_at, updated_at)
            values (?, ?, ?, 'CUSTOMER', ?, ?, ?, 'COMPLETED', 'fixture', ?, ?)
            """, id * 100 + seq, id, seq, owner.memberId(), owner.guestSessionId(), new UUID(id, seq).toString(),
            Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    private void agentReply(long conversationId, Instant createdAt) {
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, author_member_id, client_message_id, status, content, created_at, updated_at)
            values (?, ?, 2, 'AGENT', 99, ?, 'COMPLETED', 'fixture', ?, ?)
            """, conversationId * 100 + 2, conversationId, new UUID(conversationId, 2).toString(), Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    private void aiReply(long conversationId, long seq, long sourceId, Instant createdAt, AiOrigin origin) {
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, source_customer_message_id, knowledge_document_id,
                 knowledge_revision_number, shipment_answer, status, content, created_at, updated_at)
            values (?, ?, ?, 'AI', ?, ?, ?, ?, 'COMPLETED', 'fixture', ?, ?)
            """, conversationId * 100 + seq, conversationId, seq, sourceId,
            origin == AiOrigin.FAQ ? 10L : null, origin == AiOrigin.FAQ ? 1 : null, origin == AiOrigin.SHIPMENT,
            Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    private enum AiOrigin { INTERNAL, FAQ, SHIPMENT }

    private void terminal(long id, long conversationId, String fromStatus, String toStatus, Instant occurredAt) {
        jdbc.update("""
            insert into support.support_conversation_event
                (id, conversation_id, kind, from_status, to_status, actor_type, actor_member_id, occurred_at, created_at, updated_at)
            values (?, ?, 'STATUS_CHANGED', ?, ?, 'ADMIN', 1, ?, ?, ?)
            """, id, conversationId, fromStatus, toStatus, Timestamp.from(occurredAt), Timestamp.from(occurredAt), Timestamp.from(occurredAt));
    }

    private void session(long id, Instant expiresAt, Instant revokedAt) {
        jdbc.update("""
            insert into support.support_guest_session (id, created_at, updated_at, expires_at, revoked_at, token_hash, version)
            values (?, ?, ?, ?, ?, ?, 0)
            """, id, Timestamp.from(FROM), Timestamp.from(FROM), Timestamp.from(expiresAt),
            revokedAt == null ? null : Timestamp.from(revokedAt), "%043d".formatted(id));
    }

    private record Owner(Long memberId, Long guestSessionId) {
        static Owner member(long id) {
            return new Owner(id, null);
        }

        static Owner guest(long id) {
            return new Owner(null, id);
        }
    }
}
