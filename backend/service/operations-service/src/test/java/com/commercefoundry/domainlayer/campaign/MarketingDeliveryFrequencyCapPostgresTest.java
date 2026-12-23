package com.commercefoundry.domainlayer.campaign;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.MarketingDeliveryRepositoryAdapter;
import com.commercefoundry.domainlayer.campaign.application.port.out.CampaignConsentQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.CartAbandonmentEligibilityQueryPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingMessageSenderPort;
import com.commercefoundry.domainlayer.campaign.application.port.out.query.CampaignConsentQueryResult;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryJobProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryProcessor;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingChannelResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.global.properties.MarketingDeliveryProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** PostgreSQL 에서 회원별 발송 빈도 제한의 집계와 선점 경합을 검증한다 (#230). */
@DataJpaTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=operations"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({QuerydslConfigurer.class, OperationsServiceFeaturesConfig.class, MarketingDeliveryRepositoryAdapter.class,
    MarketingDeliveryProcessor.class, MarketingDeliveryJobProcessor.class, MarketingDeliveryFrequencyCapPostgresTest.DispatchConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@EnabledWithDockerOrOnCi
class MarketingDeliveryFrequencyCapPostgresTest {

    private static final Instant SINCE = Instant.parse("2026-11-22T03:00:00Z");
    private static final Duration CAP_WINDOW = Duration.ofDays(7);
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final long MEMBER_ID = 9_007_199_254_740_993L;
    private static final long OTHER_MEMBER_ID = 231;
    private static final long EMPTY_MEMBER_ID = 232;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @MockitoSpyBean private MarketingDeliveryRepositoryAdapter deliveries;
    @MockitoBean private CampaignConsentQueryPort consents;
    @MockitoBean private CartAbandonmentEligibilityQueryPort carts;
    @MockitoBean private MarketingMessageSenderPort sender;
    @MockitoBean private SnowflakeIdGenerator ids;
    @Autowired private MarketingDeliveryJobProcessor handler;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void removeFixtures() {
        jdbc.update("delete from operations.marketing_delivery where member_id in (?, ?, ?)", MEMBER_ID, OTHER_MEMBER_ID, EMPTY_MEMBER_ID);
    }

    @Test
    void countsOnlyChannelAttemptsOfTheMemberFinishedAtOrAfterSince() {
        // 센다 — 경계 포함, 시나리오 무관, 미확정 포함
        insert(1, MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.STUB_ACCEPTED, SINCE);
        insert(2, MEMBER_ID, MarketingScenario.ABANDONED_CART, MarketingDeliveryStatus.TEST_ACCEPTED, SINCE.plus(1, ChronoUnit.MICROS));
        insert(3, MEMBER_ID, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.OUTCOME_UNKNOWN, SINCE.plus(3, ChronoUnit.DAYS));
        // 세지 않는다 — 기간 밖 · 거절 · 미발송 종료 · 예약 중 · 다른 회원
        insert(4, MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.STUB_ACCEPTED, SINCE.minus(1, ChronoUnit.MICROS));
        insert(5, MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.CHANNEL_REJECTED, SINCE.plusSeconds(10));
        insert(6, MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.SKIPPED_NO_CONSENT, SINCE.plusSeconds(10));
        insert(7, MEMBER_ID, MarketingScenario.ABANDONED_CART, MarketingDeliveryStatus.SKIPPED_CART_INACTIVE, SINCE.plusSeconds(10));
        insert(8, MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.SCHEDULED, null);
        insert(9, OTHER_MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.STUB_ACCEPTED, SINCE.plusSeconds(10));

        assertThat(deliveries.countChannelAttemptsSince(MEMBER_ID, SINCE)).isEqualTo(3);
        assertThat(deliveries.countChannelAttemptsSince(MEMBER_ID, SINCE.plus(1, ChronoUnit.MICROS))).isEqualTo(2);
        assertThat(deliveries.countChannelAttemptsSince(MEMBER_ID, SINCE.minus(1, ChronoUnit.MICROS))).isEqualTo(4);
        assertThat(deliveries.countChannelAttemptsSince(OTHER_MEMBER_ID, SINCE)).isEqualTo(1);
        assertThat(deliveries.countChannelAttemptsSince(EMPTY_MEMBER_ID, SINCE)).isZero();
    }

    @Test
    void snapshotHasMemberFinishedAtIndex() {
        String definition = jdbc.queryForObject(
            "select indexdef from pg_indexes where schemaname = 'operations' and indexname = 'idx_marketing_delivery_member_id_finished_at'", String.class);

        assertThat(definition).contains("marketing_delivery").contains("(member_id, finished_at)");
    }

    @Test
    void concurrentJobsForTheSameMemberShareOneAvailableAttempt() throws Exception {
        MarketingDelivery first = schedule(10, MarketingScenario.RESTOCK);
        MarketingDelivery second = schedule(11, MarketingScenario.NEW_PRODUCT);
        agreeToDelivery();

        var firstCountedInBackend = new CompletableFuture<Integer>();
        var releaseCount = new CountDownLatch(1);
        var firstSenderEntered = new CountDownLatch(1);
        var releaseSender = new CountDownLatch(1);
        var interceptFirstCount = new AtomicBoolean(true);
        doAnswer(invocation -> {
            long count = (long) invocation.callRealMethod();
            if (interceptFirstCount.getAndSet(false)) {
                assertThat(count).isZero();
                firstCountedInBackend.complete(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
                assertThat(releaseCount.await(15, SECONDS)).isTrue();
            }
            return count;
        }).when(deliveries).countChannelAttemptsSince(eq(MEMBER_ID), any());
        when(sender.send(any())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            MarketingDelivery delivery = invocation.getArgument(0);
            if (delivery.id() == first.id()) {
                firstSenderEntered.countDown();
                assertThat(releaseSender.await(15, SECONDS)).isTrue();
            }
            return MarketingChannelResult.STUB_ACCEPTED;
        });

        try (var workers = Executors.newFixedThreadPool(2)) {
            var firstJob = workers.submit(() -> handler.execute(execution(first.id())));
            try {
                int firstBackend = firstCountedInBackend.get(15, SECONDS);
                var secondJob = workers.submit(() -> jobFailure(second.id()));
                await().atMost(Duration.ofSeconds(4)).until(() -> secondJob.isDone() || blockedBy(firstBackend));
                assertThat(secondJob.isDone()).as("두 번째 예약은 첫 번째 예약이 집계한 결과를 쓰고 커밋할 때까지 기다린다").isFalse();
                releaseCount.countDown();

                assertThat(firstSenderEntered.await(15, SECONDS)).isTrue();
                // 첫 채널 응답이 아직 오지 않았어도, 락은 이미 풀렸고 다른 예약에는 선점이 보인다.
                assertJobFailure(secondJob.get(4, SECONDS), "MARKETING_DELIVERY_FREQUENCY_CAPPED", true);
                assertThat(deliveries.findById(first.id())).hasValueSatisfying(delivery ->
                    assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.OUTCOME_UNKNOWN));
                assertThat(deliveries.findById(second.id())).contains(second);
                assertThat(deliveries.countChannelAttemptsSince(MEMBER_ID, NOW.minus(CAP_WINDOW))).isEqualTo(1);
                releaseSender.countDown();
                firstJob.get(15, SECONDS);
                assertThat(deliveries.findById(first.id())).hasValueSatisfying(delivery ->
                    assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED));
                assertThat(deliveries.countChannelAttemptsSince(MEMBER_ID, NOW.minus(CAP_WINDOW))).isEqualTo(1);
                verify(sender).send(any());
            } finally {
                releaseCount.countDown();
                releaseSender.countDown();
            }
        }
    }

    @Test
    void rolledBackClaimLeavesTheReservationAndQuotaAvailableForRetry() {
        MarketingDelivery scheduled = schedule(12, MarketingScenario.RESTOCK);
        agreeToDelivery();
        var failAfterFlush = new AtomicBoolean(true);
        doAnswer(invocation -> {
            MarketingDelivery flushed = (MarketingDelivery) invocation.callRealMethod();
            if (failAfterFlush.getAndSet(false)) {
                assertThat(flushed.status()).isEqualTo(MarketingDeliveryStatus.OUTCOME_UNKNOWN);
                assertThat(flushed.version()).isEqualTo(scheduled.version() + 1);
                throw new IllegalStateException("synthetic failure after the claim was flushed");
            }
            return flushed;
        }).when(deliveries).update(argThat(delivery -> delivery.status() == MarketingDeliveryStatus.OUTCOME_UNKNOWN));
        when(sender.send(any())).thenReturn(MarketingChannelResult.STUB_ACCEPTED);
        JobExecution execution = execution(scheduled.id());

        assertThatThrownBy(() -> handler.execute(execution)).isInstanceOf(IllegalStateException.class)
            .hasMessage("synthetic failure after the claim was flushed");
        assertThat(deliveries.findById(scheduled.id())).contains(scheduled);
        assertThat(deliveries.countChannelAttemptsSince(MEMBER_ID, NOW.minus(CAP_WINDOW))).isZero();
        verifyNoInteractions(sender);

        handler.execute(execution);
        assertThat(deliveries.findById(scheduled.id())).hasValueSatisfying(delivery -> {
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED);
            assertThat(delivery.version()).isEqualTo(scheduled.version() + 2);
        });
        assertThat(deliveries.countChannelAttemptsSince(MEMBER_ID, NOW.minus(CAP_WINDOW))).isEqualTo(1);
        verify(sender).send(any());
    }

    @Test
    void rolledBackResultKeepsTheUnknownAttemptInTheQuotaAndCannotResend() {
        MarketingDelivery first = schedule(13, MarketingScenario.RESTOCK);
        MarketingDelivery second = schedule(14, MarketingScenario.NEW_PRODUCT);
        agreeToDelivery();
        when(sender.send(any())).thenReturn(MarketingChannelResult.TEST_ACCEPTED);
        jdbc.execute("""
            alter table operations.marketing_delivery add constraint ck_marketing_delivery_cap_test_result
            check (status <> 'TEST_ACCEPTED') not valid
            """);
        try {
            assertThatThrownBy(() -> handler.execute(execution(first.id()))).isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            jdbc.execute("alter table operations.marketing_delivery drop constraint ck_marketing_delivery_cap_test_result");
        }

        assertThat(deliveries.findById(first.id())).hasValueSatisfying(delivery ->
            assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.OUTCOME_UNKNOWN));
        assertJobFailure(jobFailure(first.id()), "MARKETING_CHANNEL_OUTCOME_UNKNOWN", false);
        assertJobFailure(jobFailure(second.id()), "MARKETING_DELIVERY_FREQUENCY_CAPPED", true);
        assertThat(deliveries.findById(second.id())).contains(second);
        assertThat(deliveries.countChannelAttemptsSince(MEMBER_ID, NOW.minus(CAP_WINDOW))).isEqualTo(1);
        verify(sender).send(any());
    }

    @Test
    void staleExecutionOfTheSameReservationObservesTheClaimWithoutTakingQuotaAgain() {
        MarketingDelivery scheduled = schedule(15, MarketingScenario.RESTOCK);
        agreeToDelivery();
        when(sender.send(any())).thenReturn(MarketingChannelResult.UNKNOWN);
        JobExecution stale = execution(scheduled.id());
        doAnswer(invocation -> {
            assertJobFailure(jobFailure(scheduled.id()), "MARKETING_CHANNEL_OUTCOME_UNKNOWN", false);
            return null;
        }).when(stale).checkpoint(anyInt(), anyString());

        assertThatThrownBy(() -> handler.execute(stale)).isInstanceOfSatisfying(JobExecutionException.class,
            failure -> assertJobFailure(failure, "MARKETING_CHANNEL_OUTCOME_UNKNOWN", false));
        assertThat(deliveries.findById(scheduled.id())).hasValueSatisfying(delivery ->
            assertThat(delivery.version()).isEqualTo(scheduled.version() + 1));
        verify(deliveries).countChannelAttemptsSince(eq(MEMBER_ID), any());
        verify(sender).send(any());
    }

    private void agreeToDelivery() {
        when(consents.findConsents(List.of(MEMBER_ID))).thenReturn(new CampaignConsentQueryResult(Set.of(MEMBER_ID)));
    }

    private static void assertJobFailure(JobExecutionException failure, String errorCode, boolean retryable) {
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(errorCode);
        assertThat(failure.isRetryable()).isEqualTo(retryable);
    }

    private boolean blockedBy(int backend) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists (select 1 from pg_stat_activity where wait_event = 'advisory' and ? = any(pg_blocking_pids(pid)))
            """, Boolean.class, backend));
    }

    private MarketingDelivery schedule(long id, MarketingScenario scenario) {
        return deliveries.insert(MarketingDelivery.schedule(id, scenario, MEMBER_ID, "synthetic:" + id, NOW, null));
    }

    private JobExecutionException jobFailure(long deliveryId) {
        try {
            handler.execute(execution(deliveryId));
            return null;
        } catch (JobExecutionException failure) {
            return failure;
        }
    }

    private static JobExecution execution(long deliveryId) {
        JobExecution execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(100 + deliveryId);
        when(execution.payloadJson()).thenReturn(MarketingDeliveryJobProcessor.payloadOf(deliveryId));
        return execution;
    }

    private void insert(long id, long memberId, MarketingScenario scenario, MarketingDeliveryStatus status, Instant finishedAt) {
        Instant createdAt = SINCE.minus(10, ChronoUnit.DAYS);
        jdbc.update("""
            insert into operations.marketing_delivery
                (id, created_at, updated_at, member_id, scenario, subject_key, scheduled_at, status, finished_at, version)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
            """, id, Timestamp.from(createdAt), Timestamp.from(createdAt), memberId, scenario.name(), "synthetic:" + id, Timestamp.from(createdAt),
            status.name(), finishedAt == null ? null : Timestamp.from(finishedAt));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class DispatchConfig {

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        MarketingDeliveryProperties marketingDeliveryProperties() {
            return new MarketingDeliveryProperties(true, ZoneOffset.UTC, null, null, new MarketingDeliveryProperties.FrequencyCap(1, CAP_WINDOW));
        }
    }
}
