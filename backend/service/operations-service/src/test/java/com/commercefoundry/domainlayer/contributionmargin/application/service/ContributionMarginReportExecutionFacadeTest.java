package com.commercefoundry.domainlayer.contributionmargin.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortEvidence;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportAttempt;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportJob;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginCohortEvidenceRepositoryPort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginCohortEvidenceProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginCohortObservationProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportJobProcessor;
import com.commercefoundry.domainlayer.contributionmargin.support.ContributionMarginCohortFixtures;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException.Reason;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.support.InMemoryJobRepositoryPort;
import com.commercefoundry.domainlayer.job.support.JobFixtures;
import com.commercefoundry.domainlayer.job.support.RecordingJobDispatchPort;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 실제 작업 Processor와 증거 Processor를 메모리 저장소에 연결해 고정 순서와 실패 처리를 검증한다. */
class ContributionMarginReportExecutionFacadeTest {

    private static final long JOB_ID = 36_210L;
    private static final String WORKER = "synthetic-worker";
    private static final String PAYLOAD = "{\"version\":1}";
    private static final Instant NOW = Instant.parse("2026-06-01T01:00:00Z");
    private static final Query QUERY = new Query(Instant.parse("2026-05-01T00:00:00Z"), Instant.parse("2026-06-01T00:00:00Z"), CurrencyCode.KRW);
    private static final Duration LEASE = JobFixtures.properties().defaultHandlerOptions().leaseDuration();

    private final HookedJobs jobs = new HookedJobs();
    private final Store store = new Store();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final ContributionMarginReportExecutionFacade facade = new ContributionMarginReportExecutionFacade(new JobContextReadProcessor(jobs),
        new JobRunProcessor(mock(JobResultFileProcessor.class), jobs, new RecordingJobDispatchPort(), JobFixtures.properties(), event -> { }, clock),
        new ContributionMarginCohortEvidenceProcessor(store, new SnowflakeIdGenerator(1, 1)), JobFixtures.properties(), clock, store);
    private int captures;

    @BeforeEach
    void startFirstAttempt() {
        jobs.insert(Job.register(JOB_ID, ContributionMarginReportJob.TYPE, PAYLOAD, "synthetic", 1L, 0, NOW.minusSeconds(60), 3));
        jobs.overwrite(jobs.get(JOB_ID).claim(WORKER, NOW.minusSeconds(30), LEASE));
    }

    @Test
    @DisplayName("원천은 트랜잭션 밖에서 읽고, 작업 행을 잠근 쓰기 트랜잭션에서 고정한 뒤 같은 증거를 돌려준다")
    void pinsTheFirstObservation() {
        var loaded = facade.load(attempt(1), () -> {
            assertThat(store.active).isFalse();
            return capture(1, 1);
        });

        assertThat(loaded).isEqualTo(evidence(1, 1)).isEqualTo(store.committed);
        assertThat(store.transactions).containsExactly("read", "write");
        assertThat(jobs.get(JOB_ID)).satisfies(job -> {
            assertThat(job.leaseExpiresAt()).isEqualTo(NOW.plus(LEASE));
            assertThat(job.progressPercent()).isEqualTo(ContributionMarginReportJobProcessor.COHORT_PROGRESS_PERCENT);
            assertThat(job.progressMessage()).isEqualTo(ContributionMarginReportJobProcessor.COHORT_PROGRESS_MESSAGE);
        });
    }

    @Test
    @DisplayName("이미 고정한 작업은 원천을 읽거나 작업 행을 잠그지 않고 처음 증거를 쓴다")
    void reusesThePinnedEvidenceWithoutObservingAgain() {
        store.committed = evidence(1, 1);

        assertThat(facade.load(attempt(1), () -> capture(1, 2))).isEqualTo(evidence(1, 1));

        assertThat(captures).isZero();
        assertThat(store.transactions).containsExactly("read");
    }

