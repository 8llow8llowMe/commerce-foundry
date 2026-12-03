package com.commercefoundry.domainlayer.job.application.service;

import static com.commercefoundry.domainlayer.job.support.JobFixtures.handlers;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.job.adapter.in.admin.dto.item.JobAdminItem;
import com.commercefoundry.domainlayer.job.adapter.in.admin.dto.response.JobAdminResponse;
import com.commercefoundry.domainlayer.job.adapter.in.admin.presenter.JobAdminPresenter;
import com.commercefoundry.domainlayer.job.application.command.JobAdminSearchCommand;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.model.JobStatusFilter;
import com.commercefoundry.domainlayer.job.application.port.out.query.JobSummaryQueryResult;
import com.commercefoundry.domainlayer.job.application.service.processor.JobAdminAuditProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobQueryProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.domain.model.RetryPolicy;
import com.commercefoundry.domainlayer.job.support.InMemoryJobRepositoryPort;
import com.commercefoundry.domainlayer.job.support.RecordingJobDispatchPort;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportRepositoryPort;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.persistence.dto.PageResponse;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

/**
 * 어드민 작업 Facade — 운영자 응답(작업 이름 · 안내 문구 · 취소 가능 여부, #305) · 목록 조건 · 상세 404 · 취소(QUEUED · RUNNING · 끝남 · 워커와 겹침)와
 * 감사 로그를 가짜 저장소로 본다.
 */
class JobAdminFacadeTest {

    private static final Instant NOW = Instant.parse("2026-10-24T03:00:00Z");
    private static final long ADMIN = 9L;
    private static final String WORKER = "operations-service:test:1:00000000";
    private static final String REPORT = "REPORT";
    private static final RetryPolicy RETRY = properties().retry().toPolicy();

    private InMemoryJobRepositoryPort repository;
    private JobAdminAuditProcessor auditProcessor;
    private SalesReportRepositoryPort salesReports;
    private List<Object> events;

    @BeforeEach
    void setUp() {
        repository = new InMemoryJobRepositoryPort();
        auditProcessor = mock(JobAdminAuditProcessor.class);
        salesReports = mock(SalesReportRepositoryPort.class);
        events = new ArrayList<>();
    }

