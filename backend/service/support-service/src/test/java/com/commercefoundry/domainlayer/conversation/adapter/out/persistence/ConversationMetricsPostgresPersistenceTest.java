package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.AiUsage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.AiResponse;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.AutomaticResolution;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.Day;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse.Recontact;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationMetricsAdminPresenter;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationMetricsInternalResponse;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.presenter.ConversationMetricsInternalPresenter;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.ConversationDailyMetricsRepository;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationDailyMetricsUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationAgentFirstResponseFacade;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationDailyMetricsFacade;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationMetricsAdminFacade;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationMetricsInternalFacade;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationResolutionEvidenceFacade;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiFailurePort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationAiUsagePort;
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
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationResolutionEvidence;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.global.properties.SupportAutomaticResolutionMetricsProperties;
import com.commercefoundry.global.properties.SupportRecontactMetricsProperties;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(SupportMessageTestPostgres.RESOURCE_LOCK)
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
@Import({ConversationMetricsReadAdapter.class, ConversationMetricsProcessor.class,
    ConversationMetricsInternalFacade.class, ConversationMetricsInternalPresenter.class,
    ConversationMetricsAdminFacade.class, ConversationMetricsAdminPresenter.class,
    ConversationDailyMetricsFacade.class, ConversationDailyMetricsProcessor.class, ConversationDailyMetricsStoreAdapter.class,
    ConversationAiUsageProcessor.class, ConversationAiResponseProcessor.class, ConversationResolutionEvidenceFacade.class, ConversationAgentFirstResponseFacade.class,
    ConversationRecontactProcessor.class, ConversationRecontactObservationProcessor.class,
    ConversationAutomaticResolutionProcessor.class, ConversationAutomaticResolutionObservationProcessor.class})