    @Test
    @DisplayName("관측이 거절되면 쓰기 트랜잭션을 열지 않는다")
    void pinsNothingWhenTheObservationIsRejected() {
        assertFailure(Kind.REJECTED, () -> facade.load(attempt(1), () -> {
            throw ContributionMarginSourceFailure.rejected();
        }));
        assertThat(store.transactions).containsExactly("read");
        assertNothingPinned();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"attempt", "worker", "payload", "type", "queued", "missing"})
    @DisplayName("작업 행이 이 실행의 것이 아니면 lease 상실로 버린다")
    void rejectsAnAttemptThatNoLongerOwnsTheJob(String difference) {
        var job = jobs.get(JOB_ID);
        var attempt = switch (difference) {
            case "attempt" -> attempt(2);
            case "worker" -> new ContributionMarginReportAttempt(JOB_ID, "other-worker", 1, PAYLOAD, () -> { });
            case "payload" -> new ContributionMarginReportAttempt(JOB_ID, WORKER, 1, "{\"version\":2}", () -> { });
            case "missing" -> new ContributionMarginReportAttempt(JOB_ID + 1, WORKER, 1, PAYLOAD, () -> { });
            default -> attempt(1);
        };
        if (difference.equals("queued")) {
            jobs.overwrite(job.release(NOW));
        } else if (difference.equals("type")) {
            jobs.overwrite(Job.register(JOB_ID, "SYNTHETIC_OTHER", PAYLOAD, "synthetic", 1L, 0, NOW.minusSeconds(60), 3)
                .claim(WORKER, NOW.minusSeconds(30), LEASE));
        }

        assertStopped(Reason.LEASE_LOST, attempt);
    }

    @ParameterizedTest(name = "만료까지 {0}ms")
    @ValueSource(longs = {0, -1})
    @DisplayName("lease가 끝난 시도는 heartbeat로 되살리지 않는다")
    void neverRevivesAnExpiredLease(long remainingMillis) {
        Instant expiresAt = NOW.plusMillis(remainingMillis);
        jobs.overwrite(released().claim(WORKER, expiresAt.minus(LEASE), LEASE));

        assertStopped(Reason.LEASE_LOST, attempt(1));

        assertThat(jobs.get(JOB_ID).leaseExpiresAt()).isEqualTo(expiresAt);
    }

    @Test
    @DisplayName("원천을 읽는 동안 온 취소 요청은 취소로 끝낸다")
    void reportsACancelRequestedDuringTheObservation() {
        jobs.overwrite(jobs.get(JOB_ID).requestCancel(1L, NOW));

        assertStopped(Reason.CANCEL_REQUESTED, attempt(1));
    }

    @Test
    @DisplayName("선검사 뒤 heartbeat가 0행이면 취소와 소유권 상실을 가려 넘긴다")
    void distinguishesCancelFromLossWhenTheHeartbeatUpdatesNothing() {
        jobs.beforeHeartbeat = () -> jobs.requestCancel(JOB_ID, 1L, NOW);
        assertStopped(Reason.CANCEL_REQUESTED, attempt(1));

        jobs.overwrite(released().claim(WORKER, NOW, LEASE));
        jobs.beforeHeartbeat = () -> jobs.overwrite(jobs.get(JOB_ID).release(NOW));
        assertStopped(Reason.LEASE_LOST, attempt(1));
    }

    @ParameterizedTest
    @EnumSource(Reason.class)
    @DisplayName("저장된 행이 그대로여도 이 실행이 멈춤 신호를 받았으면 그 사유로 멈춘다")
    void stopsOnTheSignalOfThisExecution(Reason reason) {
        assertStopped(reason, new ContributionMarginReportAttempt(JOB_ID, WORKER, 1, PAYLOAD, () -> {
            throw new JobCancelledException(reason);
        }));
    }

    @Test
    @DisplayName("작업 행을 기다리는 동안 고정된 증거가 있으면 자기 관측을 버리고 그것을 쓴다")
    void usesTheEvidencePinnedWhileWaitingForTheRow() {
        jobs.beforeHeartbeat = () -> store.committed = evidence(1, 2);

        assertThat(facade.load(attempt(1), () -> capture(1, 1))).isEqualTo(evidence(1, 2));

        assertThat(store.inserts).isZero();
        assertThat(store.transactions).containsExactly("read", "write");
    }

    @Test
    @DisplayName("유일 키 경합에서 지면 롤백한 뒤 새 읽기 트랜잭션에서 승자를 쓴다")
    void readsTheWinnerAfterRollingBack() {
        store.onInsert = () -> {
            store.winner = evidence(1, 2);
            throw new ContributionMarginCohortEvidenceRepositoryPort.DuplicateJob();
        };

        assertThat(facade.load(attempt(1), () -> capture(1, 1))).isEqualTo(evidence(1, 2));

        assertThat(store.transactions).containsExactly("read", "write", "rollback", "read");
    }

    @Test
    @DisplayName("유일 키 경합 뒤 승자가 보이지 않으면 자기 관측을 쓰지 않고 재시도로 넘긴다")
    void retriesWhenTheWinnerIsNotVisible() {
        store.onInsert = () -> {
            throw new ContributionMarginCohortEvidenceRepositoryPort.DuplicateJob();
        };
        assertFailure(Kind.UNAVAILABLE, () -> facade.load(attempt(1), () -> capture(1, 1)));
        assertNothingPinned();
    }

    @Test
    @DisplayName("커밋이 실패하면 메모리의 관측을 돌려주지 않고 재시도로 넘기며, 실제로 커밋됐다면 다음 시도가 그것을 쓴다")
    void neverUsesTheObservationWhenTheCommitResultIsUnknown() {
        store.commitFailure = new TransactionSystemException("synthetic");
        store.commitsBeforeFailing = true;

        assertFailure(Kind.UNAVAILABLE, () -> facade.load(attempt(1), () -> capture(1, 1)));

        store.commitFailure = null;
        assertThat(facade.load(attempt(1), () -> capture(1, 2))).isEqualTo(evidence(1, 1));
        assertThat(captures).isOne();
    }

    @Test
    @DisplayName("트랜잭션을 시작하지 못하면 원천을 읽지 않고 재시도로 넘긴다")
    void retriesWhenATransactionCannotStart() {
        store.beginFailure = new CannotCreateTransactionException("synthetic");

        assertFailure(Kind.UNAVAILABLE, () -> facade.load(attempt(1), () -> capture(1, 1)));

        assertThat(captures).isZero();
    }

    @Test
    @DisplayName("저장소 장애는 재시도하고, 유일 키가 아닌 제약 위반은 재시도 없이 거절한다")
    void separatesTransientFailuresFromConstraintViolations() {
        store.onInsert = () -> {
            throw new TransientDataAccessResourceException("synthetic");
        };
        assertFailure(Kind.UNAVAILABLE, () -> facade.load(attempt(1), () -> capture(1, 1)));

        store.onInsert = () -> {
            throw new DataIntegrityViolationException("synthetic");
        };
        assertFailure(Kind.REJECTED, () -> facade.load(attempt(1), () -> capture(1, 1)));
        assertNothingPinned();
    }

    @Test
    @DisplayName("핸들러가 옵션을 바꾸지 않아 고정 때 쓰는 lease가 워커의 heartbeat와 같다")
    void sharesTheLeaseWithTheWorkerHeartbeat() {
        var handler = new ContributionMarginReportJobProcessor(null, null, null, null);
        var options = handler.options() == null ? JobHandlerOptions.defaults() : handler.options();

        assertThat(options.orDefaults(JobFixtures.properties().defaultHandlerOptions()).leaseDuration()).isEqualTo(LEASE);
    }

    private void assertStopped(Reason reason, ContributionMarginReportAttempt attempt) {
        assertThatThrownBy(() -> facade.load(attempt, () -> capture(1, 1))).isInstanceOfSatisfying(JobCancelledException.class,
            stopped -> assertThat(stopped.getReason()).isEqualTo(reason));
        assertThat(store.transactions).endsWith("write", "rollback");
        assertNothingPinned();
    }

    private void assertNothingPinned() {
        assertThat(store.committed).isNull();
        assertThat(store.pending).isNull();
    }

    private static void assertFailure(Kind kind, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ContributionMarginSourceFailure.class, failure -> {
            assertThat(failure.kind()).isEqualTo(kind);
            assertThat(failure).hasMessage(kind.name()).hasNoCause();
        });
    }

    private Job released() {
        return Job.register(JOB_ID, ContributionMarginReportJob.TYPE, PAYLOAD, "synthetic", 1L, 0, NOW.minus(LEASE.multipliedBy(2)), 3);
    }

    private static ContributionMarginReportAttempt attempt(int number) {
        return new ContributionMarginReportAttempt(JOB_ID, WORKER, number, PAYLOAD, () -> { });
    }

    private ContributionMarginCohortEvidence capture(int attempt, int orderCount) {
        captures++;
        return evidence(attempt, orderCount);
    }

    /** 주문 수로 서로 다른 관측을 구분한다. */
    private static ContributionMarginCohortEvidence evidence(int attempt, int orderCount) {
        var orders = LongStream.rangeClosed(1, orderCount)
            .mapToObj(id -> ContributionMarginCohortFixtures.order(id, QUERY.from(), CurrencyCode.KRW, 1_000, 1)).toList();
        var observations = new ContributionMarginCohortObservationProcessor(query -> ContributionMarginCohortFixtures.references(orders),
            (query, expected) -> ContributionMarginCohortFixtures.observation(query, expected, orders));
        return ContributionMarginCohortEvidence.capture(JOB_ID, attempt, QUERY, observations.observe(QUERY));
    }

    private static final class HookedJobs extends InMemoryJobRepositoryPort {

        private Runnable beforeHeartbeat = () -> { };

        @Override
        public synchronized int heartbeat(long jobId, String workerId, int attempt, Integer percent, String message, Instant leaseExpiresAt, Instant now) {
            var hook = beforeHeartbeat;
            beforeHeartbeat = () -> { };
            hook.run();
            return super.heartbeat(jobId, workerId, attempt, percent, message, leaseExpiresAt, now);
        }
    }

    /** 커밋해야 보이는 증거 저장소와 그 트랜잭션 관리자. */
    private static final class Store implements ContributionMarginCohortEvidenceRepositoryPort, PlatformTransactionManager {

        private final List<String> transactions = new ArrayList<>();
        private ContributionMarginCohortEvidence committed;
        private ContributionMarginCohortEvidence pending;
        private ContributionMarginCohortEvidence winner;
        private Runnable onInsert = () -> { };
        private RuntimeException beginFailure;
        private RuntimeException commitFailure;
        private boolean commitsBeforeFailing;
        private boolean active;
        private int inserts;

        @Override
        public Optional<ContributionMarginCohortEvidence> findByJobId(long jobId) {
            assertThat(active).isTrue();
            return Optional.ofNullable(committed).filter(evidence -> evidence.jobId() == jobId);
        }

        @Override
        public void insert(long id, ContributionMarginCohortEvidence evidence) {
            assertThat(transactions).last().isEqualTo("write");
            onInsert.run();
            inserts++;
            pending = evidence;
        }

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            if (beginFailure != null) {
                throw beginFailure;
            }
            assertThat(definition.getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            assertThat(definition.getIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_READ_COMMITTED);
            assertThat(definition.getTimeout()).isEqualTo(5);
            transactions.add(definition.isReadOnly() ? "read" : "write");
            active = true;
            return new SimpleTransactionStatus(true);
        }

        @Override
        public void commit(TransactionStatus status) {
            active = false;
            var written = pending;
            pending = null;
            if (written != null && commitFailure != null) {
                committed = commitsBeforeFailing ? written : committed;
                throw commitFailure;
            }
            committed = written == null ? committed : written;
        }

        @Override
        public void rollback(TransactionStatus status) {
            active = false;
            transactions.add("rollback");
            pending = null;
            committed = winner == null ? committed : winner;
        }
    }
}
