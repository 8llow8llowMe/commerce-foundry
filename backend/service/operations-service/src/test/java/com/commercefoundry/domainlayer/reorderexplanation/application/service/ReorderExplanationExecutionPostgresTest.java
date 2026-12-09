package com.commercefoundry.domainlayer.reorderexplanation.application.service;

import static com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess.REORDER_EXPLANATION;
import static com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort.State.CURRENT;
import static com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort.State.STALE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.job.adapter.out.persistence.JobRepositoryAdapter;
import com.commercefoundry.domainlayer.job.application.mapper.JobMapperImpl;
import com.commercefoundry.domainlayer.job.application.port.out.JobDispatchPort;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobLeaseProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.support.JobFixtures;
import com.commercefoundry.domainlayer.notification.adapter.in.event.JobFinishedNotificationListener;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.NotificationRepositoryAdapter;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.NotificationRepository;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.service.NotificationRecordFacade;
import com.commercefoundry.domainlayer.notification.application.service.processor.NotificationRecordProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.ReorderExplanationExecutionRepositoryAdapter;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.ReorderExplanationInputRepositoryAdapter;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationExecutionPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationInputPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.ReorderExplanationExecutionFacade.Acquired;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.ReorderExplanationExecutionFacade.Replayed;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationInputProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationExecutionStoreProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationJobProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution.Result;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=operations",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
@Import({
    QuerydslConfigurer.class, OperationsServiceFeaturesConfig.class, JobRepositoryAdapter.class, JobMapperImpl.class,
    JobContextReadProcessor.class, JobClaimProcessor.class, JobLeaseProcessor.class, JobRunProcessor.class,
    JobFinishedNotificationListener.class, NotificationRecordFacade.class, NotificationRecordProcessor.class, NotificationRepositoryAdapter.class,
    ReorderExplanationInputRepositoryAdapter.class, ReorderExplanationExecutionRepositoryAdapter.class, ReorderExplanationInputProcessor.class,
    ReorderExplanationExecutionPostgresTest.Fixtures.class
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ReorderExplanationExecutionPostgresTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-11-29T00:01:00.123456Z");
    private static final Key KEY = new Key(40, NOW.minusSeconds(60), "v1");
    private static final long OWNER = 70;
    private static final long JOB_ID = 50;
    private static final String RESPONSE = "{\"explanation\":\"최근 판매 흐름과 재고를 함께 확인하세요.\"}";
    private static final Duration LEASE = Duration.ofSeconds(10);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private ReorderExplanationExecutionFacade state;
    @Autowired private ReorderExplanationExecutionPort executions;
    @Autowired private ReorderExplanationInputProcessor inputs;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobClaimProcessor claims;
    @Autowired private JobLeaseProcessor leases;
    @Autowired private JobRunProcessor runs;
    @Autowired private NotificationRepository notifications;
    @Autowired private AdjustableClock clock;
    @Autowired private DataSource dataSource;
    @Autowired private TransactionTemplate transaction;
    @MockitoBean private JobDispatchPort jobDispatch;
    @MockitoBean private JobResultFileProcessor jobFiles;
    @MockitoBean private NotificationPushPort notificationPush;
    @MockitoSpyBean private ReorderExplanationExecutionPort executionSpy;

    @BeforeEach
    void resetClock() {
        clock.instant.set(NOW);
    }

    @AfterEach
    void cleanup() {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("delete from operations.notification");
        jdbc.update("delete from operations.reorder_explanation_execution");
        jdbc.update("delete from operations.reorder_explanation_input");
        jdbc.update("delete from operations.job");
    }

    @Test
    void competingReservationsHaveOneCommittedToken() throws Exception {
        var barrier = new CyclicBarrier(2);
        ReorderExplanationExecutionPort adapter = AopTestUtils.getUltimateTargetObject(executionSpy);
        doAnswer(call -> {
            barrier.await(5, TimeUnit.SECONDS);
            return call.callRealMethod();
        }).when(adapter).insert(any());

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> compete(51));
            var second = executor.submit(() -> compete(52));
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
        assertThat(executions.find(KEY)).isPresent();
    }

    @Test
    void rolledBackReservationDoesNotWinAndOnlyFirstTokenCanComplete() {
        transaction.executeWithoutResult(status -> {
            executions.insert(new ReorderExplanationExecution(KEY, JOB_ID, UUID.randomUUID(), null));
            status.setRollbackOnly();
        });

        var acquired = (Acquired) state.reserve(KEY, JOB_ID);
        var result = new Result("검증된 설명.", NOW);
        assertThatThrownBy(() -> state.complete(KEY, JOB_ID, UUID.randomUUID(), result)).isInstanceOf(JobExecutionException.class);
        assertThatThrownBy(() -> state.complete(KEY, JOB_ID + 1, acquired.token(), result)).isInstanceOf(JobExecutionException.class);
        state.complete(KEY, JOB_ID, acquired.token(), result);
        assertThat(state.reserve(KEY, JOB_ID)).isEqualTo(new Replayed(result));
        assertThatThrownBy(() -> state.reserve(KEY, JOB_ID + 1)).isInstanceOf(JobExecutionException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ambiguousDeliveryOrProcessDeathBlocksLeaseRecovery(boolean simulateProcessDeath) {
        Job original = createRunning(OWNER);
        AtomicInteger calls = new AtomicInteger();
        var handler = handler(key -> CURRENT, facts -> {
            calls.incrementAndGet();
            if (simulateProcessDeath) {
                throw new AssertionError("프로세스 중단");
            }
            throw new IllegalStateException("전송 여부 불명");
        });

        assertThatThrownBy(() -> handler.execute(new Execution(original)))
            .isInstanceOf(simulateProcessDeath ? AssertionError.class : JobExecutionException.class);
        Job resumed = resume(original);
        assertThat(resumed.attempt()).isGreaterThan(original.attempt());
        assertThatThrownBy(() -> handler.execute(new Execution(resumed)))
            .isInstanceOfSatisfying(JobExecutionException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo("REORDER_EXPLANATION_SEND_UNKNOWN"));
        assertThat(calls).hasValue(1);
    }

    @Test
    void storedCandidateReplaysForCurrentGenerationAndOnlyCommittedSuccessNotifiesTheRequester() {
        Job original = createRunning(OWNER);
        AtomicInteger calls = new AtomicInteger();
        var snapshot = new AtomicReference<>(CURRENT);
        var handler = handler(key -> snapshot.get(), facts -> {
            calls.incrementAndGet();
            return RESPONSE;
        });

        var outcome = handler.execute(new Execution(original));
        Job resumed = resume(original);
        snapshot.set(STALE);
        assertThatThrownBy(() -> handler.execute(new Execution(resumed)))
            .isInstanceOfSatisfying(JobExecutionException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo("REORDER_EXPLANATION_SNAPSHOT_STALE"));
        snapshot.set(CURRENT);
        assertThat(handler.execute(new Execution(resumed))).isEqualTo(outcome);
        assertThat(runs.succeed(original.id(), original.workerId(), original.attempt(), outcome.resultJson())).isFalse();
        assertThat(notifications.count()).isZero();

        transaction.executeWithoutResult(status -> {
            assertThat(runs.succeed(resumed.id(), resumed.workerId(), resumed.attempt(), outcome.resultJson())).isTrue();
            assertThat(notifications.count()).isOne();
            verifyNoInteractions(notificationPush);
            status.setRollbackOnly();
        });
        assertThat(notifications.count()).isZero();
        verifyNoInteractions(notificationPush);

        assertThat(runs.succeed(resumed.id(), resumed.workerId(), resumed.attempt(), outcome.resultJson())).isTrue();
        assertThat(runs.succeed(resumed.id(), resumed.workerId(), resumed.attempt(), outcome.resultJson())).isFalse();
        assertThat(jobs.findById(JOB_ID)).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(job.resultJson()).isEqualTo(outcome.resultJson()).doesNotContain("Quantity", "productName", "owner", "price");
            var result = JSON.readTree(job.resultJson());
            assertThat(result.size()).isEqualTo(2);
            assertThat(result.path("explanation").stringValue()).startsWith("최근 판매 흐름과 재고를 함께 확인하세요.");
            assertThat(result.path("generatedAt").stringValue()).isEqualTo(NOW.toString());
        });
        assertThat(notifications.findAll()).singleElement().satisfies(note -> {
            assertThat(note.getRecipientMemberId()).isEqualTo(OWNER);
            assertThat(note.getKind()).isEqualTo(NotificationKind.JOB_SUCCEEDED);
            assertThat(note.getSourceType()).isEqualTo("JOB");
            assertThat(note.getSourceId()).isEqualTo(JOB_ID);
            assertThat(note.getLinkPath()).isEqualTo("/admin/jobs/" + JOB_ID);
            verify(notificationPush).push(argThat(notice -> notice.id() == note.getId()));
        });
        verifyNoMoreInteractions(notificationPush);
        assertThat(calls).hasValue(1);
    }

    @Test
    void persistedForeignRequesterNeverGetsReservationOrProviderCall() {
        Job foreign = createRunning(OWNER + 1);
        var handler = handler(key -> CURRENT, facts -> {
            throw new AssertionError("다른 운영자의 입력을 전송하면 안 됩니다.");
        });

        assertThatThrownBy(() -> handler.execute(new Execution(foreign)))
            .isInstanceOfSatisfying(JobExecutionException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo("REORDER_EXPLANATION_INPUT_INVALID"));
        assertThat(executions.find(KEY)).isEmpty();
    }

    private boolean compete(long jobId) {
        try {
            return state.reserve(KEY, jobId) instanceof Acquired;
        } catch (JobExecutionException blocked) {
            assertThat(blocked.getErrorCode()).isEqualTo("REORDER_EXPLANATION_SEND_UNKNOWN");
            return false;
        }
    }

    private Job createRunning(long actor) {
        var input = inputs.capture(new PrepareReorderExplanationInputCommand(KEY, OWNER,
            new Facts("상품", 28, 20, 4, 3, 1, 2, null, null, List.of())));
        String payload = JSON.writeValueAsString(Map.of(
            "skuId", KEY.skuId(), "calculatedAt", KEY.calculatedAt().toString(), "recipeVersion", KEY.recipeVersion(), "inputHash", input.inputHash()));
        transaction.executeWithoutResult(status -> {
            inputs.insert(input);
            jobs.insert(Job.register(JOB_ID, REORDER_EXPLANATION, payload, null, actor, 0, NOW, 2));
        });
        return claims.claim(JOB_ID, 0, REORDER_EXPLANATION, "first", LEASE).job();
    }

    private Job resume(Job original) {
        clock.instant.set(original.leaseExpiresAt().plusSeconds(1));
        assertThat(leases.expire(original.id())).isTrue();
        return claims.claim(original.id(), original.attempt(), REORDER_EXPLANATION, "resumed", LEASE).job();
    }

    private ReorderExplanationJobProcessor handler(ReorderExplanationSnapshotPort snapshots, ReorderExplanationProviderPort provider) {
        return new ReorderExplanationJobProcessor(state, snapshots, provider, clock);
    }

    private record Execution(Job job) implements JobExecution {
        @Override public long jobId() { return job.id(); }
        @Override public String type() { return job.type(); }
        @Override public String workerId() { return job.workerId(); }
        @Override public int attempt() { return job.attempt(); }
        @Override public String payloadJson() { return job.payloadJson(); }
        @Override public Instant startedAt() { return job.startedAt(); }
        @Override public void checkpoint(int percent, String message) { }
        @Override public boolean isCancelRequested() { return false; }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {

        @Bean
        AdjustableClock clock() {
            return new AdjustableClock();
        }

        @Bean
        JobProperties jobProperties() {
            return JobFixtures.properties();
        }

        @Bean
        SnowflakeIdGenerator notificationIds() {
            return new SnowflakeIdGenerator(1, 1);
        }

        @Bean
        ReorderExplanationExecutionFacade state(JobContextReadProcessor jobs, ReorderExplanationInputPort inputs,
                                                ReorderExplanationExecutionPort executions, Clock clock,
                                                PlatformTransactionManager transactions) {
            return new ReorderExplanationExecutionFacade(jobs, new ReorderExplanationExecutionStoreProcessor(inputs, executions), clock, transactions);
        }
    }

    static class AdjustableClock extends Clock {

        final AtomicReference<Instant> instant = new AtomicReference<>(NOW);

        @Override public Instant instant() { return instant.get(); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
    }
}