@EnableConfigurationProperties({SupportRecontactMetricsProperties.class, SupportAutomaticResolutionMetricsProperties.class})
class ConversationMetricsPostgresPersistenceTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = SupportMessageTestPostgres.instance();

    private static final Instant FROM = Instant.parse("2026-11-29T00:00:00Z");
    private static final Instant TO = FROM.plusSeconds(3600);
    private static final Instant AS_OF = TO.plusSeconds(60);
    private static final Instant CAPTURED_AT = Instant.parse("2026-12-07T00:00:00.123456Z");
    private static final Group ZERO_COST = new Group("support-faq", null, "fixture-model", "USD", new Tokens(4, 0, 0, 0), 0L, 0L, null, null);

    private static final LocalDate METRIC_DATE = LocalDate.of(2026, 11, 29);
    private static final Instant SEOUL_MIDNIGHT = Instant.parse("2026-11-28T15:00:00Z");
    private static final Instant NEXT_SEOUL_MIDNIGHT = Instant.parse("2026-11-29T15:00:00Z");

    @Autowired ConversationMetricsProcessor metrics;
    @Autowired ConversationResolutionEvidenceFacade resolutionEvidence;
    @Autowired ConversationAgentFirstResponseFacade firstResponse;
    @Autowired ConversationDailyMetricsUseCase dailyMetrics;
    @Autowired ConversationDailyMetricsRepository dailyMetricsRepository;
    @MockitoSpyBean ConversationMetricsReadAdapter metricsReadAdapter;
    @Autowired JdbcTemplate jdbc;
    @Autowired ConversationMetricsInternalFacade internalMetrics;
    @Autowired ConversationMetricsAdminFacade adminMetrics;
    @MockitoBean ConversationAiUsagePort ledger;
    @MockitoBean ConversationAiFailurePort aiFailures;
    @MockitoBean Clock clock;
    @MockitoBean GuestSessionProcessor guestSessions;

    @BeforeAll
    static void verifySharedDatabaseIsEmpty(@Autowired JdbcTemplate jdbc) {
        SupportMessageTestPostgres.assertEmpty(jdbc);
        assertThat(jdbc.queryForObject("select count(*) from support.support_cs_daily_metrics", Long.class))
            .as("Committed daily metrics at class start")
            .isZero();
    }

    @AfterAll
    static void clearCommittedRows(@Autowired JdbcTemplate jdbc, @Autowired PlatformTransactionManager transactionManager) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.update("delete from support.support_cs_daily_metrics");
            SupportMessageTestPostgres.clearCommittedRows(jdbc, transactionManager);
        });
    }

    @BeforeEach
    void setObservationClock() {
        when(clock.instant()).thenReturn(CAPTURED_AT);
    }

    @AfterEach
    void clearFixtures() {
        jdbc.update("delete from support.support_cs_daily_metrics");
        jdbc.update("delete from support.support_conversation_event");
        jdbc.update("delete from support.support_message");
        jdbc.update("delete from support.support_conversation");
    }

    @Test
    void observesFirstAgentBySequenceAndSeparatesUnansweredFromZeroAndClockSkew() {
        conversations(1, 2, 3, 4, 5, 6, 7);
        // 접수 전 상담원 메시지는 답변이 아니다. 이후 두 답변의 저장 시각과 순번도 다를 수 있다.
        message(1, 1, "AGENT", FROM);
        message(1, 2, "CUSTOMER", FROM);
        message(1, 3, "AI", FROM.plusSeconds(1));
        message(1, 4, "AGENT", TO.plus(7, ChronoUnit.MICROS));
        message(1, 5, "AGENT", FROM.plusSeconds(2));

        message(2, 1, "CUSTOMER", FROM);
        message(2, 2, "AI", FROM.plusSeconds(1));
        handoff(21, 2, FROM.plusSeconds(2));
        resolve(22, 2, FROM.plusSeconds(3));
        message(3, 1, "CUSTOMER", FROM);
        message(3, 2, "AGENT", FROM);
        message(4, 1, "CUSTOMER", FROM);
        message(4, 2, "AGENT", FROM.minus(1, ChronoUnit.MICROS));
        message(4, 3, "AGENT", FROM.plusSeconds(1));

        message(5, 1, "AGENT", FROM); // 고객 접수가 곁들여지지 않은 상담
        message(6, 1, "CUSTOMER", FROM.minusSeconds(1));
        message(6, 2, "CUSTOMER", FROM);
        message(6, 3, "AGENT", FROM.plusSeconds(1));
        message(7, 1, "CUSTOMER", TO);
        message(8, 1, "CUSTOMER", FROM); // 대화 행이 없는 메시지

        var observation = firstResponse.read(FROM, TO, AS_OF);
        assertThat(observation).isEqualTo(new ConversationAgentFirstResponse(2, 1, 1, BigInteger.valueOf(3_600_000_007L)));
        assertThat(observation.receivedCount()).isEqualTo(metrics.read(FROM, TO, AS_OF).receivedCount());
        assertThat(observation.observedReplyCount()).isEqualTo(3);
    }

    @Test
    void dailyObservationUsesSeoulReceiptDayAndDistinguishesZeroFromAnUnmeasuredAverage() {
        LocalDate date = METRIC_DATE.plusDays(1);
        Instant start = NEXT_SEOUL_MIDNIGHT;
        Instant end = start.plus(1, ChronoUnit.DAYS);
        Instant justBeforeMidnight = end.minus(1, ChronoUnit.MICROS);
        conversations(1, 2, 3, 4, 5, 6);
        message(1, 1, "CUSTOMER", start);
        message(1, 2, "AGENT", start);
        message(2, 1, "CUSTOMER", justBeforeMidnight);
        message(2, 2, "AGENT", end);
        message(3, 1, "CUSTOMER", start.plusSeconds(1));
        message(3, 2, "AGENT", start);
        message(4, 1, "CUSTOMER", start.plusSeconds(2));
        message(4, 2, "AI", start.plusSeconds(3));
        message(5, 1, "CUSTOMER", end);
        message(5, 2, "AGENT", end);
        message(6, 1, "CUSTOMER", start.minus(1, ChronoUnit.MICROS));
        handoff(21, 2, end);
        event(41, 4, "STATUS_CHANGED", "AI_ACTIVE", "CLOSED", justBeforeMidnight);

        var atMidnight = firstResponse.readDaily(date, end);
        assertThat(atMidnight.counts()).isEqualTo(new ConversationMetricsCounts(4, 0, 0, 1, 0));
        assertThat(atMidnight.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(1, 2, 1, BigInteger.ZERO));
        assertThat(atMidnight.firstResponse().averageMicros()).contains(new AverageMicros(BigInteger.ZERO, 1));

        var justAfterMidnight = firstResponse.readDaily(date, end.plusNanos(100));
        assertThat(justAfterMidnight.metricDate()).isEqualTo(date);
        assertThat(justAfterMidnight.asOf()).isEqualTo(end.plus(1, ChronoUnit.MICROS));
        assertThat(justAfterMidnight.counts()).isEqualTo(new ConversationMetricsCounts(4, 1, 0, 1, 0));
        assertThat(justAfterMidnight.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(2, 1, 1, BigInteger.ONE));
        assertThat(justAfterMidnight.firstResponse().averageMicros()).contains(new AverageMicros(BigInteger.ONE, 2));

        var nextDay = firstResponse.readDaily(date.plusDays(1), end.plusNanos(100));
        assertThat(nextDay.counts().receivedCount()).isEqualTo(1);
        assertThat(nextDay.firstResponse().averageMicros()).contains(new AverageMicros(BigInteger.ZERO, 1));

        var previousDay = firstResponse.readDaily(date.minusDays(1), end);
        assertThat(previousDay.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(0, 1, 0, BigInteger.ZERO));
        assertThat(previousDay.firstResponse().averageMicros()).isEmpty();

        var beforeReceipts = firstResponse.readDaily(date, start);
        assertThat(beforeReceipts.counts().receivedCount()).isZero();
        assertThat(beforeReceipts.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(0, 0, 0, BigInteger.ZERO));
        assertThat(beforeReceipts.firstResponse().averageMicros()).isEmpty();

        assertThat(jdbc.queryForObject("select count(*) from support.support_cs_daily_metrics", Long.class)).isZero();
        verifyNoInteractions(ledger);
    }

    @Test
    void dailyCountsAndFirstResponseUseOneSnapshotWhenANewReceiptCommitsBetweenReads() {
        conversations(1);
        message(1, 1, "CUSTOMER", FROM);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
            try (var writer = Executors.newSingleThreadExecutor()) {
                writer.submit(() -> {
                    conversations(2);
                    message(2, 1, "CUSTOMER", FROM);
                    message(2, 2, "AGENT", FROM.plusSeconds(1));
                }).get(10, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).doCallRealMethod().when(metricsReadAdapter).findAgentResponseSamples(SEOUL_MIDNIGHT, NEXT_SEOUL_MIDNIGHT, AS_OF, 0L, 500);

        var first = firstResponse.readDaily(METRIC_DATE, AS_OF);
        assertThat(first.counts().receivedCount()).isEqualTo(1);
        assertThat(first.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(0, 1, 0, BigInteger.ZERO));
        assertThat(first.firstResponse().averageMicros()).isEmpty();

        var next = firstResponse.readDaily(METRIC_DATE, AS_OF);
        assertThat(next.counts().receivedCount()).isEqualTo(2);
        assertThat(next.firstResponse()).isEqualTo(new ConversationAgentFirstResponse(1, 1, 0, BigInteger.valueOf(1_000_000L)));
        assertThat(jdbc.queryForObject("select count(*) from support.support_cs_daily_metrics", Long.class)).isZero();
        verifyNoInteractions(ledger);
    }

    @Test
    void appliesTheCutoffBeforeSelectingTheFirstAgentSequence() {
        conversations(1, 2);
        message(1, 1, "CUSTOMER", FROM);
        message(1, 2, "AGENT", TO);
        message(1, 3, "AGENT", FROM.plus(1, ChronoUnit.MICROS));
        message(2, 1, "CUSTOMER", FROM);
        message(2, 2, "AGENT", TO);

        assertThat(firstResponse.read(FROM, TO, TO))
            .isEqualTo(new ConversationAgentFirstResponse(1, 1, 0, BigInteger.ONE));
        assertThat(firstResponse.read(FROM, TO, TO.plusNanos(100)))
            .isEqualTo(new ConversationAgentFirstResponse(2, 0, 0, BigInteger.valueOf(7_200_000_000L)));
        assertThat(firstResponse.read(FROM, TO, FROM))
            .isEqualTo(new ConversationAgentFirstResponse(0, 0, 0, BigInteger.ZERO));
        assertThat(firstResponse.read(FROM.plusNanos(100), FROM.plusNanos(900), AS_OF))
            .isEqualTo(new ConversationAgentFirstResponse(0, 0, 0, BigInteger.ZERO));
    }

    @Test
    void keepsOneSnapshotAcrossBatchesAndObservesLateCommitsOnTheNextRead() {
        jdbc.update("""
            insert into support.support_conversation
                (id, created_at, updated_at, channel, last_seq, locale, member_id, open_member_id, status, version)
            select id, ?, ?, 'WEB', 1, 'KO', id, id, 'AI_ACTIVE', 0
            from generate_series(1, 501) id
            """, Timestamp.from(FROM), Timestamp.from(FROM));
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, author_member_id, client_message_id, status, content, created_at, updated_at)
            select id * 100 + 1, id, 1, 'CUSTOMER', id, gen_random_uuid()::text, 'COMPLETED', 'fixture', ?, ?
            from generate_series(1, 501) id
            """, Timestamp.from(FROM), Timestamp.from(FROM));
        doAnswer(invocation -> {
            Object firstBatch = invocation.callRealMethod();
            try (var writer = Executors.newSingleThreadExecutor()) {
                writer.submit(() -> message(501, 2, "AGENT", FROM.plusSeconds(1))).get(10, TimeUnit.SECONDS);
            }
            return firstBatch;
        }).doCallRealMethod().when(metricsReadAdapter).findAgentResponseSamples(FROM, TO, AS_OF, 0L, 500);

        assertThat(firstResponse.read(FROM, TO, AS_OF))
            .isEqualTo(new ConversationAgentFirstResponse(0, 501, 0, BigInteger.ZERO));
        assertThat(firstResponse.read(FROM, TO, AS_OF))
            .isEqualTo(new ConversationAgentFirstResponse(1, 500, 0, BigInteger.valueOf(1_000_000L)));
    }

    @Test
    void countsFirstCustomerMessageAndAnyObservedHandoffInTheReceiptCohort() {
        conversations(1, 2, 3, 4, 5, 6);
        message(1, 1, "CUSTOMER", FROM);
        message(1, 2, "CUSTOMER", FROM);
        handoff(11, 1, FROM.minusSeconds(1));
        event(12, 1, "HANDOFF_CANCELLED", "WAITING_AGENT", "AI_ACTIVE", FROM);
        handoff(13, 1, TO);

        message(2, 1, "CUSTOMER", FROM.minusSeconds(1));
        message(2, 2, "CUSTOMER", FROM);
        handoff(21, 2, FROM);
        message(3, 1, "CUSTOMER", TO);
        handoff(41, 4, FROM);

        message(5, 1, "CUSTOMER", FROM);
        handoff(51, 5, TO);
        message(6, 1, "CUSTOMER", FROM);
        handoff(61, 6, AS_OF);
        message(7, 1, "CUSTOMER", FROM);

        assertThat(metrics.read(FROM, TO, AS_OF)).isEqualTo(new ConversationMetricsCounts(3, 2, 0, 0, 0));
        assertThat(metrics.read(FROM, TO, TO)).isEqualTo(new ConversationMetricsCounts(3, 1, 0, 0, 0));
        assertThat(metrics.read(FROM, TO, FROM)).isEqualTo(new ConversationMetricsCounts(0, 0, 0, 0, 0));
    }

    @Test
    void usesFirstTerminalTransitionIndependentlyOfReceiptAndExcludesEmptyConversations() {
        conversations(1, 2, 3, 4, 5);
        message(1, 1, "CUSTOMER", FROM.minusSeconds(60));
        message(1, 2, "AI", FROM.minusSeconds(30));
        resolve(11, 1, FROM);
        event(12, 1, "STATUS_CHANGED", "RESOLVED", "CLOSED", FROM);
        // 같은 시각의 중복 종료 진입 기록이 있어도 가장 작은 이벤트 아이디 한 건만 쓴다.
        event(13, 1, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", FROM);

        message(2, 1, "CUSTOMER", FROM.minusSeconds(60));
        resolve(21, 2, FROM.minusSeconds(1));
        event(22, 2, "STATUS_CHANGED", "RESOLVED", "CLOSED", FROM.plusSeconds(1));

        event(31, 3, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", FROM);
        message(4, 1, "CUSTOMER", FROM.minusSeconds(1));
        event(41, 4, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", FROM);
        message(5, 1, "CUSTOMER", FROM.minusSeconds(1));
        event(51, 5, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", TO);

        var report = metrics.read(FROM, TO, AS_OF);
        assertThat(report).isEqualTo(new ConversationMetricsCounts(0, 0, 1, 1, 1));
        assertThat(report.terminalCount()).isEqualTo(2);
        assertThat(metrics.read(FROM, AS_OF, TO)).isEqualTo(report);
    }

    @Test
    void limitsUnconfirmedCandidatesToResolvedAiAnswersWithoutAnObservedAgentMessage() {
        conversations(1, 2, 3, 4);
        Instant terminalAt = FROM.plusSeconds(10);
        for (long conversationId = 1; conversationId <= 4; conversationId++) {
            message(conversationId, 1, "CUSTOMER", FROM);
        }
        message(1, 2, "AI", terminalAt);
        resolve(11, 1, terminalAt);
        message(2, 2, "AI", FROM);
        // 종료 요청이 시각을 먼저 읽더라도 그 뒤에 커밋한 실제 상담원 답변은 후보에서 제외한다.
        message(2, 3, "AGENT", terminalAt.plusSeconds(1));
        resolve(21, 2, terminalAt);
        message(3, 2, "AI", terminalAt.plusSeconds(1));
        resolve(31, 3, terminalAt);
        message(4, 2, "AI", FROM);
        event(41, 4, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", terminalAt);

        assertThat(metrics.read(FROM, TO, AS_OF)).isEqualTo(new ConversationMetricsCounts(4, 0, 3, 1, 1));
        assertThat(metrics.read(FROM, TO, terminalAt.plusSeconds(1))).isEqualTo(new ConversationMetricsCounts(4, 0, 3, 1, 2));
    }

    @Test
    void separatesOperatorResolutionFromAgentRepliesAndTerminalsWithoutResolutionEvidence() {
        conversations(1, 2, 3, 4, 5, 6, 7, 8);
        Instant terminalAt = FROM.plusSeconds(10);
        for (long conversationId : new long[] {1, 2, 3, 4, 6, 7, 8}) {
            message(conversationId, 1, "CUSTOMER", FROM);
        }

        // 고객 확인 기록이 없어도 운영자의 해결 전이와 기존 AI 후보가 같이 관측된다.
        message(1, 2, "AI", FROM.plusSeconds(1));
        resolve(11, 1, terminalAt);

        message(2, 2, "AGENT", FROM.plusSeconds(1));
        message(2, 3, "AGENT", FROM.plusSeconds(2));
        event(21, 2, "STATUS_CHANGED", "HUMAN_ACTIVE", "CLOSED", terminalAt);

        message(3, 2, "AI", FROM.plusSeconds(1));
        event(31, 3, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", terminalAt);
        message(4, 2, "AI", FROM.plusSeconds(1)); // 종료가 기록되지 않은 무응답 대화
        event(51, 5, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", terminalAt); // 고객 접수 없음
        // 현재 도메인이 쓰지 않는 전이도 해결 상태만으로 운영자 해결로 분류하지 않는다.
        event(61, 6, "STATUS_CHANGED", "HUMAN_ACTIVE", "RESOLVED", terminalAt, "SYSTEM");
        event(71, 7, "STATUS_CHANGED", "AI_ACTIVE", "RESOLVED", terminalAt);

        event(81, 8, "STATUS_CHANGED", "HUMAN_ACTIVE", "CLOSED", terminalAt, "SYSTEM");

        var result = resolutionEvidence.read(FROM, TO, AS_OF);
        assertThat(result).isEqualTo(new ConversationResolutionEvidence(6, 1, 1, 1, 1, 0));
        assertThat(result.terminalWithoutRecordedResolutionCount()).isEqualTo(5);
        assertThat(result.terminalWithoutRecognizedOperatorTransitionCount()).isEqualTo(3);
        assertThat(metrics.read(FROM, TO, AS_OF)).isEqualTo(new ConversationMetricsCounts(7, 0, 3, 3, 1));
    }

    @Test
    void customerConfirmationsAreRecordedResolutionsAndNotUnconfirmedCandidates() {
        conversations(1, 2, 3, 4);
        Instant terminalAt = FROM.plusSeconds(10);
        for (long conversationId = 1; conversationId <= 4; conversationId++) {
            message(conversationId, 1, "CUSTOMER", FROM);
            message(conversationId, 2, "AI", FROM.plusSeconds(1));
        }
        event(11, 1, "STATUS_CHANGED", "AI_ACTIVE", "RESOLVED", terminalAt, "CUSTOMER");
        event(21, 2, "STATUS_CHANGED", "AI_ACTIVE", "RESOLVED", terminalAt, "GUEST");
        resolve(31, 3, terminalAt);
        event(41, 4, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", terminalAt);

        var result = resolutionEvidence.read(FROM, TO, AS_OF);
        assertThat(result).isEqualTo(new ConversationResolutionEvidence(4, 1, 0, 0, 1, 2));
        assertThat(result.terminalWithoutRecordedResolutionCount()).isEqualTo(1);
        assertThat(result.terminalWithoutRecognizedOperatorTransitionCount()).isEqualTo(2);
        assertThat(metrics.read(FROM, TO, AS_OF)).isEqualTo(new ConversationMetricsCounts(4, 0, 3, 1, 1));
    }

    @Test
    void usesFirstTerminalAndExclusiveBoundsForResolutionEvidence() {
        conversations(1, 2, 3, 4);
        for (long conversationId = 1; conversationId <= 4; conversationId++) {
            message(conversationId, 1, "CUSTOMER", FROM.minusSeconds(60));
        }

        resolve(11, 1, FROM);
        event(12, 1, "STATUS_CHANGED", "RESOLVED", "CLOSED", FROM.plusSeconds(1), "SYSTEM");
        message(1, 2, "AGENT", AS_OF); // 종료 시각보다 늦어도 컷오프 이후에 관측할 수 있다.
        resolve(21, 2, FROM.minus(1, ChronoUnit.MICROS));
        event(22, 2, "STATUS_CHANGED", "RESOLVED", "CLOSED", FROM.plusSeconds(1), "SYSTEM");
        // 합성 재진입 행은 조회 기간 이전의 첫 종료가 있으면 집계하지 않는다.
        event(23, 2, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", FROM.plusSeconds(2));
        event(31, 3, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", TO);
        event(41, 4, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", FROM);
        resolve(42, 4, FROM); // 같은 발생 시각이면 더 작은 id의 첫 종료를 사용한다.

        assertThat(resolutionEvidence.read(FROM, TO, AS_OF)).isEqualTo(new ConversationResolutionEvidence(2, 1, 0, 0, 1, 0));
        assertThat(resolutionEvidence.read(FROM, TO, AS_OF.plusNanos(100))).isEqualTo(new ConversationResolutionEvidence(2, 1, 1, 0, 1, 0));
        assertThat(resolutionEvidence.read(FROM, TO.plusNanos(100), TO)).isEqualTo(new ConversationResolutionEvidence(2, 1, 0, 0, 1, 0));
        assertThat(resolutionEvidence.read(FROM, TO.plusNanos(100), TO.plusNanos(100)))
            .isEqualTo(new ConversationResolutionEvidence(3, 1, 0, 0, 2, 0));
        assertThat(resolutionEvidence.read(FROM.plusNanos(100), TO, AS_OF)).isEqualTo(new ConversationResolutionEvidence(0, 0, 0, 0, 0, 0));
        assertThat(resolutionEvidence.read(FROM.plusNanos(100), FROM.plusNanos(900), AS_OF))
            .isEqualTo(new ConversationResolutionEvidence(0, 0, 0, 0, 0, 0));
        assertThat(resolutionEvidence.read(FROM, TO, FROM)).isEqualTo(new ConversationResolutionEvidence(0, 0, 0, 0, 0, 0));
    }

    @Test
    void rejectsInvalidResolutionEvidenceWindows() {
        assertThatExceptionOfType(ConversationMetricsException.class)
            .isThrownBy(() -> resolutionEvidence.read(FROM, FROM, AS_OF))
            .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.INVALID_WINDOW));
        assertThatExceptionOfType(ConversationMetricsException.class)
            .isThrownBy(() -> resolutionEvidence.read(FROM, FROM.plus(32, ChronoUnit.DAYS), AS_OF))
            .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.INVALID_WINDOW));
        assertThatExceptionOfType(ConversationMetricsException.class)
            .isThrownBy(() -> resolutionEvidence.read(null, TO, AS_OF))
            .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.INVALID_WINDOW));
        assertThatExceptionOfType(ConversationMetricsException.class)
            .isThrownBy(() -> resolutionEvidence.read(FROM, TO, Instant.parse("0000-12-31T23:59:59Z")))
            .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.INVALID_WINDOW));
        assertThat(resolutionEvidence.read(FROM, FROM.plus(31, ChronoUnit.DAYS), AS_OF))
            .isEqualTo(new ConversationResolutionEvidence(0, 0, 0, 0, 0, 0));
    }

    @Test
    void internalReadPreservesHalfOpenNanosecondBoundsWithPostgresTimestamps() {
        conversations(1);
        message(1, 1, "CUSTOMER", FROM);
        handoff(11, 1, FROM);
        Instant afterEvent = FROM.plusNanos(100);

        var included = internalMetrics.read(FROM.minusSeconds(1), afterEvent, afterEvent);
        assertThat(included.receivedCount()).isEqualTo(1);
        assertThat(included.handoffRequestedCount()).isEqualTo(1);
        assertThat(included.asOf()).isEqualTo(afterEvent);
        assertThat(internalMetrics.read(afterEvent, TO, AS_OF).receivedCount()).isZero();
    }

    @Test
    void rejectsEmptyOrReversedQueryWindows() {
        assertThatIllegalArgumentException().isThrownBy(() -> metrics.read(FROM, FROM, AS_OF));
        assertThatIllegalArgumentException().isThrownBy(() -> metrics.read(TO, FROM, AS_OF));
    }

    @Test
    void adminReadsTheLatestPersistedSnapshotsInsideTheHalfOpenDateRange() {
        LocalDate missingDay = METRIC_DATE.plusDays(1);
        LocalDate emptyDay = METRIC_DATE.plusDays(2);
        LocalDate upperBound = METRIC_DATE.plusDays(3);
        Instant cutoff = AS_OF.plus(4, ChronoUnit.DAYS);

        dailyMetrics.rebuild(upperBound, cutoff);
        dailyMetrics.rebuild(emptyDay, cutoff);
        dailyMetrics.rebuild(METRIC_DATE.minusDays(1), cutoff);
        dailyMetrics.rebuild(METRIC_DATE, AS_OF);
        conversations(1, 2);
        message(1, 1, "CUSTOMER", SEOUL_MIDNIGHT);
        handoff(11, 1, AS_OF);
        dailyMetrics.rebuild(METRIC_DATE, cutoff.minusSeconds(1));
        // 원천에는 새 접수가 생겼지만 아직 재집계하지 않았으므로 저장 스냅숏에는 반영되지 않는다.
        message(2, 1, "CUSTOMER", FROM);

        var report = adminMetrics.readDaily(METRIC_DATE, upperBound);

        assertThat(report.zone()).isEqualTo("Asia/Seoul");
        assertThat(report.days()).hasSize(3);
        assertThat(report.days().get(0)).satisfies(day -> {
            assertThat(day.metricDate()).isEqualTo(METRIC_DATE);
            assertThat(day.asOf()).isEqualTo(cutoff.minusSeconds(1));
            assertThat(day.receivedCount()).isEqualTo(1);
            assertThat(day.handoffRequestedCount()).isEqualTo(1);
            assertThat(day.handoffRate()).isEqualByComparingTo("1.0000");
        });
        assertThat(report.days().get(1)).satisfies(day -> {
            assertThat(day.metricDate()).isEqualTo(missingDay);
            assertThat(day.asOf()).isNull();
            assertThat(day.receivedCount()).isNull();
        });
        assertThat(report.days().get(2)).satisfies(day -> {
            assertThat(day.metricDate()).isEqualTo(emptyDay);
            assertThat(day.asOf()).isEqualTo(cutoff);
            assertThat(day.receivedCount()).isZero();
            assertThat(day.handoffRate()).isNull();
        });
        assertThat(dailyMetricsRepository.findById(missingDay)).isEmpty();
    }

    @Test
    void rollupUsesSeoulDayAndKeepsReceiptAndTerminalCohortsSeparate() {
        conversations(1, 2, 3, 4, 5, 6);
        message(1, 1, "CUSTOMER", SEOUL_MIDNIGHT);
        message(1, 2, "CUSTOMER", FROM);
        handoff(11, 1, FROM);
        handoff(12, 1, NEXT_SEOUL_MIDNIGHT);

        message(2, 1, "CUSTOMER", SEOUL_MIDNIGHT.minus(1, ChronoUnit.MICROS));
        message(2, 2, "AI", SEOUL_MIDNIGHT);
        resolve(21, 2, SEOUL_MIDNIGHT);
        event(22, 2, "STATUS_CHANGED", "RESOLVED", "CLOSED", FROM);

        message(3, 1, "CUSTOMER", NEXT_SEOUL_MIDNIGHT);
        event(41, 4, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", FROM);

        // 종료 이벤트 없는 무응답 건은 접수로만 남는다.
        message(5, 1, "CUSTOMER", FROM);
        message(5, 2, "AI", TO);

        message(6, 1, "CUSTOMER", SEOUL_MIDNIGHT.minusSeconds(1));
        event(61, 6, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", NEXT_SEOUL_MIDNIGHT);

        Instant cutoff = NEXT_SEOUL_MIDNIGHT.plusSeconds(1);
        var rebuilt = dailyMetrics.rebuild(METRIC_DATE, cutoff);
        assertThat(rebuilt.counts()).isEqualTo(new ConversationMetricsCounts(2, 1, 1, 0, 1));
        assertThat(rebuilt.counts().handoffRate()).isEqualByComparingTo("0.5000");
        var nextDay = dailyMetrics.rebuild(METRIC_DATE.plusDays(1), cutoff);
        assertThat(nextDay.counts()).isEqualTo(new ConversationMetricsCounts(1, 0, 0, 1, 0));
        assertThat(nextDay.counts().handoffRate()).isEqualByComparingTo("0.0000");
        assertThat(dailyMetricsRepository.findById(METRIC_DATE).orElseThrow().getUnconfirmedAiClosureCandidateCount()).isEqualTo(1);
        assertThat(dailyMetricsRepository.findById(METRIC_DATE.plusDays(1)).orElseThrow().getClosedCount()).isEqualTo(1);
    }

    @Test
    void liveAndStoredDailyMetricsAgreeAcrossSeoulMonthEndWhileUnobservedOutcomesStayUnknown() {
        LocalDate emptyDate = LocalDate.of(2026, 11, 29);
        LocalDate novemberDate = emptyDate.plusDays(1);
        LocalDate decemberDate = novemberDate.plusDays(1);
        LocalDate missingDate = decemberDate.plusDays(1);
        Instant novemberStart = Instant.parse("2026-11-29T15:00:00Z");
        Instant decemberStart = Instant.parse("2026-11-30T15:00:00Z");
        Instant decemberEnd = Instant.parse("2026-12-01T15:00:00Z");
        Instant requestedCutoff = decemberEnd.plus(2, ChronoUnit.DAYS).plusNanos(100);
        Instant storedCutoff = decemberEnd.plus(2, ChronoUnit.DAYS).plus(1, ChronoUnit.MICROS);

        // 집계에 관여하는 원천 행만 넣는다. 전체 상태 전이 흐름은 이 테스트의 대상이 아니다.
        conversations(2, 4, 5);
        conversation(1, 2, "RESOLVED", null);
        conversation(3, 3, "CLOSED", null);
        conversation(6, 6, "RESOLVED", null);

        // 같은 회원이 첫 종료 뒤 자정에 새 대화를 접수한다.
        message(1, 1, "CUSTOMER", decemberStart.minusSeconds(60), 2);
        message(1, 2, "AI", decemberStart.minusSeconds(30));
        resolve(11, 1, decemberStart.minus(1, ChronoUnit.MICROS));
        message(2, 1, "CUSTOMER", decemberStart);

        // 자정의 이관은 기존 접수일에, 최초 종료는 새 날짜에 귀속된다.
        message(3, 1, "CUSTOMER", novemberStart);
        handoff(31, 3, decemberStart);
        event(32, 3, "STATUS_CHANGED", "WAITING_AGENT", "CLOSED", decemberStart);

        // AI 답변 뒤 종료 기록이 없는 상담과 AI 답변 없이 해결 종료된 상담이다.
        message(4, 1, "CUSTOMER", decemberStart);
        message(4, 2, "AI", decemberStart.plusSeconds(1));
        message(6, 1, "CUSTOMER", novemberStart);
        resolve(61, 6, decemberStart.minusSeconds(1));

        // 새 날짜에 원천 사실은 있으나 스냅숏은 만들지 않는다.
        message(5, 1, "CUSTOMER", decemberEnd);

        var novemberCounts = new ConversationMetricsCounts(3, 1, 2, 0, 1);
        var decemberCounts = new ConversationMetricsCounts(2, 0, 0, 1, 0);
        var novemberRate = new BigDecimal("0.3333");
        var decemberRate = new BigDecimal("0.0000");
        var novemberSource = internalMetrics.read(novemberStart, decemberStart, requestedCutoff);
        var decemberSource = internalMetrics.read(decemberStart, decemberEnd, requestedCutoff);

        assertLiveCounts(novemberSource, novemberCounts, novemberRate, requestedCutoff);
        assertLiveCounts(decemberSource, decemberCounts, decemberRate, requestedCutoff);
        assertThat(internalMetrics.read(decemberEnd, decemberEnd.plus(1, ChronoUnit.DAYS), requestedCutoff).receivedCount()).isEqualTo(1);

        assertThat(dailyMetrics.rebuild(novemberDate, requestedCutoff))
            .isEqualTo(new ConversationDailyMetrics(novemberDate, storedCutoff, novemberCounts));
        assertThat(dailyMetrics.rebuild(decemberDate, requestedCutoff))
            .isEqualTo(new ConversationDailyMetrics(decemberDate, storedCutoff, decemberCounts));
        dailyMetrics.rebuild(emptyDate, requestedCutoff);

        // 서울 12-03 00:00 — 조회한 네 날짜가 모두 끝났다. AI 응답 실패 원장은 스냅숏과 무관하게 한 번 읽는다.
        Instant viewedAt = decemberEnd.plus(1, ChronoUnit.DAYS);
        when(clock.instant()).thenReturn(viewedAt);
        when(aiFailures.read(emptyDate, missingDate.plusDays(1), viewedAt)).thenReturn(Optional.empty());
        var report = adminMetrics.readDaily(emptyDate, missingDate.plusDays(1));

        var unavailableCost = new AiUsage(AiUsage.Status.UNAVAILABLE, null, null);
        var unavailableResponse = new AiResponse(AiResponse.Status.UNAVAILABLE, null, null, null, null, null, null, null, null);
        // 재문의 관측은 기본으로 꺼져 있어 저장소도 비회원 세션도 읽지 않는다.
        var disabled = new Recontact(Recontact.Status.DISABLED, null, null, null, null, null);
        var automaticDisabled = new AutomaticResolution(AutomaticResolution.Status.DISABLED, null, null, null, null);
        assertThat(report.zone()).isEqualTo("Asia/Seoul");
        assertThat(report.days()).containsExactly(
            new Day(emptyDate, storedCutoff, 0L, 0L, null, 0L, 0L, 0L, 0L, null, null, null, null, unavailableCost, unavailableResponse, disabled,
                automaticDisabled),
            new Day(novemberDate, storedCutoff, 3L, 1L, novemberRate, 2L, 2L, 0L, 1L, null, null, null, null, unavailableCost, unavailableResponse, disabled,
                automaticDisabled),
            new Day(decemberDate, storedCutoff, 2L, 0L, decemberRate, 1L, 0L, 1L, 0L, null, null, null, null, unavailableCost, unavailableResponse, disabled,
                automaticDisabled),
            new Day(missingDate, null, null, null, null, null, null, null, null, null, null, null, null,
                new AiUsage(AiUsage.Status.NOT_AGGREGATED, null, null), unavailableResponse, disabled, automaticDisabled));
        verify(aiFailures).read(emptyDate, missingDate.plusDays(1), viewedAt);
        verifyNoInteractions(guestSessions);
    }

    @Test
    void rebuildReflectsNewlyObservedAgentEvidenceOnTheFirstTerminalDay() {
        conversation(1, 1, "CLOSED", null);
        conversation(3, 1, "AI_ACTIVE", 1L);
        conversations(2, 4);
        message(1, 1, "CUSTOMER", SEOUL_MIDNIGHT.minus(1, ChronoUnit.MICROS));
        message(1, 2, "AI", FROM);
        handoff(11, 1, FROM);
        // 종료 요청 시각 뒤에 저장된 상담원 답변도 관측 시점에 보이면 후보에서 제외한다.
        resolve(12, 1, NEXT_SEOUL_MIDNIGHT.minus(1, ChronoUnit.MICROS));
        message(1, 3, "AGENT", NEXT_SEOUL_MIDNIGHT);
        event(13, 1, "STATUS_CHANGED", "RESOLVED", "CLOSED", NEXT_SEOUL_MIDNIGHT.plusSeconds(1));
        message(3, 1, "CUSTOMER", NEXT_SEOUL_MIDNIGHT, 1);

        // AI 답변 뒤 종료가 기록되지 않은 상담과 답변 없이 이관한 상담은 접수에만 포함한다.
        message(2, 1, "CUSTOMER", SEOUL_MIDNIGHT);
        message(2, 2, "AI", FROM);
        message(4, 1, "CUSTOMER", FROM);
        handoff(41, 4, FROM.plusSeconds(1));

        var beforeAgent = dailyMetrics.rebuild(METRIC_DATE, NEXT_SEOUL_MIDNIGHT);
        assertThat(beforeAgent.counts()).isEqualTo(new ConversationMetricsCounts(2, 1, 1, 0, 1));

        var requestedCutoff = NEXT_SEOUL_MIDNIGHT.plusNanos(100);
        var storedCutoff = NEXT_SEOUL_MIDNIGHT.plus(1, ChronoUnit.MICROS);
        var afterAgent = new ConversationMetricsCounts(2, 1, 1, 0, 0);
        var source = internalMetrics.read(SEOUL_MIDNIGHT, NEXT_SEOUL_MIDNIGHT, requestedCutoff);
        assertLiveCounts(source, afterAgent, new BigDecimal("0.5000"), requestedCutoff);
        assertThat(adminMetrics.readDaily(METRIC_DATE, METRIC_DATE.plusDays(1)).days().getFirst().unconfirmedAiClosureCandidateCount())
            .isEqualTo(1L);

        var rebuilt = new ConversationDailyMetrics(METRIC_DATE, storedCutoff, afterAgent);
        assertThat(dailyMetrics.rebuild(METRIC_DATE, requestedCutoff)).isEqualTo(rebuilt);
        assertThat(dailyMetrics.rebuild(METRIC_DATE, storedCutoff)).isEqualTo(rebuilt);
        assertThat(dailyMetrics.rebuild(METRIC_DATE, NEXT_SEOUL_MIDNIGHT)).isEqualTo(rebuilt);
        assertSingleRollup();

        var nextDate = METRIC_DATE.plusDays(1);
        var nextDay = dailyMetrics.rebuild(nextDate, NEXT_SEOUL_MIDNIGHT.plusSeconds(2));
        assertThat(nextDay.counts()).isEqualTo(new ConversationMetricsCounts(1, 0, 0, 0, 0));
        var stored = adminMetrics.readDaily(METRIC_DATE, nextDate.plusDays(1)).days();
        assertThat(stored).hasSize(2).allSatisfy(day -> {
            assertThat(day.automaticResolutionRate()).isNull();
            assertThat(day.recontactRate()).isNull();
            assertThat(day.unconfirmedClosureCount()).isNull();
            assertThat(day.abandonedCount()).isNull();
        });
        assertThat(stored.getFirst().unconfirmedAiClosureCandidateCount()).isZero();
        assertThat(stored.getFirst().terminalCount()).isEqualTo(1L);
    }

    @Test
    void terminalSourceFailureLeavesThePreviousSnapshotAndSuccessfulRetryReplacesIt() {
        conversation(1, 1, "RESOLVED", null);
        conversations(2);
        message(1, 1, "CUSTOMER", FROM);
        handoff(11, 1, FROM.plusSeconds(1));
        resolve(12, 1, TO);
        message(2, 1, "CUSTOMER", TO);
        var previous = dailyMetrics.rebuild(METRIC_DATE, TO);
        assertThat(previous.counts()).isEqualTo(new ConversationMetricsCounts(1, 1, 0, 0, 0));
        var previousDay = adminMetrics.readDaily(METRIC_DATE, METRIC_DATE.plusDays(1)).days().getFirst();

        // 접수를 읽은 뒤 같은 PostgreSQL 트랜잭션의 종료 원천 조회에 실패를 주입한다.
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            jdbc.queryForObject("select 1 / 0", Integer.class);
            return invocation.callRealMethod();
        }).when(metricsReadAdapter).countTerminals(SEOUL_MIDNIGHT, NEXT_SEOUL_MIDNIGHT, AS_OF);

        assertThatExceptionOfType(DataAccessException.class).isThrownBy(() -> dailyMetrics.rebuild(METRIC_DATE, AS_OF));
        verify(metricsReadAdapter).countReceipts(SEOUL_MIDNIGHT, NEXT_SEOUL_MIDNIGHT, AS_OF);
        assertThatExceptionOfType(ConversationMetricsException.class)
            .isThrownBy(() -> internalMetrics.read(SEOUL_MIDNIGHT, NEXT_SEOUL_MIDNIGHT, AS_OF))
            .satisfies(failure -> assertThat(failure.getErrorCode()).isEqualTo(ConversationMetricsErrorCode.UNAVAILABLE));

        var stored = adminMetrics.readDaily(METRIC_DATE, METRIC_DATE.plusDays(1)).days().getFirst();
        assertThat(stored).isEqualTo(previousDay);
        assertSingleRollup();

        doCallRealMethod().when(metricsReadAdapter).countTerminals(SEOUL_MIDNIGHT, NEXT_SEOUL_MIDNIGHT, AS_OF);
        var recovered = new ConversationDailyMetrics(METRIC_DATE, AS_OF, new ConversationMetricsCounts(2, 1, 1, 0, 0));
        assertThat(dailyMetrics.rebuild(METRIC_DATE, AS_OF)).isEqualTo(recovered);
        assertThat(dailyMetrics.rebuild(METRIC_DATE, AS_OF)).isEqualTo(recovered);
        assertThat(dailyMetrics.rebuild(METRIC_DATE, TO)).isEqualTo(recovered);
        var recoveredDay = adminMetrics.readDaily(METRIC_DATE, METRIC_DATE.plusDays(1)).days().getFirst();
        assertThat(recoveredDay.asOf()).isEqualTo(AS_OF);
        assertThat(recoveredDay.receivedCount()).isEqualTo(2L);
        assertThat(recoveredDay.handoffRate()).isEqualByComparingTo("0.5000");
        assertThat(recoveredDay.terminalCount()).isEqualTo(1L);
        assertSingleRollup();
    }

    private static void assertLiveCounts(ConversationMetricsInternalResponse response, ConversationMetricsCounts counts,
                                         BigDecimal handoffRate, Instant requestedCutoff) {
        assertThat(new ConversationMetricsCounts(response.receivedCount(), response.handoffRequestedCount(),
            response.resolvedCount(), response.closedCount(), response.unconfirmedAiClosureCandidateCount())).isEqualTo(counts);
        assertThat(response.terminalCount()).isEqualTo(counts.terminalCount());
        assertThat(response.handoffRate()).isEqualTo(handoffRate);
        assertThat(response.asOf()).isEqualTo(requestedCutoff);
        assertThat(response.unconfirmedClosureCount()).isNull();
        assertThat(response.automaticResolutionRate()).isNull();
        assertThat(response.recontactRate()).isNull();
    }

    @Test
    void replaysFirstObservationAfterLedgerCleanupAndRefreshesCountsAtTheSameCutoff() {
        var date = LocalDate.of(2026, 11, 30);
        Instant boundary = Instant.parse("2026-11-30T15:00:00Z");
        Instant cutoff = boundary.plus(1, ChronoUnit.MICROS);
        var key = Map.of(date, cutoff);
        when(clock.instant()).thenReturn(CAPTURED_AT, CAPTURED_AT.plusSeconds(3));
        when(ledger.read(key)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return Optional.of(Map.of(date, List.of(ZERO_COST)));
        }).thenReturn(Optional.of(Map.of(date, List.of())));
        assertThat(dailyMetrics.rebuild(date, boundary.plusNanos(100)).aiUsageObservation())
            .isEqualTo(new Observation(CAPTURED_AT, List.of(ZERO_COST)));

        conversations(1);
        message(1, 1, "CUSTOMER", boundary.minusSeconds(1));
        var rebuilt = dailyMetrics.rebuild(date, cutoff);
        assertThat(rebuilt.counts().receivedCount()).isEqualTo(1);
        assertThat(rebuilt.aiUsageObservation()).isEqualTo(new Observation(CAPTURED_AT, List.of(ZERO_COST)));
        verify(ledger, times(2)).read(key);
        clearInvocations(ledger);

        var day = adminMetrics.readDaily(date, date.plusDays(1)).days().getFirst();
        assertThat(day.asOf()).isEqualTo(cutoff);
        assertThat(day.aiUsage().status()).isEqualTo(AiUsage.Status.OBSERVED);
        assertThat(day.aiUsage().capturedAt()).isEqualTo(CAPTURED_AT);
        var group = day.aiUsage().groups().getFirst();
        assertThat(group.settledCostMicros()).isZero();
        assertThat(group.measuredTokens().inputTokens()).isEqualTo(4);
        assertThat(group.provider()).isNull();
        assertThat(group.estimatedSettledCostMicros()).isNull();
        verifyNoInteractions(ledger);
    }

    @Test
    void retriesUncapturedCostAndReplaysEmptyObservationWithoutReusingAnOlderCutoff() {
        var current = Map.of(METRIC_DATE, TO);
        when(clock.instant()).thenReturn(CAPTURED_AT);
        when(ledger.read(current)).thenReturn(Optional.empty())
            .thenReturn(Optional.of(Map.of(METRIC_DATE, List.of())))
            .thenReturn(Optional.of(Map.of(METRIC_DATE, List.of(ZERO_COST))));
        assertThat(dailyMetrics.rebuild(METRIC_DATE, TO).aiUsageObservation()).isNull();
        assertThat(dailyMetrics.rebuild(METRIC_DATE, TO).aiUsageObservation()).isEqualTo(new Observation(CAPTURED_AT, List.of()));
        assertThat(dailyMetrics.rebuild(METRIC_DATE, TO).aiUsageObservation()).isEqualTo(new Observation(CAPTURED_AT, List.of()));
        clearInvocations(ledger);

        var empty = adminMetrics.readDaily(METRIC_DATE, METRIC_DATE.plusDays(1)).days().getFirst().aiUsage();
        assertThat(empty).isEqualTo(new AiUsage(AiUsage.Status.UNOBSERVED, List.of(), CAPTURED_AT));
        verifyNoInteractions(ledger);

        var newer = Map.of(METRIC_DATE, AS_OF);
        when(ledger.read(newer)).thenReturn(Optional.empty()).thenReturn(Optional.empty())
            .thenReturn(Optional.of(Map.of(METRIC_DATE, List.of(ZERO_COST))));
        assertThat(dailyMetrics.rebuild(METRIC_DATE, AS_OF).aiUsageObservation()).isNull();
        assertThat(dailyMetrics.rebuild(METRIC_DATE, TO).asOf()).isEqualTo(AS_OF);

        var unavailable = adminMetrics.readDaily(METRIC_DATE, METRIC_DATE.plusDays(1)).days().getFirst();
        assertThat(unavailable.asOf()).isEqualTo(AS_OF);
        assertThat(unavailable.aiUsage()).isEqualTo(new AiUsage(AiUsage.Status.UNAVAILABLE, null, null));
        assertThat(dailyMetrics.rebuild(METRIC_DATE, AS_OF).aiUsageObservation()).isEqualTo(new Observation(CAPTURED_AT, List.of(ZERO_COST)));
    }

    @Test
    void rebuildCanReplaceSameCutoffWithLateFactsAndAnOlderCutoffCannotUndoIt() {
        var empty = dailyMetrics.rebuild(METRIC_DATE, FROM);
        assertThat(empty.counts().handoffRate()).isNull();
        assertThat(dailyMetricsRepository.findById(METRIC_DATE).orElseThrow().getReceivedCount()).isZero();

        conversations(1);
        message(1, 1, "CUSTOMER", FROM.minusSeconds(1));
        handoff(11, 1, FROM);
        assertThat(dailyMetrics.rebuild(METRIC_DATE, FROM).counts()).isEqualTo(new ConversationMetricsCounts(1, 0, 0, 0, 0));

        var newer = dailyMetrics.rebuild(METRIC_DATE, FROM.plusNanos(100));
        assertThat(newer.asOf()).isEqualTo(FROM.plus(1, ChronoUnit.MICROS));
        assertThat(newer.counts()).isEqualTo(new ConversationMetricsCounts(1, 1, 0, 0, 0));
        assertThat(dailyMetrics.rebuild(METRIC_DATE, FROM.minusSeconds(2))).isEqualTo(newer);
        assertThat(dailyMetrics.rebuild(METRIC_DATE, FROM.plusNanos(100))).isEqualTo(newer);
        assertThat(dailyMetricsRepository.findById(METRIC_DATE).orElseThrow().getHandoffRequestedCount()).isEqualTo(1);
        assertSingleRollup();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentRebuildsRetryFromFreshSnapshotAndKeepNewestCutoff(boolean existingDay) throws Exception {
        if (existingDay) {
            dailyMetrics.rebuild(METRIC_DATE, FROM.minusSeconds(1));
        }
        conversations(1);
        message(1, 1, "CUSTOMER", FROM);
        handoff(11, 1, TO);

        var barrier = new CyclicBarrier(2);
        var reads = new AtomicInteger();
        doAnswer(invocation -> {
            Object counts = invocation.callRealMethod();
            // 두 DB 세션이 최초 읽기 스냅숏을 확정한 뒤 쓰도록 한다.
            if (reads.incrementAndGet() <= 2) {
                barrier.await(10, TimeUnit.SECONDS);
            }
            return counts;
        }).when(metricsReadAdapter).countReceipts(any(), any(), any());

        try (var workers = Executors.newFixedThreadPool(2)) {
            var older = workers.submit(() -> dailyMetrics.rebuild(METRIC_DATE, TO));
            var newer = workers.submit(() -> dailyMetrics.rebuild(METRIC_DATE, AS_OF));

            assertThat(newer.get(20, TimeUnit.SECONDS))
                .isEqualTo(new ConversationDailyMetrics(METRIC_DATE, AS_OF, new ConversationMetricsCounts(1, 1, 0, 0, 0)));
            assertThat(older.get(20, TimeUnit.SECONDS).asOf()).isIn(TO, AS_OF);
        }

        assertThat(reads.get()).isEqualTo(3);
        var stored = dailyMetricsRepository.findById(METRIC_DATE).orElseThrow();
        assertThat(stored.getAsOf()).isEqualTo(AS_OF);
        assertThat(stored.getHandoffRequestedCount()).isEqualTo(1);
        assertSingleRollup();
    }

    @Test
    void equalCutoffCannotOverwriteFactsThatAnotherWorkerAlreadyCommitted() throws Exception {
        var key = Map.of(METRIC_DATE, AS_OF);
        when(clock.instant()).thenReturn(CAPTURED_AT, CAPTURED_AT.plusSeconds(1));
        when(ledger.read(key)).thenReturn(Optional.of(Map.of(METRIC_DATE, List.of(ZERO_COST))))
            .thenReturn(Optional.of(Map.of(METRIC_DATE, List.of())));
        conversations(1);
        message(1, 1, "CUSTOMER", FROM);

        var firstRead = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var reads = new AtomicInteger();
        doAnswer(invocation -> {
            Object counts = invocation.callRealMethod();
            if (reads.incrementAndGet() == 1) {
                firstRead.countDown();
                assertThat(releaseFirst.await(10, TimeUnit.SECONDS)).isTrue();
            }
            return counts;
        }).when(metricsReadAdapter).countReceipts(any(), any(), any());

        try (var worker = Executors.newSingleThreadExecutor()) {
            var first = worker.submit(() -> dailyMetrics.rebuild(METRIC_DATE, AS_OF));
            ConversationDailyMetrics second;
            try {
                assertThat(firstRead.await(10, TimeUnit.SECONDS)).isTrue();
                handoff(11, 1, TO);
                second = dailyMetrics.rebuild(METRIC_DATE, AS_OF);
                assertThat(second.counts().handoffRequestedCount()).isEqualTo(1);
                assertThat(second.aiUsageObservation()).isEqualTo(new Observation(CAPTURED_AT.plusSeconds(1), List.of()));
            } finally {
                releaseFirst.countDown();
            }

            assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo(second);
        }

        assertThat(reads.get()).isEqualTo(3);
        verify(ledger, times(2)).read(key);
        assertThat(dailyMetricsRepository.findById(METRIC_DATE).orElseThrow().getHandoffRequestedCount()).isEqualTo(1);
        assertSingleRollup();
    }

    private void assertSingleRollup() {
        assertThat(jdbc.queryForObject("select count(*) from support.support_cs_daily_metrics", Long.class)).isEqualTo(1L);
    }

    private void conversations(long... ids) {
        // 현재 대화 상태를 AI_ACTIVE로 두어 집계가 이전 전이 기록을 읽는지 확인한다.
        for (long id : ids) {
            conversation(id, id, "AI_ACTIVE", id);
        }
    }

    private void conversation(long id, long memberId, String status, Long openMemberId) {
        jdbc.update("""
            insert into support.support_conversation
                (id, created_at, updated_at, channel, last_seq, locale, member_id, open_member_id, status, version)
            values (?, ?, ?, 'WEB', 0, 'KO', ?, ?, ?, 0)
            """, id, Timestamp.from(FROM), Timestamp.from(FROM), memberId, openMemberId, status);
    }

    private void message(long conversationId, long seq, String author, Instant createdAt) {
        message(conversationId, seq, author, createdAt, conversationId);
    }

    private void message(long conversationId, long seq, String author, Instant createdAt, long memberId) {
        boolean isAi = "AI".equals(author);
        long id = conversationId * 100 + seq;
        jdbc.update("""
            insert into support.support_message
                (id, conversation_id, seq, author_type, author_member_id, client_message_id,
                 source_customer_message_id, status, content, created_at, updated_at)
            values (?, ?, ?, ?, ?, ?, ?, 'COMPLETED', 'fixture', ?, ?)
            """, id, conversationId, seq, author, isAi ? null : memberId, isAi ? null : UUID.randomUUID().toString(),
            isAi ? conversationId * 100 + 1 : null, Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    private void handoff(long id, long conversationId, Instant occurredAt) {
        event(id, conversationId, "HANDOFF_REQUESTED", "AI_ACTIVE", "WAITING_AGENT", occurredAt);
    }

    private void resolve(long id, long conversationId, Instant occurredAt) {
        event(id, conversationId, "STATUS_CHANGED", "HUMAN_ACTIVE", "RESOLVED", occurredAt);
    }

    private void event(long id, long conversationId, String kind, String fromStatus, String toStatus, Instant occurredAt) {
        event(id, conversationId, kind, fromStatus, toStatus, occurredAt, "STATUS_CHANGED".equals(kind) ? "ADMIN" : "CUSTOMER");
    }

    private void event(long id, long conversationId, String kind, String fromStatus, String toStatus, Instant occurredAt, String actorType) {
        String reason = "HANDOFF_REQUESTED".equals(kind) ? "CUSTOMER_REQUEST" : null;
        Timestamp storedAt = Timestamp.from(occurredAt.plusSeconds(1));
        jdbc.update("""
            insert into support.support_conversation_event
                (id, conversation_id, kind, from_status, to_status, actor_type,
                 actor_member_id, reason, occurred_at, created_at, updated_at)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, id, conversationId, kind, fromStatus, toStatus, actorType,
            "SYSTEM".equals(actorType) || "GUEST".equals(actorType) ? null : conversationId, reason, Timestamp.from(occurredAt), storedAt, storedAt);
    }
}
