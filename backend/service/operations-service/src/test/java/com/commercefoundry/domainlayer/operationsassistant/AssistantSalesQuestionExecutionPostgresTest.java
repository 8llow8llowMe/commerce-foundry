package com.commercefoundry.domainlayer.operationsassistant;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.DENIED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.GRANTED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.UNAVAILABLE;
import static com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.JOB_TYPE;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.DAILY;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.OperationsAdminAuditProcessor;
import com.commercefoundry.domainlayer.job.adapter.out.event.JobDispatchEventAdapter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.JobRepositoryAdapter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.entity.JobEntity;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.JobRepository;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.info.JobDispatchResult;
import com.commercefoundry.domainlayer.job.application.mapper.JobMapperImpl;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.JobWorkerFacade;
import com.commercefoundry.domainlayer.job.application.service.processor.JobClaimProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobConcurrentRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultUploadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobFinishedEvent;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantSalesQuestionAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.SourceJobStatus;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesSubmissionView;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.Question;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionSourceFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesQuestionJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesSnapshotProcessor;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.SalesReportRepositoryAdapter;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesReportEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesReportRepository;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.global.messaging.JpaOutboxStore;
import com.commercefoundry.global.messaging.OutboxEntity;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.global.properties.OperationsAssistantProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.global.support.JobWorkerIdentity;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.publish.EventPublisher;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@DataJpaTest
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@EntityScan(basePackageClasses = {JobEntity.class, SalesReportEntity.class, OutboxEntity.class})
@EnableJpaRepositories(basePackageClasses = {JobRepository.class, SalesReportRepository.class, OutboxRepository.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=operations",
    "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '500ms'",
    "operations.jobs.retry.max-attempts=3"
})
@Import({
    OperationsServiceFeaturesConfig.class, JobRepositoryAdapter.class, JobMapperImpl.class, JobContextReadProcessor.class,
    JobHandlerProcessor.class, JobRegistrationProcessor.class, JobConcurrentRegistrationProcessor.class, JobClaimProcessor.class, JobRunProcessor.class,
    JobDispatchEventAdapter.class, JpaOutboxStore.class,
    SalesReportRepositoryAdapter.class, SalesReportStoreProcessor.class, AssistantSalesSnapshotProcessor.class,
    AssistantSalesQuestionFacade.class, AssistantSalesQuestionSourceFacade.class, AssistantSalesQuestionAdminPresenter.class, AssistantSalesQuestionExecutionPostgresTest.Fixtures.class
})
@RecordApplicationEvents
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AssistantSalesQuestionExecutionPostgresTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final Instant NOW = Instant.parse("2026-12-01T01:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);
    private static final long QUESTION = 501L;
    private static final long SOURCE = 502L;
    private static final long REPORT = 503L;
    private static final int SYNTHETIC_ATTEMPT_LIMIT = 2;
    private static final String CLAIMING_WORKER = "synthetic-lease-worker";
    private static final UUID KEY = new UUID(0L, QUESTION);
    private static final MemberPrincipal OWNER = new MemberPrincipal(71L, MemberRole.MANAGER, "synthetic-owner", NOW);
    private static final MemberPrincipal OTHER = new MemberPrincipal(99L, MemberRole.OWNER, "synthetic-other", NOW);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private AssistantSalesQuestionFacade assistant;
    @Autowired private AssistantSalesQuestionJobProcessor handler;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobRegistrationProcessor registration;
    @Autowired private JobClaimProcessor claims;
    @Autowired private JobRunProcessor runs;
    @Autowired private JobHandlerProcessor handlers;
    @Autowired private JobProperties properties;
    @MockitoSpyBean private SalesReportStoreProcessor reports;
    @Autowired private TransactionTemplate transactions;
    @Autowired private ApplicationEvents events;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OutboxRepository outbox;
    @Autowired private DataSource dataSource;
    @MockitoBean private Clock clock;
    @MockitoBean private SnowflakeIdGenerator ids;
    @MockitoSpyBean private JobDispatchEventAdapter dispatch;
    @MockitoBean private AssistantSalesQuestionExecutionAccessPort executionAccess;
    @MockitoBean private JobResultFileProcessor files;
    @MockitoBean private JobResultUploadProcessor uploads;

    private JobWorkerFacade worker;

    @BeforeEach
    void configureWorker() {
        var idsInOrder = new AtomicLong(QUESTION - 1);
        when(ids.generateId()).thenAnswer(invocation -> idsInOrder.incrementAndGet());
        when(clock.instant()).thenReturn(NOW);
        when(clock.withZone(ZONE)).thenReturn(Clock.fixed(NOW, ZONE));
        when(executionAccess.checkReportRead(OWNER.memberId())).thenReturn(GRANTED);
        worker = new JobWorkerFacade(claims, runs, handlers, properties, new SyncTaskExecutor(), mock(TaskScheduler.class),
            clock, new JobWorkerIdentity("synthetic-assistant-worker"), files, uploads);
    }

    @AfterEach
    void deleteFixtures() {
        jdbc.update("delete from operations.outbox");
        jdbc.update("delete from operations.sales_report where id = ?", REPORT);
        jdbc.update("delete from operations.job");
    }

    @Test
    void concurrentSubmissionsCommitOneJobAndOneRunSignalThenReplayTheWinner() throws Exception {
        var prepared = prepared();
        var winnerPid = new CompletableFuture<Integer>();
        var contenderPid = new CompletableFuture<Integer>();
        var commit = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var winner = executor.submit(() -> transactions.execute(status -> {
                var accepted = assistant.submitPrepared(OWNER, prepared);
                outbox.flush();
                winnerPid.complete(backendPid());
                awaitCommit(commit);
                return accepted;
            }));
            try {
                int owner = winnerPid.get(10, TimeUnit.SECONDS);
                assertThat(jobs.findById(QUESTION)).isEmpty();
                assertThat(runSignals()).isEmpty();

                var contender = executor.submit(() -> transactions.execute(status -> {
                    jdbc.execute("set local lock_timeout = '15s'");
                    contenderPid.complete(backendPid());
                    return assistant.submitPrepared(OWNER, prepared);
                }));
                int waiting = contenderPid.get(10, TimeUnit.SECONDS);
                assertThat(waiting).isNotEqualTo(owner);
                // 커밋하기 전에 유니크 키 INSERT가 승자의 트랜잭션을 기다리는지 DB에서 확인한다.
                await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.queryForObject(
                    "select ? = any(pg_blocking_pids(?))", Boolean.class, owner, waiting));
                commit.countDown();

                assertThat(winner.get(10, TimeUnit.SECONDS))
                    .isEqualTo(new AssistantSalesSubmissionView(AssistantSalesSubmissionView.Status.ACCEPTED, QUESTION));
                assertThatThrownBy(() -> contender.get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(JobException.class)
                    .cause().isInstanceOfSatisfying(JobException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(JobErrorCode.JOB_DEDUP_CONFLICT));
            } finally {
                commit.countDown();
            }
        }

        assertThat(assistant.submitPrepared(OWNER, prepared))
            .isEqualTo(new AssistantSalesSubmissionView(AssistantSalesSubmissionView.Status.SAME_ACTIVE_REQUEST, QUESTION));
        var different = assistant.prepare(OWNER, new Question(DAILY, DAY, KRW, SOURCE + 1, KEY));
        assertThat(assistant.submitPrepared(OWNER, different))
            .isEqualTo(new AssistantSalesSubmissionView(AssistantSalesSubmissionView.Status.REQUEST_CONFLICT, null));
        assertThat(jdbc.queryForList("select id from operations.job", Long.class)).containsExactly(QUESTION);
        assertThat(runSignals()).containsExactly(new RunSignal(Long.toString(QUESTION), Long.toString(QUESTION), JOB_TYPE, 0, false));
        assertThat(jdbc.queryForObject("select count(*) from operations.outbox", Long.class)).isOne();
    }

    @Test
    void rolledBackSubmissionRemovesTheJobAndItsOutboxSignal() {
        transactions.executeWithoutResult(status -> {
            assertThat(assistant.submitPrepared(OWNER, prepared()).activeJobId()).isEqualTo(QUESTION);
            assertThat(jobs.findById(QUESTION)).isPresent();
            outbox.flush();
            assertThat(runSignals()).containsExactly(new RunSignal(Long.toString(QUESTION), Long.toString(QUESTION), JOB_TYPE, 0, false));
            status.setRollbackOnly();
        });

        assertThat(jobs.findById(QUESTION)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from operations.outbox", Long.class)).isZero();
    }

    @Test
    void registersAndExecutesOnceAgainstTheExistingSource() {
        Job source = readySource();
        var prepared = prepared();
        var revoked = new MemberPrincipal(OWNER.memberId(), MemberRole.STAFF, "synthetic-demoted", NOW);
        var different = assistant.prepare(OWNER, new Question(DAILY, DAY, KRW, SOURCE + 1, KEY));

        assertThat(assistant.reviewSubmission(OWNER, prepared).status())
            .isEqualTo(AssistantSalesSubmissionView.Status.AWAITING_REGISTRATION_POLICY);
        assertThatThrownBy(() -> assistant.submitPrepared(OTHER, prepared)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> assistant.submitPrepared(revoked, prepared)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(dispatch);
        assertThat(assistant.submitPrepared(OWNER, prepared))
            .isEqualTo(new AssistantSalesSubmissionView(AssistantSalesSubmissionView.Status.ACCEPTED, QUESTION));
        assertThat(jobs.findById(QUESTION).orElseThrow().status()).isEqualTo(JobStatus.QUEUED);
        assertThat(assistant.submitPrepared(OWNER, prepared))
            .isEqualTo(new AssistantSalesSubmissionView(AssistantSalesSubmissionView.Status.SAME_ACTIVE_REQUEST, QUESTION));
        assertThat(assistant.submitPrepared(OWNER, different))
            .isEqualTo(new AssistantSalesSubmissionView(AssistantSalesSubmissionView.Status.REQUEST_CONFLICT, null));
        assertThat(jobs.findById(QUESTION).orElseThrow().payloadJson()).isEqualTo(assistant.toJobRequest(OWNER, prepared).payloadJson());

        assertThat(worker.dispatch(QUESTION, 0, JOB_TYPE)).isEqualTo(JobDispatchResult.STARTED);
        assertThat(worker.dispatch(QUESTION, 0, JOB_TYPE)).isEqualTo(JobDispatchResult.SKIPPED);

        Job finished = jobs.findById(QUESTION).orElseThrow();
        assertThat(finished.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(finished.attempt()).isOne();
        assertThat(finished.resultJson()).isNull();
        var result = assistant.readResult(OWNER, QUESTION).orElseThrow();
        assertThat(result.source().evidence().status()).isEqualTo(AssistantSalesQuestionEvidence.Status.AVAILABLE);
        assertThat(result.source().evidence().periodNetSales()).isZero();
        assertThat(assistant.readResult(OTHER, QUESTION)).isEmpty();
        assertThatThrownBy(() -> assistant.readResult(revoked, QUESTION)).isInstanceOf(AccessDeniedException.class);
        verify(executionAccess).checkReportRead(OWNER.memberId());
        assertThat(jobs.findById(SOURCE)).contains(source);
        assertThat(jdbc.queryForObject("select count(*) from operations.sales_report", Long.class)).isEqualTo(1L);
        assertThat(events.stream(JobFinishedEvent.class)).containsExactly(JobFinishedEvent.of(finished));
        verify(dispatch).dispatch(any(Job.class));
        verifyNoInteractions(files, uploads);
    }

    @Test
    void rejectsInvalidStoredInputWithoutProducingEvidence() {
        var request = assistant.toJobRequest(OWNER, prepared());
        register(new JobRequest(JOB_TYPE, request.payloadJson().replace("NET_SALES", "synthetic-unsupported-metric"),
            request.dedupKey(), request.requestedByMemberId(), 0, null));

        assertThat(worker.dispatch(QUESTION, 0, JOB_TYPE)).isEqualTo(JobDispatchResult.STARTED);
        assertThat(jobs.findById(QUESTION)).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.FAILED);
            assertThat(job.errorCode()).isEqualTo("ASSISTANT_SALES_PAYLOAD_INVALID");
            assertThat(job.errorMessage()).isNull();
        });
        assertThat(assistant.readResult(OWNER, QUESTION).orElseThrow().source()).isNull();
        verify(dispatch).dispatch(any(Job.class));
        verifyNoInteractions(files, uploads);
    }

    @Test
    void rejectsWrongKindSourceWithoutCreatingAReplacement() {
        transactions.executeWithoutResult(status -> jobs.insert(Job.register(SOURCE, "SYNTHETIC_OTHER", "{}", null, null, 0, NOW, 1)));
        register(assistant.toJobRequest(OWNER, prepared()));

        assertThat(worker.dispatch(QUESTION, 0, JOB_TYPE)).isEqualTo(JobDispatchResult.STARTED);
        assertThat(jobs.findById(QUESTION)).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.FAILED);
            assertThat(job.errorCode()).isEqualTo("ASSISTANT_SALES_SOURCE_UNAVAILABLE");
        });
        assertThat(jdbc.queryForObject("select count(*) from operations.job", Long.class)).isEqualTo(2L);
        assertThat(jdbc.queryForObject("select count(*) from operations.sales_report", Long.class)).isZero();
        verify(dispatch).dispatch(any(Job.class));
    }

    @Test
    void refusesAnOldAttemptOrAnAttemptAlreadyStoppedInStorage() {
        var request = assistant.toJobRequest(OWNER, prepared());
        register(request);
        var claimed = claims.claim(QUESTION, 0, JOB_TYPE, CLAIMING_WORKER, Duration.ofMinutes(1));
        assertThat(claimed.job().attempt()).isOne();

        assertThatThrownBy(() -> handler.execute(execution(request, 0))).isInstanceOfSatisfying(JobExecutionException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo("ASSISTANT_SALES_EXECUTION_INVALID"));
        var current = execution(request, 1);
        transactions.executeWithoutResult(status -> jobs.update(jobs.findById(QUESTION).orElseThrow().requestCancel(OWNER.memberId(), NOW)));
        assertThatThrownBy(() -> handler.execute(current)).isInstanceOfSatisfying(JobCancelledException.class,
            exception -> assertThat(exception.getReason()).isEqualTo(JobCancelledException.Reason.CANCEL_REQUESTED));
        when(clock.instant()).thenReturn(claimed.job().leaseExpiresAt().plusSeconds(1));
        assertThatThrownBy(() -> handler.execute(current)).isInstanceOfSatisfying(JobCancelledException.class,
            exception -> assertThat(exception.getReason()).isEqualTo(JobCancelledException.Reason.LEASE_LOST));
        assertThat(events.stream(JobFinishedEvent.class)).isEmpty();
        verifyNoInteractions(executionAccess);
    }

    @Test
    void refusesToReadTheSourceAfterCancellationDuringPermissionLookup() {
        var request = assistant.toJobRequest(OWNER, prepared());
        register(request);
        assertThat(claims.claim(QUESTION, 0, JOB_TYPE, CLAIMING_WORKER, Duration.ofMinutes(1)).job()).isNotNull();
        when(executionAccess.checkReportRead(OWNER.memberId())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            transactions.executeWithoutResult(status -> jobs.update(jobs.findById(QUESTION).orElseThrow().requestCancel(OWNER.memberId(), NOW)));
            return GRANTED;
        });

        assertThatThrownBy(() -> handler.execute(execution(request, 1))).isInstanceOfSatisfying(JobCancelledException.class,
            exception -> assertThat(exception.getReason()).isEqualTo(JobCancelledException.Reason.CANCEL_REQUESTED));
        verify(reports, never()).findForJobResult(anyLong(), anyString());
    }

    @Test
    void deniesRevokedPermissionOnTheFirstAttemptWithoutRetryOrSourceRead() {
        readySource();
        register(assistant.toJobRequest(OWNER, prepared()));
        when(executionAccess.checkReportRead(OWNER.memberId())).thenReturn(DENIED);

        assertThat(worker.dispatch(QUESTION, 0, JOB_TYPE)).isEqualTo(JobDispatchResult.STARTED);
        var denied = jobs.findById(QUESTION).orElseThrow();
        assertThat(denied.status()).isEqualTo(JobStatus.FAILED);
        assertThat(denied.attempt()).isOne();
        assertThat(denied.maxAttempts()).isEqualTo(SYNTHETIC_ATTEMPT_LIMIT);
        assertThat(denied.errorCode()).isEqualTo("ASSISTANT_SALES_ACCESS_DENIED");
        assertThat(events.stream(JobFinishedEvent.class)).containsExactly(JobFinishedEvent.of(denied));
        verify(executionAccess).checkReportRead(OWNER.memberId());
        verify(reports, never()).findForJobResult(anyLong(), anyString());
        verify(dispatch).dispatch(any(Job.class));
        assertThat(runSignals()).containsExactly(new RunSignal(Long.toString(QUESTION), Long.toString(QUESTION), JOB_TYPE, 0, false));
        verifyNoInteractions(files, uploads);
    }

    @Test
    void discardsPermissionResultIfAnotherWorkerReclaimsTheSameAttemptNumber() {
        var request = assistant.toJobRequest(OWNER, prepared());
        register(request);
        var original = claims.claim(QUESTION, 0, JOB_TYPE, CLAIMING_WORKER, Duration.ofMinutes(1)).job();
        when(executionAccess.checkReportRead(OWNER.memberId())).thenAnswer(invocation -> {
            assertThat(runs.release(QUESTION, original.workerId(), original.attempt())).isTrue();
            var reclaimed = claims.claim(QUESTION, 0, JOB_TYPE, "synthetic-replacement-worker", Duration.ofMinutes(1)).job();
            assertThat(reclaimed.attempt()).isEqualTo(original.attempt());
            return DENIED;
        });

        assertThatThrownBy(() -> handler.execute(execution(request, original.attempt()))).isInstanceOfSatisfying(JobCancelledException.class,
            exception -> assertThat(exception.getReason()).isEqualTo(JobCancelledException.Reason.LEASE_LOST));
        assertThat(jobs.findById(QUESTION).orElseThrow().workerId()).isEqualTo("synthetic-replacement-worker");
        verify(reports, never()).findForJobResult(anyLong(), anyString());
        assertThat(events.stream(JobFinishedEvent.class)).isEmpty();
    }

    @Test
    void discardsPermissionFailureIfTheLeaseExpiresDuringLookup() {
        var request = assistant.toJobRequest(OWNER, prepared());
        register(request);
        var claimed = claims.claim(QUESTION, 0, JOB_TYPE, CLAIMING_WORKER, Duration.ofMinutes(1)).job();
        when(executionAccess.checkReportRead(OWNER.memberId())).thenAnswer(invocation -> {
            when(clock.instant()).thenReturn(claimed.leaseExpiresAt());
            return UNAVAILABLE;
        });

        assertThatThrownBy(() -> handler.execute(execution(request, claimed.attempt()))).isInstanceOfSatisfying(JobCancelledException.class,
            exception -> assertThat(exception.getReason()).isEqualTo(JobCancelledException.Reason.LEASE_LOST));
        verify(reports, never()).findForJobResult(anyLong(), anyString());
        assertThat(events.stream(JobFinishedEvent.class)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retriesUnavailablePermissionLookupAndStopsIfPermissionWasRevoked(boolean lookupThrows) {
        var source = readySource();
        register(assistant.toJobRequest(OWNER, prepared()));
        var accessCheck = when(executionAccess.checkReportRead(OWNER.memberId()));
        if (lookupThrows) {
            accessCheck.thenThrow(new IllegalStateException("synthetic-permission-origin-error")).thenReturn(DENIED);
        } else {
            accessCheck.thenReturn(UNAVAILABLE, DENIED);
        }

        assertThat(worker.dispatch(QUESTION, 0, JOB_TYPE)).isEqualTo(JobDispatchResult.STARTED);
        var retry = jobs.findById(QUESTION).orElseThrow();
        assertThat(retry.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(retry.errorCode()).isEqualTo("ASSISTANT_SALES_ACCESS_UNAVAILABLE");
        assertThat(retry.errorMessage()).isNull();
        assertThat(events.stream(JobFinishedEvent.class)).isEmpty();

        when(clock.instant()).thenReturn(retry.scheduledAt());
        assertThat(worker.dispatch(QUESTION, 0, JOB_TYPE)).isEqualTo(JobDispatchResult.SKIPPED);
        assertThat(worker.dispatch(QUESTION, 1, JOB_TYPE)).isEqualTo(JobDispatchResult.STARTED);
        var denied = jobs.findById(QUESTION).orElseThrow();
        assertThat(denied.status()).isEqualTo(JobStatus.FAILED);
        assertThat(denied.attempt()).isEqualTo(2);
        assertThat(denied.errorCode()).isEqualTo("ASSISTANT_SALES_ACCESS_DENIED");
        assertThat(denied.errorMessage()).isNull();
        assertThat(denied.resultJson()).isNull();
        assertThat(assistant.get(OWNER, Long.toString(QUESTION)).source()).isNull();
        assertThat(jobs.findById(SOURCE)).contains(source);
        assertThat(events.stream(JobFinishedEvent.class)).containsExactly(JobFinishedEvent.of(denied));
        verify(executionAccess, times(2)).checkReportRead(OWNER.memberId());
        verify(reports, never()).findForJobResult(anyLong(), anyString());
        verify(dispatch, times(2)).dispatch(any(Job.class));
        assertThat(runSignals()).containsExactly(
            new RunSignal(Long.toString(QUESTION), Long.toString(QUESTION), JOB_TYPE, 0, false),
            new RunSignal(Long.toString(QUESTION), Long.toString(QUESTION), JOB_TYPE, 1, false));
        verifyNoInteractions(files, uploads);
    }

    @Test
    void finishesTheQuestionObservationWhileTheSourceIsStillPending() {
        transactions.executeWithoutResult(status -> jobs.insert(Job.register(SOURCE, "SALES_REPORT", "{}", null, null, 0, NOW, 1)));
        register(assistant.toJobRequest(OWNER, prepared()));

        assertThat(worker.dispatch(QUESTION, 0, JOB_TYPE)).isEqualTo(JobDispatchResult.STARTED);
        assertThat(jobs.findById(QUESTION).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
        var source = assistant.readResult(OWNER, QUESTION).orElseThrow().source();
        assertThat(source.sourceJobStatus()).isEqualTo(SourceJobStatus.QUEUED);
        assertThat(source.evidence()).isNull();
        verify(dispatch).dispatch(any(Job.class));
    }

    @Test
    void retriesAfterARealPostgresReadFailure() throws Exception {
        readySource();
        register(assistant.toJobRequest(OWNER, prepared()));

        try (var lock = dataSource.getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.createStatement()) {
                statement.execute("lock table operations.sales_report in access exclusive mode");
                assertThat(worker.dispatch(QUESTION, 0, JOB_TYPE)).isEqualTo(JobDispatchResult.STARTED);
            } finally {
                lock.rollback();
            }
        }
        Job retry = jobs.findById(QUESTION).orElseThrow();
        assertThat(retry.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(retry.attempt()).isOne();
        assertThat(retry.errorCode()).isEqualTo(Job.HANDLER_ERROR);
        assertThat(retry.resultJson()).isNull();
        assertThat(events.stream(JobFinishedEvent.class)).isEmpty();

        when(clock.instant()).thenReturn(retry.scheduledAt());
        assertThat(worker.dispatch(QUESTION, 0, JOB_TYPE)).isEqualTo(JobDispatchResult.SKIPPED);
        assertThat(worker.dispatch(QUESTION, 1, JOB_TYPE)).isEqualTo(JobDispatchResult.STARTED);
        verify(executionAccess, times(2)).checkReportRead(OWNER.memberId());
        assertThat(jobs.findById(QUESTION)).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(job.attempt()).isEqualTo(2);
        });
        assertThat(events.stream(JobFinishedEvent.class)).hasSize(1);
        verify(dispatch, times(2)).dispatch(any(Job.class));
    }

    @Test
    void stopsAtTheSyntheticHandlersAttemptLimitWhenTheReportStoreReadKeepsFailing() throws Exception {
        Job source = readySource();
        Job accepted = register(assistant.toJobRequest(OWNER, prepared()));
        assertThat(properties.retry().maxAttempts()).isEqualTo(3);
        assertThat(accepted.maxAttempts()).isEqualTo(SYNTHETIC_ATTEMPT_LIMIT);

        try (var lock = dataSource.getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.createStatement()) {
                statement.execute("lock table operations.sales_report in access exclusive mode");
                assertThat(worker.dispatch(QUESTION, 0, JOB_TYPE)).isEqualTo(JobDispatchResult.STARTED);
                Job retry = jobs.findById(QUESTION).orElseThrow();
                assertThat(retry.status()).isEqualTo(JobStatus.QUEUED);
                assertThat(retry.errorCode()).isEqualTo(Job.HANDLER_ERROR);
                assertThat(events.stream(JobFinishedEvent.class)).isEmpty();

                when(clock.instant()).thenReturn(retry.scheduledAt());
                assertThat(worker.dispatch(QUESTION, 1, JOB_TYPE)).isEqualTo(JobDispatchResult.STARTED);
            } finally {
                lock.rollback();
            }
        }
        Job exhausted = jobs.findById(QUESTION).orElseThrow();
        assertThat(exhausted.status()).isEqualTo(JobStatus.FAILED);
        assertThat(exhausted.attempt()).isEqualTo(SYNTHETIC_ATTEMPT_LIMIT);
        assertThat(exhausted.errorCode()).isEqualTo(Job.HANDLER_ERROR);
        assertThat(worker.dispatch(QUESTION, exhausted.attempt(), JOB_TYPE)).isEqualTo(JobDispatchResult.SKIPPED);
        assertThat(jobs.findById(QUESTION)).contains(exhausted);
        assertThat(jobs.findById(SOURCE)).contains(source);
        assertThat(assistant.get(OWNER, Long.toString(QUESTION)).source()).isNull();
        assertThat(events.stream(JobFinishedEvent.class)).containsExactly(JobFinishedEvent.of(exhausted));
        var signals = ArgumentCaptor.forClass(Job.class);
        verify(dispatch, times(2)).dispatch(signals.capture());
        assertThat(signals.getAllValues()).extracting(Job::id, Job::attempt).containsExactly(tuple(QUESTION, 0), tuple(QUESTION, 1));
        verifyNoInteractions(files, uploads);
    }

    private int backendPid() {
        return jdbc.queryForObject("select pg_backend_pid()", Integer.class);
    }

    private static void awaitCommit(CountDownLatch commit) {
        try {
            assertThat(commit.await(20, TimeUnit.SECONDS)).as("release the winning transaction").isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while holding the winning transaction", exception);
        }
    }

    private List<RunSignal> runSignals() {
        return jdbc.query("""
            select aggregate_id, payload::jsonb #>> '{payload,jobId}', payload::jsonb #>> '{payload,type}',
              cast(payload::jsonb #>> '{payload,attempt}' as integer), published_at is not null
            from operations.outbox
            where aggregate_type = ? and event_type = ?
            order by id
            """, (row, index) -> new RunSignal(row.getString(1), row.getString(2), row.getString(3), row.getObject(4, Integer.class), row.getBoolean(5)),
            JobRunMessage.AGGREGATE_TYPE, JobRunMessage.EVENT_TYPE);
    }

    private record RunSignal(String aggregateId, String jobId, String jobType, Integer attempt, boolean published) {
    }

    private AssistantSalesQuestionFacade.Prepared prepared() {
        return assistant.prepare(OWNER, new Question(DAILY, DAY, KRW, SOURCE, KEY));
    }

    private static JobExecution execution(JobRequest request, int attempt) {
        var execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(QUESTION);
        when(execution.type()).thenReturn(request.type());
        when(execution.workerId()).thenReturn(CLAIMING_WORKER);
        when(execution.payloadJson()).thenReturn(request.payloadJson());
        when(execution.attempt()).thenReturn(attempt);
        return execution;
    }

    private Job register(JobRequest request) {
        var result = registration.register(request);
        assertThat(result.created()).isTrue();
        return result.job();
    }

    private Job readySource() {
        return transactions.execute(status -> {
            reports.save(new SalesReport(REPORT, SalesReportPeriod.containing(DAILY, DAY), SalesReport.Source.REQUESTED, SOURCE, "v2", """
                {"periodType":"DAILY","startDate":"2026-11-30","endDate":"2026-11-30","zone":"Asia/Seoul","currencies":[
                  {"currency":"KRW","totals":{"netAmount":0},"dailyNetSales":[{"date":"2026-11-30","netAmount":0}]}]}
                """, NOW), false);
            return jobs.insert(Job.register(SOURCE, "SALES_REPORT", "{}", null, OTHER.memberId(), 0, NOW, 1)
                .claim("synthetic-source-worker", NOW, Duration.ofMinutes(1)).succeed("{\"reportId\":\"503\"}", NOW));
        });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(JobProperties.class)
    static class Fixtures {

        @Bean
        SalesReportProperties salesReportProperties() {
            return new SalesReportProperties(false, ZONE, null, false);
        }

        @Bean
        OperationsAssistantProperties operationsAssistantProperties() {
            return new OperationsAssistantProperties(false);
        }

        @Bean
        OperationsAdminAuditProcessor operationsAdminAuditProcessor() {
            return new OperationsAdminAuditProcessor();
        }

        @Bean
        JsonMapper assistantJson() {
            return JsonMapper.builder().build();
        }

        @Bean
        EventPublisher eventPublisher(JpaOutboxStore store, Clock clock) {
            return new EventPublisher(() -> store, new EventEnvelopeCodec(65_536), "operations-service", clock);
        }

        @Bean
        AssistantSalesQuestionJobProcessor assistantHandlerForSyntheticExecution(
            AssistantSalesQuestionSourceFacade sources, AssistantSalesQuestionExecutionAccessPort access
        ) {
            return new AssistantSalesQuestionJobProcessor(sources, access, new JobHandlerOptions(null, SYNTHETIC_ATTEMPT_LIMIT, null, null));
        }
    }
}