    private JobAdminFacade facade() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        JobHandlerProcessor handlerProcessor = new JobHandlerProcessor(handlers(new ReportHandler(), new SettlementHandler(), new SalesReportHandler()), properties());
        return new JobAdminFacade(
            new JobQueryProcessor(repository, handlerProcessor),
            new JobRunProcessor(
            org.mockito.Mockito.mock(com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor.class),
            repository, new RecordingJobDispatchPort(), properties(), events::add, clock),
            auditProcessor,
            new JobAdminPresenter(),
            new SalesReportStoreProcessor(salesReports, JsonMapper.builder().build())
        );
    }

    private Job queued(long id, String type) {
        return repository.insert(Job.register(id, type, "{\"month\":\"2026-09\"}", null, ADMIN, 0, NOW, 3));
    }

    private Job running(long id, String type) {
        queued(id, type);
        repository.overwrite(repository.get(id).claim(WORKER, NOW, Duration.ofMinutes(5)));
        return repository.get(id);
    }

    private void failFinally(long id, String errorCode) {
        repository.overwrite(running(id, REPORT).fail(errorCode, "내부 진단 원문", false, NOW, RETRY));
    }

    @Test
    @DisplayName("목록은 아이디 내림차순이고 상태 · 종류로 거른다 — 작업 이름은 핸들러 표시명, 미등록 종류는 숨긴다")
    void searches() {
        queued(1L, REPORT);
        running(2L, REPORT);
        queued(3L, "SETTLEMENT");
        queued(4L, "UNKNOWN_HISTORY");

        PageResponse<JobAdminItem> all = facade().getJobs(new JobAdminSearchCommand(null, null, 0, 2), ADMIN, AdminPermission.grantedTo(MemberRole.OWNER));
        PageResponse<JobAdminItem> queuedReports = facade().getJobs(new JobAdminSearchCommand(JobStatusFilter.QUEUED, REPORT, 0, 20), ADMIN, AdminPermission.grantedTo(MemberRole.OWNER));

        assertThat(all.contents()).extracting(JobAdminItem::jobId).containsExactly("3", "2");
        assertThat(all.totalElements()).isEqualTo(3);
        assertThat(all.contents()).extracting(JobAdminItem::typeName).containsExactly("SETTLEMENT", "월 매출 리포트");
        JobAdminItem item = queuedReports.contents().getFirst();
        assertThat(item.jobId()).isEqualTo("1");
        assertThat(item.status().code()).isEqualTo("QUEUED");
        assertThat(item.requestedAt()).isEqualTo(NOW);
        assertThat(item.cancellable()).isTrue();
        assertThat(item.notice()).isNull();
    }

    @Test
    @DisplayName("실패 안내 — 핸들러 고유 코드는 핸들러 문구, 엔진 코드(실행 시간 초과)는 엔진 문구, 모르는 코드는 일반 문구다. 오류 원문은 나가지 않는다")
    void failureNotices() {
        failFinally(1L, "INVALID_PERIOD");
        failFinally(2L, Job.RUN_TIMEOUT);
        failFinally(3L, "UNKNOWN_FAILURE");

        JobAdminResponse handlerCode = facade().getJob(1L, ADMIN, AdminPermission.grantedTo(MemberRole.OWNER));
        assertThat(handlerCode.status().code()).isEqualTo("FAILED");
        assertThat(handlerCode.notice()).isEqualTo("조회 기간을 확인해 주세요.");
        assertThat(handlerCode.cancellable()).isFalse();
        assertThat(facade().getJob(2L, ADMIN, AdminPermission.grantedTo(MemberRole.OWNER)).notice()).isEqualTo("작업이 너무 오래 걸려 중단했습니다. 범위를 줄여 다시 요청해 주세요.");
        assertThat(facade().getJob(3L, ADMIN, AdminPermission.grantedTo(MemberRole.OWNER)).notice()).startsWith("작업을 끝내지 못했습니다.");
        assertThat(handlerCode.toString()).doesNotContain("내부 진단 원문", "INVALID_PERIOD");
    }

    @Test
    @DisplayName("재시도를 기다리는 대기 작업은 '잠시 뒤 다시 시도' 안내가 붙는다")
    void retryWaitingNotice() {
        repository.overwrite(running(1L, REPORT).fail("UPSTREAM_DOWN", "내부 진단 원문", true, NOW, RETRY));

        JobAdminResponse response = facade().getJob(1L, ADMIN, AdminPermission.grantedTo(MemberRole.OWNER));

        assertThat(response.status().code()).isEqualTo("QUEUED");
        assertThat(response.notice()).isEqualTo("일시적인 오류로 잠시 뒤 다시 시도합니다.");
        assertThat(response.cancellable()).isTrue();
    }

    @Test
    @DisplayName("없는 작업 상세는 404(JOB_001)다")
    void notFound() {
        assertThatThrownBy(() -> facade().getJob(404L, ADMIN, AdminPermission.grantedTo(MemberRole.OWNER)))
            .isInstanceOfSatisfying(JobException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(JobErrorCode.NOT_FOUND_JOB));
    }

    @Test
    @DisplayName("대기 중인 작업을 취소하면 바로 CANCELLED 로 끝나고 종료 이벤트 1회 · 감사 로그 SUCCESS 를 남긴다")
    void cancelsQueued() {
        queued(1L, REPORT);

        JobAdminResponse response = facade().cancel(1L, ADMIN);

        assertThat(response.status().code()).isEqualTo("CANCELLED");
        assertThat(response.finishedAt()).isEqualTo(NOW);
        assertThat(response.cancellable()).isFalse();
        assertThat(repository.get(1L).status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(events).hasSize(1);
        verify(auditProcessor).cancelSucceeded(ADMIN, 1L);
        verifyNoMoreInteractions(auditProcessor);
    }

    @Test
    @DisplayName("실행 중인 작업을 취소하면 취소 요청만 남는다 — 상태는 RUNNING, 안내 문구가 붙고 더 취소할 수 없으며, 다시 보내도 같다(멱등)")
    void requestsCancelOnRunning() {
        running(1L, REPORT);

        JobAdminResponse first = facade().cancel(1L, ADMIN);
        JobAdminResponse again = facade().cancel(1L, ADMIN);

        assertThat(first.status().code()).isEqualTo("RUNNING");
        assertThat(first.notice()).isEqualTo("취소를 요청했습니다. 진행 중인 단계가 끝나면 멈춥니다.");
        assertThat(first.cancellable()).isFalse();
        assertThat(again.notice()).isEqualTo(first.notice());
        assertThat(repository.get(1L).cancelRequestedByMemberId()).isEqualTo(ADMIN);
        assertThat(events).isEmpty();
    }

    @Test
    @DisplayName("이미 끝난 작업이면 409(JOB_022)이고 감사 로그 FAILURE 를 남긴다")
    void rejectsFinished() {
        queued(1L, REPORT);
        repository.overwrite(repository.get(1L).requestCancel(ADMIN, NOW));

        assertThatThrownBy(() -> facade().cancel(1L, ADMIN))
            .isInstanceOfSatisfying(JobException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(JobErrorCode.JOB_ALREADY_FINISHED));
        verify(auditProcessor).cancelFailed(ADMIN, 1L);
        verifyNoMoreInteractions(auditProcessor);
    }

    @Test
    @DisplayName("읽은 뒤 워커가 가져가 버전에서 지면 다시 읽어 실행 중 작업으로 취소 요청한다")
    void retriesWhenWorkerClaimsInBetween() {
        repository = new InMemoryJobRepositoryPort() {
            private boolean raced;

            @Override
            public synchronized Job update(Job job) {
                if (!raced) {
                    raced = true;
                    overwrite(get(job.id()).claim(WORKER, NOW, Duration.ofMinutes(5)));
                }
                return super.update(job);
            }
        };
        queued(1L, REPORT);

        JobAdminResponse response = facade().cancel(1L, ADMIN);

        assertThat(response.status().code()).isEqualTo("RUNNING");
        assertThat(response.notice()).isEqualTo("취소를 요청했습니다. 진행 중인 단계가 끝나면 멈춥니다.");
        assertThat(events).isEmpty();
        verify(auditProcessor).cancelSucceeded(ADMIN, 1L);
        verifyNoMoreInteractions(auditProcessor);
    }

    @Test
    @DisplayName("워커와 세 번 겹치면 재시도를 멈추고 최종 FAILURE 감사 한 번만 남긴다")
    void auditsOnceAfterExhaustingConflicts() {
        AtomicInteger attempts = new AtomicInteger();
        repository = new InMemoryJobRepositoryPort() {
            @Override
            public synchronized Job update(Job job) {
                attempts.incrementAndGet();
                throw new JobException(JobErrorCode.JOB_CONFLICT);
            }
        };
        queued(1L, REPORT);

        assertThatThrownBy(() -> facade().cancel(1L, ADMIN))
            .isInstanceOfSatisfying(JobException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(JobErrorCode.JOB_CONFLICT));

        assertThat(attempts).hasValue(3);
        assertThat(repository.get(1L).status()).isEqualTo(JobStatus.QUEUED);
        assertThat(events).isEmpty();
        verify(auditProcessor).cancelFailed(ADMIN, 1L);
        verifyNoMoreInteractions(auditProcessor);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("저장소 실패는 원래 예외를 전파하고 감사에는 실패 이유 · 본문 · 이름 원문을 남기지 않는다")
    void failureDoesNotLogRawValues(CapturedOutput output) {
        String raw = "synthetic-body token=synthetic-token name=synthetic-name";
        RuntimeException failure = new IllegalStateException(raw);
        repository = new InMemoryJobRepositoryPort() {
            @Override
            public synchronized Job update(Job job) {
                throw failure;
            }
        };
        repository.insert(Job.register(1L, REPORT, "{\"message\":\"" + raw + "\"}", null, ADMIN, 0, NOW, 3));
        auditProcessor = new JobAdminAuditProcessor();

        assertThatThrownBy(() -> facade().cancel(1L, ADMIN)).isSameAs(failure);

        assertThat(output.getAll())
            .containsOnlyOnce("action=JOB_CANCEL actorMemberId=9 target=job:1 result=FAILURE")
            .doesNotContain(raw, "synthetic-body", "synthetic-token", "synthetic-name", "result=SUCCESS");
    }

    @Test
    @DisplayName("취소 반영 후 응답 재조회가 실패해도 취소 자체는 SUCCESS 감사 한 번이다")
    void responseLookupFailureKeepsSuccessfulAudit() {
        RuntimeException failure = new IllegalStateException("synthetic response lookup failure");
        repository = new InMemoryJobRepositoryPort() {
            @Override
            public Optional<JobSummaryQueryResult> findVisibleSummary(long jobId, long adminMemberId) {
                throw failure;
            }
        };
        queued(1L, REPORT);

        assertThatThrownBy(() -> facade().cancel(1L, ADMIN)).isSameAs(failure);

        assertThat(repository.get(1L).status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(events).hasSize(1);
        verify(auditProcessor).cancelSucceeded(ADMIN, 1L);
        verifyNoMoreInteractions(auditProcessor);
    }


    @Test
    void roleDependentPaginationAndCount() {
        queued(1L, REPORT);
        queued(2L, "SETTLEMENT");
        queued(3L, REPORT);
        queued(4L, "UNKNOWN_HISTORY");
        var manager = AdminPermission.grantedTo(MemberRole.MANAGER);
        var owner = AdminPermission.grantedTo(MemberRole.OWNER);
        var first = facade().getJobs(new JobAdminSearchCommand(null, null, 0, 1), ADMIN, manager);
        assertThat(first.contents()).extracting(JobAdminItem::jobId).containsExactly("3");
        assertThat(first.totalElements()).isEqualTo(2);
        assertThat(first.totalPages()).isEqualTo(2);
        assertThat(facade().getJobs(new JobAdminSearchCommand(null, null, 1, 1), ADMIN, manager).contents())
            .extracting(JobAdminItem::jobId).containsExactly("1");
        assertThat(facade().getJobs(new JobAdminSearchCommand(null, null, 0, 1), ADMIN, owner).totalElements()).isEqualTo(3);
        assertThat(facade().getJobs(new JobAdminSearchCommand(null, "SETTLEMENT", 0, 1), ADMIN, manager).totalElements()).isZero();
        assertThat(facade().getJobs(new JobAdminSearchCommand(null, "UNKNOWN_HISTORY", 0, 1), ADMIN, owner).totalElements()).isZero();
        assertThat(facade().getJobs(new JobAdminSearchCommand(null, null, 0, 1), ADMIN, java.util.Set.of()).totalElements()).isZero();
    }

    @Test
    void unreadableAndUnregisteredDetailsAreNotFound() {
        queued(1L, "SETTLEMENT");
        queued(2L, "UNKNOWN_HISTORY");
        assertThat(facade().getJob(1L, ADMIN, AdminPermission.grantedTo(MemberRole.OWNER)).jobId()).isEqualTo("1");
        assertThatThrownBy(() -> facade().getJob(1L, ADMIN, AdminPermission.grantedTo(MemberRole.MANAGER)))
            .isInstanceOfSatisfying(JobException.class, error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.NOT_FOUND_JOB));
        assertThatThrownBy(() -> facade().getJob(2L, ADMIN, AdminPermission.grantedTo(MemberRole.OWNER)))
            .isInstanceOfSatisfying(JobException.class, error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.NOT_FOUND_JOB));
    }

    @Test
    @DisplayName("재시도 전 저장 행이 더 최신이어도 성공 시도가 확정한 리포트만 표시한다")
    void linksTheReportFromTheSuccessfulAttempt() {
        long earlierAttemptReportId = 4611686018427387906L;
        long successfulReportId = 4611686018427387905L;
        Map<Long, Long> storedReportJobs = Map.of(earlierAttemptReportId, 1L, successfulReportId, 1L);
        given(salesReports.existsByIdAndJobId(anyLong(), anyLong())).willAnswer(invocation ->
            invocation.<Long>getArgument(1).equals(storedReportJobs.get(invocation.<Long>getArgument(0))));

        Instant retryAt = NOW.plus(Duration.ofHours(1));
        repository.overwrite(running(1L, SalesReportJobProcessor.TYPE).fail("TEMPORARY_FAILURE", null, true, NOW, RETRY));
        JobAdminFacade facade = facade();
        Set<AdminPermission> reportReaders = AdminPermission.grantedTo(MemberRole.MANAGER);
        assertThat(facade.getJob(1L, ADMIN, reportReaders).salesReportId()).isNull();

        Job retry = repository.get(1L).claim(WORKER, retryAt, Duration.ofMinutes(5));
        assertThat(retry.attempt()).isEqualTo(2);
        repository.overwrite(retry.succeed("{\"reportId\":\"%s\"}".formatted(successfulReportId), retryAt.plusSeconds(1)));

        assertThat(facade.getJob(1L, ADMIN, reportReaders).salesReportId()).isEqualTo(Long.toString(successfulReportId));
        verify(salesReports).existsByIdAndJobId(successfulReportId, 1L);
        verifyNoMoreInteractions(salesReports);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
        "", "{}", "{", "{\"reportId\":11}", "{\"reportId\":\"\"}", "{\"reportId\":\"0\"}", "{\"reportId\":\"-1\"}",
        "{\"reportId\":\"+11\"}", "{\"reportId\":\"011\"}", "{\"reportId\":\"9223372036854775808\"}",
        "{\"reportId\":\"11\"} {}", "{\"reportId\":\"11\",\"reportId\":\"12\"}"
    })
    @DisplayName("이전 작업의 결과가 없거나 식별자 형식이 틀리면 링크 없이 상세를 표시한다")
    void omitsMissingOrMalformedSalesReportIds(String result) {
        repository.overwrite(running(1L, SalesReportJobProcessor.TYPE).succeed(result, NOW));

        assertThat(facade().getJob(1L, ADMIN, Set.of(AdminPermission.REPORT_READ)).salesReportId()).isNull();
        verifyNoInteractions(salesReports);
    }

    @Test
    @DisplayName("결과가 다른 작업 리포트를 가리키면 달아 주지 않고 결과는 상세 권한을 확인한 뒤에만 읽는다")
    void omitsForeignReportAndKeepsTheReadGate() {
        repository.overwrite(running(1L, SalesReportJobProcessor.TYPE).succeed("{\"reportId\":\"91\"}", NOW));
        JobAdminFacade facade = facade();
        assertThatThrownBy(() -> facade.getJob(1L, ADMIN, Set.of()))
            .isInstanceOfSatisfying(JobException.class, error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.NOT_FOUND_JOB));
        verifyNoInteractions(salesReports);

        assertThat(facade.getJob(1L, ADMIN, Set.of(AdminPermission.REPORT_READ)).salesReportId()).isNull();
        verify(salesReports).existsByIdAndJobId(91L, 1L);
    }

    @Test
    @DisplayName("매출 리포트가 아닌 성공 작업이나 실패한 매출 작업에는 결과 식별자를 표시하지 않는다")
    void ignoresOtherTypesAndFailedJobs() {
        repository.overwrite(running(1L, REPORT).succeed("{\"reportId\":\"91\"}", NOW));
        repository.overwrite(running(2L, SalesReportJobProcessor.TYPE).fail("FAILED", null, false, NOW, RETRY));

        JobAdminFacade facade = facade();
        Set<AdminPermission> reportReaders = Set.of(AdminPermission.REPORT_READ);
        assertThat(facade.getJob(1L, ADMIN, reportReaders).salesReportId()).isNull();
        assertThat(facade.getJob(2L, ADMIN, reportReaders).salesReportId()).isNull();
        verifyNoInteractions(salesReports);
    }

    private static final class SalesReportHandler implements JobHandler {
        @Override public AdminPermission permission() { return AdminPermission.REPORT_READ; }
        @Override public String type() { return SalesReportJobProcessor.TYPE; }
        @Override public JobOutcome execute(JobExecution execution) { return JobOutcome.empty(); }
    }

    private static final class SettlementHandler implements JobHandler {
        @Override public AdminPermission permission() { return AdminPermission.SETTLEMENT_READ; }
        @Override public String type() { return "SETTLEMENT"; }
        @Override public JobOutcome execute(JobExecution execution) { return JobOutcome.empty(); }
    }

    /** 표시명과 고유 실패 문구를 가진 합성 핸들러. */
    private static final class ReportHandler implements JobHandler {
        @Override
        public AdminPermission permission() { return AdminPermission.REPORT_READ; }


        @Override
        public String type() {
            return REPORT;
        }

        @Override
        public String displayName() {
            return "월 매출 리포트";
        }

        @Override
        public String failureNotice(String errorCode) {
            return "INVALID_PERIOD".equals(errorCode) ? "조회 기간을 확인해 주세요." : null;
        }

        @Override
        public JobOutcome execute(JobExecution execution) {
            return JobOutcome.empty();
        }
    }
}
