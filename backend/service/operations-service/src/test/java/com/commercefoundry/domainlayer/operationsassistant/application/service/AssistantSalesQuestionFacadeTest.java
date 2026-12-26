package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.AVAILABLE;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.LEGACY_DEFINITION;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.MALFORMED_SNAPSHOT;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.PARTIAL;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_JOB_MISSING;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_MISMATCH;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_REPORT_UNVERIFIED;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.DAILY;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.MONTHLY;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.WEEKLY;
import static com.commercefoundry.security.principal.MemberRole.MANAGER;
import static com.commercefoundry.security.principal.MemberRole.OWNER;
import static com.commercefoundry.security.principal.MemberRole.STAFF;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.handlers;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.OperationsAdminAuditProcessor;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.service.processor.JobConcurrentRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRegistration;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.job.domain.model.RetryPolicy;
import com.commercefoundry.domainlayer.job.support.InMemoryJobRepositoryPort;
import com.commercefoundry.domainlayer.job.support.RecordingJobDispatchPort;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantSalesQuestionAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantSalesQuestionSubmitCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionException;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.Scope;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.SourceJobStatus;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Day;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionResultView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesSubmissionView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesSubmissionView.Status;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.Question;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.UnfinishedPeriodException;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesSnapshotProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.OperationsAssistantProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.json.JsonMapper;

class AssistantSalesQuestionFacadeTest {

    private static final ZoneId STORE_ZONE = ZoneId.of("Asia/Seoul");
    private static final Instant BEFORE_MIDNIGHT = Instant.parse("2026-11-30T14:59:59Z");
    private static final Instant AFTER_MIDNIGHT = BEFORE_MIDNIGHT.plusSeconds(1);
    private static final LocalDate SUN = LocalDate.of(2026, 11, 29);
    private static final long JOB_ID = 81001L;
    private static final long QUESTION_ID = 81002L;
    private static final long REPORT_ID = 91001L;
    private static final String POINTER = "{\"reportId\":\"91001\"}";
    private static final RetryPolicy RETRY_POLICY = new RetryPolicy(Duration.ofSeconds(30), 2, Duration.ofMinutes(1), 0);
    private static final UUID REQUEST_KEY = UUID.fromString("11f0a000-0000-4000-8000-000000000001");
    private static final MemberPrincipal REQUESTER = principal(7L, MANAGER);
    private static final MemberPrincipal OTHER = principal(8L, OWNER);
    private static final MemberPrincipal FORMER_REQUESTER = principal(7L, STAFF);

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Clock clock = mock(Clock.class);
    private final JobContextReadProcessor jobs = mock(JobContextReadProcessor.class);
    private final JobRegistrationProcessor registration = mock(JobRegistrationProcessor.class);
    private final SalesReportStoreProcessor reports = mock(SalesReportStoreProcessor.class);
    private final OperationsAdminAuditProcessor audit = mock(OperationsAdminAuditProcessor.class);
    private final AssistantSalesQuestionFacade facade = facade(true);

    private AssistantSalesQuestionFacade facade(boolean submissionEnabled) {
        return new AssistantSalesQuestionFacade(
            new SalesReportProperties(false, STORE_ZONE, null, false), clock, mapper, jobs, registration,
            new AssistantSalesQuestionSourceFacade(clock, mapper, jobs, reports, new AssistantSalesSnapshotProcessor(mapper)),
            new AssistantSalesQuestionAdminPresenter(), new JobConcurrentRegistrationProcessor(registration), new OperationsAssistantProperties(submissionEnabled), audit);
    }

    @BeforeEach
    void setStoreTime() {
        when(clock.withZone(STORE_ZONE)).thenReturn(Clock.fixed(BEFORE_MIDNIGHT, STORE_ZONE));
    }

    @Test
    void preparesFinishedStorePeriodsAndKeepsTheResolvedPeriodAcrossMidnight() {
        var daily = facade.prepare(REQUESTER, question(DAILY, null));
        assertThat(daily.period()).isEqualTo(new SalesReportPeriod(DAILY, SUN, SUN));
        assertThat(daily.zone()).isEqualTo(STORE_ZONE);
        assertThat(facade.prepare(REQUESTER, question(WEEKLY, null)).period())
            .isEqualTo(new SalesReportPeriod(WEEKLY, SUN.minusDays(6), SUN));
        assertThat(facade.prepare(REQUESTER, question(MONTHLY, null)).period())
            .isEqualTo(new SalesReportPeriod(MONTHLY, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)));
        assertThat(facade.prepare(REQUESTER, question(WEEKLY, SUN.minusDays(2))).period())
            .isEqualTo(new SalesReportPeriod(WEEKLY, SUN.minusDays(6), SUN));

        when(clock.withZone(STORE_ZONE)).thenReturn(Clock.fixed(AFTER_MIDNIGHT, STORE_ZONE));
        assertThat(daily.period().startDate()).isEqualTo(SUN);
        assertThat(facade.prepare(REQUESTER, question(DAILY, null)).period().startDate()).isEqualTo(SUN.plusDays(1));

        var request = facade.toJobRequest(REQUESTER, daily);
        assertThat(request.type()).isEqualTo("ASSISTANT_SALES_QUESTION");
        assertThat(request.dedupKey()).isEqualTo("assistant-sales-question:7:" + REQUEST_KEY);
        assertThat(request.requestedByMemberId()).isEqualTo(7L);
        assertThat(request.priority()).isZero();
        assertThat(request.scheduledAt()).isNull();
        assertThat(mapper.readTree(request.payloadJson())).isEqualTo(mapper.readTree("""
            {"metric":"NET_SALES","periodType":"DAILY","startDate":"2026-11-29","endDate":"2026-11-29","zone":"Asia/Seoul",
             "currency":"KRW","sourceSalesReportJobId":"81001"}
            """));
        assertThat(facade.toJobRequest(REQUESTER, daily)).isEqualTo(request);
        var anotherActor = facade.toJobRequest(OTHER, facade.prepare(OTHER, question(DAILY, SUN)));
        assertThat(anotherActor.payloadJson()).isEqualTo(request.payloadJson());
        assertThat(anotherActor.dedupKey()).isNotEqualTo(request.dedupKey());
        verifyNoInteractions(jobs, reports);
    }

    @Test
    void rejectsUnfinishedAndExtremeDatesAndInvalidTypedFields() {
        assertThatIllegalArgumentException().isThrownBy(() -> facade.prepare(REQUESTER, question(DAILY, SUN.plusDays(1))));
        assertThatIllegalArgumentException().isThrownBy(() -> facade.prepare(REQUESTER, question(MONTHLY, SUN)));
        assertThatIllegalArgumentException().isThrownBy(() -> facade.prepare(REQUESTER, question(WEEKLY, SUN.plusDays(1))));
        assertThatIllegalArgumentException().isThrownBy(() -> question(WEEKLY, LocalDate.MIN));
        assertThatIllegalArgumentException().isThrownBy(() -> question(MONTHLY, LocalDate.MAX));
        assertThatIllegalArgumentException().isThrownBy(() -> question(null, SUN));
        assertThatIllegalArgumentException().isThrownBy(() -> new Question(DAILY, SUN, KRW, 0L, REQUEST_KEY));
        assertThatIllegalArgumentException().isThrownBy(() -> new Question(DAILY, SUN, null, JOB_ID, REQUEST_KEY));
        assertThatIllegalArgumentException().isThrownBy(() -> new Question(DAILY, SUN, KRW, JOB_ID, null));
        // 끝나지 않은 기간만 구분 가능한 하위 예외다. 지원 범위 밖은 그대로 IllegalArgumentException 이다
        assertThatThrownBy(() -> facade.prepare(REQUESTER, question(DAILY, SUN.plusDays(1)))).isInstanceOf(UnfinishedPeriodException.class)
            .hasMessage("매장 시간대에서 끝난 기간만 지정할 수 있습니다.");
        assertThatThrownBy(() -> facade.prepare(REQUESTER, question(WEEKLY, LocalDate.of(9999, 12, 31))))
            .isInstanceOf(IllegalArgumentException.class).isNotInstanceOf(UnfinishedPeriodException.class);
        verifyNoInteractions(jobs, reports);
    }

    // ── 어드민 질문 접수 ──────────────────────────────────────────

    @Test
    void submitsWithANormalizedRequestKeyAndReplaysTheSameActiveQuestion() {
        var captor = ArgumentCaptor.forClass(JobRequest.class);
        when(registration.register(captor.capture())).thenAnswer(invocation -> {
            JobRequest request = invocation.getArgument(0);
            var job = activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), request.requestedByMemberId());
            return new JobRegistration(job, captor.getAllValues().size() == 1);
        });

        var accepted = facade.submit(REQUESTER, command(REQUEST_KEY.toString().toUpperCase(), "DAILY", "2026-11-29", "KRW", "81001"));
        assertThat(accepted.questionId()).isEqualTo(Long.toString(QUESTION_ID));
        assertThat(accepted.replayed()).isFalse();
        assertThat(accepted.periodType().code()).isEqualTo("DAILY");
        assertThat(accepted.startDate()).isEqualTo(SUN);
        assertThat(accepted.endDate()).isEqualTo(SUN);
        assertThat(accepted.zone()).isEqualTo("Asia/Seoul");
        assertThat(accepted.currency()).isEqualTo("KRW");

        var replayed = facade.submit(REQUESTER, command(REQUEST_KEY.toString(), "DAILY", "2026-11-29", "KRW", "81001"));
        assertThat(replayed.questionId()).isEqualTo(Long.toString(QUESTION_ID));
        assertThat(replayed.replayed()).isTrue();

        assertThat(captor.getAllValues()).hasSize(2).allSatisfy(request -> {
            assertThat(request.type()).isEqualTo(AssistantSalesQuestionFacade.JOB_TYPE);
            assertThat(request.dedupKey()).isEqualTo("assistant-sales-question:7:" + REQUEST_KEY);
            assertThat(request.requestedByMemberId()).isEqualTo(7L);
        });
        assertThat(captor.getAllValues().get(0)).isEqualTo(captor.getAllValues().get(1));
        verify(audit, times(2)).assistantQuestionSubmitted(7L, QUESTION_ID, true);
        verifyNoInteractions(jobs, reports);
    }

    @Test
    void submitWithoutADateUsesTheLatestFinishedStorePeriod() {
        when(registration.register(any())).thenAnswer(invocation -> {
            JobRequest request = invocation.getArgument(0);
            return new JobRegistration(activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), request.requestedByMemberId()), true);
        });

        var response = facade.submit(REQUESTER, command(REQUEST_KEY.toString(), "WEEKLY", null, "USD", "81001"));
        assertThat(response.startDate()).isEqualTo(SUN.minusDays(6));
        assertThat(response.endDate()).isEqualTo(SUN);
        assertThat(response.currency()).isEqualTo("USD");
    }

    @Test
    void rejectsADifferentInputUnderTheSameActiveKeyWithoutAnId() {
        var active = facade.toJobRequest(REQUESTER, facade.prepare(REQUESTER, question(DAILY, SUN)));
        when(registration.register(any())).thenReturn(new JobRegistration(
            activeSubmission(active.type(), active.dedupKey(), active.payloadJson(), REQUESTER.memberId()), false));

        assertSubmitError(facade, command(REQUEST_KEY.toString(), "DAILY", "2026-11-28", "KRW", "81001"), AssistantSalesQuestionErrorCode.REQUEST_CONFLICT);
        verify(audit).assistantQuestionSubmitted(7L, null, false);
    }

    @Test
    void checksTheFeatureFlagAfterPermissionAndBeforeAnyInputOrRegistration() {
        var disabled = facade(false);

        assertSubmitError(disabled, command(REQUEST_KEY.toString(), "DAILY", "2026-11-29", "KRW", "81001"), AssistantSalesQuestionErrorCode.SUBMISSION_UNAVAILABLE);
        assertSubmitError(disabled, command(null, null, null, null, null), AssistantSalesQuestionErrorCode.SUBMISSION_UNAVAILABLE);
        assertThatThrownBy(() -> disabled.submit(FORMER_REQUESTER, command(REQUEST_KEY.toString(), "DAILY", null, "KRW", "81001")))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.submit(null, command(REQUEST_KEY.toString(), "DAILY", null, "KRW", "81001")))
            .isInstanceOf(AccessDeniedException.class);
        verify(audit, times(2)).assistantQuestionSubmitted(7L, null, false);
        verifyNoMoreInteractions(audit);
        verifyNoInteractions(registration, jobs, reports);
    }

    @Test
    void rejectsAMissingOrMalformedRequestKey() {
        for (String key : new String[] {null, "", " ", "11f0a000000040008000000000000001", "{11f0a000-0000-4000-8000-000000000001}",
            "11f0a000-0000-4000-8000-00000000001", "11f0a000-0000-4000-8000-0000000000011", "11f0a000-0000-4000-8000-00000000000g",
            "1-1-1-1-1", " 11f0a000-0000-4000-8000-000000000001"}) {
            assertSubmitError(facade, command(key, "DAILY", "2026-11-29", "KRW", "81001"), AssistantSalesQuestionErrorCode.INVALID_REQUEST_KEY);
        }
        assertSubmitError(facade, null, AssistantSalesQuestionErrorCode.INVALID_REQUEST_KEY);
        // 업무 미도달 형식 오류는 감사하지 않는다 (security-guide.md §11-4)
        verifyNoInteractions(registration, jobs, reports, audit);
    }

    @Test
    void rejectsMalformedQuestionInputWithOneCodeAndNoRawMessage() {
        String key = REQUEST_KEY.toString();
        var invalid = List.of(
            command(key, null, null, null, null),
            command(key, null, "2026-11-29", "KRW", "81001"),
            command(key, "daily", "2026-11-29", "KRW", "81001"),
            command(key, "YEARLY", "2026-11-29", "KRW", "81001"),
            command(key, "DAILY", "2026-02-30", "KRW", "81001"),
            command(key, "DAILY", "2026-1-01", "KRW", "81001"),
            command(key, "DAILY", "+2026-11-29", "KRW", "81001"),
            command(key, "DAILY", "2026-11-29T00:00", "KRW", "81001"),
            command(key, "DAILY", "", "KRW", "81001"),
            command(key, "DAILY", "0000-12-31", "KRW", "81001"),
            command(key, "WEEKLY", "9999-12-31", "KRW", "81001"),
            command(key, "DAILY", "2026-11-29", null, "81001"),
            command(key, "DAILY", "2026-11-29", "krw", "81001"),
            command(key, "DAILY", "2026-11-29", "JPY", "81001"),
            command(key, "DAILY", "2026-11-29", "KRW", null),
            command(key, "DAILY", "2026-11-29", "KRW", "0"),
            command(key, "DAILY", "2026-11-29", "KRW", "081001"),
            command(key, "DAILY", "2026-11-29", "KRW", "-81001"),
            command(key, "DAILY", "2026-11-29", "KRW", "81001.0"),
            command(key, "DAILY", "2026-11-29", "KRW", "9223372036854775808"),
            command(key, "DAILY", "2026-11-29", "KRW", "9999999999999999999"));
        for (var command : invalid) {
            var exception = assertSubmitError(facade, command, AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT);
            assertThat(exception.getMessage()).isEqualTo(AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT.getMessage());
        }
        verifyNoInteractions(registration, jobs, reports, audit);
    }

    @Test
    void distinguishesAnUnfinishedStorePeriod() {
        String key = REQUEST_KEY.toString();
        assertSubmitError(facade, command(key, "DAILY", "2026-11-30", "KRW", "81001"), AssistantSalesQuestionErrorCode.UNFINISHED_PERIOD);
        assertSubmitError(facade, command(key, "MONTHLY", "2026-11-01", "KRW", "81001"), AssistantSalesQuestionErrorCode.UNFINISHED_PERIOD);
        assertSubmitError(facade, command(key, "WEEKLY", "2027-01-04", "USD", "81001"), AssistantSalesQuestionErrorCode.UNFINISHED_PERIOD);
        // 업무 판단(끝나지 않은 기간)이라 FAILURE 로 남긴다
        verify(audit, times(3)).assistantQuestionSubmitted(7L, null, false);
        verifyNoInteractions(registration, jobs, reports);
    }

    @Test
    void leavesJobEngineRejectionsToTheHandlerAndAuditsAFailure() {
        var command = command(REQUEST_KEY.toString(), "DAILY", "2026-11-29", "KRW", "81001");
        var unknown = new JobException(JobErrorCode.UNKNOWN_JOB_TYPE, AssistantSalesQuestionFacade.JOB_TYPE);
        var conflict = new JobException(JobErrorCode.JOB_DEDUP_CONFLICT);
        when(registration.register(any())).thenThrow(unknown, conflict);

        assertThatThrownBy(() -> facade.submit(REQUESTER, command)).isSameAs(unknown);
        assertThatThrownBy(() -> facade.submit(REQUESTER, command)).isSameAs(conflict);
        verify(audit, times(2)).assistantQuestionSubmitted(7L, null, false);
    }

    /**
     * 처리기를 등록하지 않은 인스턴스(롤아웃 중 이전 버전 등)는 플래그가 켜져 있어도 새 키 · 활성 키 재접수 · 내부 접수를 모두 {@code UNKNOWN_JOB_TYPE} 으로
     * 거절하고, 작업 행 · 실행 신호를 쓰지 않으며 이미 있는 질문 행도 바꾸지 않는다. 배포 구성은 처리기를 항상 등록하므로 실제 작업 엔진 부품 위에서 본다.
     */
    @Test
    void anInstanceWithoutTheQuestionHandlerRejectsSubmissionsWithoutWritingJobsOrRunSignals() {
        var repository = new InMemoryJobRepositoryPort();
        var signals = new RecordingJobDispatchPort();
        var withoutHandler = new JobRegistrationProcessor(repository, signals, new JobHandlerProcessor(handlers(), properties()),
            new SnowflakeIdGenerator(1, 1), Clock.fixed(BEFORE_MIDNIGHT, ZoneOffset.UTC));
        var instance = new AssistantSalesQuestionFacade(
            new SalesReportProperties(false, STORE_ZONE, null, false), clock, mapper, jobs, withoutHandler,
            new AssistantSalesQuestionSourceFacade(clock, mapper, jobs, reports, new AssistantSalesSnapshotProcessor(mapper)),
            new AssistantSalesQuestionAdminPresenter(), new JobConcurrentRegistrationProcessor(withoutHandler), new OperationsAssistantProperties(true), audit);
        var prepared = instance.prepare(REQUESTER, question(DAILY, SUN));
        var request = instance.toJobRequest(REQUESTER, prepared);
        Job active = repository.insert(Job.register(QUESTION_ID, request.type(), request.payloadJson(), request.dedupKey(), REQUESTER.memberId(),
            0, BEFORE_MIDNIGHT, 2));

        var newKey = command(new UUID(0L, 3L).toString(), "DAILY", "2026-11-29", "KRW", "81001");
        var activeKey = command(REQUEST_KEY.toString(), "DAILY", "2026-11-29", "KRW", "81001");
        for (var submission : List.<Runnable>of(() -> instance.submit(REQUESTER, newKey), () -> instance.submit(REQUESTER, activeKey),
            () -> instance.submitPrepared(REQUESTER, prepared))) {
            assertThatThrownBy(submission::run).isInstanceOfSatisfying(JobException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(JobErrorCode.UNKNOWN_JOB_TYPE));
        }

        assertThat(repository.findSummaryPage(null, Set.of(AssistantSalesQuestionFacade.JOB_TYPE), REQUESTER.memberId(), 0, 10).getTotalElements()).isOne();
        assertThat(repository.get(QUESTION_ID)).isEqualTo(active);
        assertThat(signals.dispatched()).isEmpty();
        verify(audit, times(2)).assistantQuestionSubmitted(7L, null, false);
    }

    @Test
    void joinsTheWinnerOfAConcurrentRegistrationOrReportsAConflict() {
        var prepared = facade.prepare(REQUESTER, question(DAILY, SUN));
        var request = facade.toJobRequest(REQUESTER, prepared);
        var winner = activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), REQUESTER.memberId());
        var differentWinner = activeSubmission(request.type(), request.dedupKey(), request.payloadJson().replace("2026-11-29", "2026-11-28"),
            REQUESTER.memberId());
        when(registration.register(any())).thenThrow(new JobException(JobErrorCode.JOB_DEDUP_CONFLICT));
        when(registration.findActiveByDedupKey(request.type(), request.dedupKey())).thenReturn(Optional.of(winner), Optional.of(differentWinner));

        var joined = facade.submit(REQUESTER, command(REQUEST_KEY.toString(), "DAILY", "2026-11-29", "KRW", "81001"));
        assertThat(joined.questionId()).isEqualTo(Long.toString(QUESTION_ID));
        assertThat(joined.replayed()).isTrue();
        verify(audit).assistantQuestionSubmitted(7L, QUESTION_ID, true);

        assertSubmitError(facade, command(REQUEST_KEY.toString(), "DAILY", "2026-11-29", "KRW", "81001"), AssistantSalesQuestionErrorCode.REQUEST_CONFLICT);
        verify(audit).assistantQuestionSubmitted(7L, null, false);
    }

    @Test
    void acceptsOnlyTheQuestionPeriodUnitsTheResponseCanDescribe() {
        // Presenter 의 PeriodUnit 이 설명하는 집합과 같다. 매출 리포트에 단위가 늘어도 질문 접수는 이 셋만 받는다
        when(registration.register(any())).thenAnswer(invocation -> {
            JobRequest request = invocation.getArgument(0);
            return new JobRegistration(activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), request.requestedByMemberId()), true);
        });
        for (String type : List.of("DAILY", "WEEKLY", "MONTHLY")) {
            assertThat(facade.submit(REQUESTER, command(REQUEST_KEY.toString(), type, null, "KRW", "81001")).periodType().code()).isEqualTo(type);
        }
        assertSubmitError(facade, command(REQUEST_KEY.toString(), "QUARTERLY", null, "KRW", "81001"), AssistantSalesQuestionErrorCode.INVALID_QUESTION_INPUT);
    }

    @Test
    void leavesStorageFailuresToTheHandlerAndAuditsAFailure() {
        var failure = new DataAccessResourceFailureException("synthetic storage failure");
        when(registration.register(any())).thenThrow(failure);

        assertThatThrownBy(() -> facade.submit(REQUESTER, command(REQUEST_KEY.toString(), "DAILY", "2026-11-29", "KRW", "81001"))).isSameAs(failure);
        verify(audit).assistantQuestionSubmitted(7L, null, false);
    }

    private AssistantSalesQuestionException assertSubmitError(AssistantSalesQuestionFacade target, AssistantSalesQuestionSubmitCommand command,
        AssistantSalesQuestionErrorCode expected) {
        try {
            target.submit(REQUESTER, command);
        } catch (AssistantSalesQuestionException thrown) {
            assertThat(thrown.getErrorCode()).as("%s", command).isEqualTo(expected);
            return thrown;
        }
        throw new AssertionError("접수가 거절되지 않았다: " + command);
    }

    private static AssistantSalesQuestionSubmitCommand command(String key, String periodType, String date, String currency, String sourceJobId) {
        return new AssistantSalesQuestionSubmitCommand(key, periodType, date, currency, sourceJobId);
    }

    @Test
    void rechecksPermissionAndRequesterForEveryOperationBeforeUsingSources() {
        var prepared = facade.prepare(REQUESTER, question(DAILY, SUN));

        assertThatThrownBy(() -> facade.prepare(FORMER_REQUESTER, question(DAILY, SUN))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.prepare(null, question(DAILY, SUN))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.read(FORMER_REQUESTER, prepared)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.toJobRequest(FORMER_REQUESTER, prepared)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.read(OTHER, prepared)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.toJobRequest(OTHER, prepared)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.readAnswer(FORMER_REQUESTER, prepared)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.readAnswer(OTHER, prepared)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.reviewSubmission(FORMER_REQUESTER, prepared)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.reviewSubmission(OTHER, prepared)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(jobs, reports, registration);
    }

    @Test
    void requiresSucceededSalesJobAndLinkedReportAndPropagatesReadErrors() {
        var prepared = facade.prepare(REQUESTER, question(DAILY, SUN));
        when(jobs.findSucceededResult(JOB_ID, "SALES_REPORT")).thenReturn(Optional.empty());

        assertThat(facade.read(REQUESTER, prepared).status()).isEqualTo(SOURCE_JOB_MISSING);
        verifyNoInteractions(reports);

        String pointer = "{\"reportId\":\"91001\"}";
        when(jobs.findSucceededResult(JOB_ID, "SALES_REPORT")).thenReturn(Optional.of(new JobSucceededResult("SALES_REPORT", pointer)));
        when(reports.findForJobResult(JOB_ID, pointer)).thenReturn(Optional.empty());
        assertThat(facade.read(REQUESTER, prepared).status()).isEqualTo(SOURCE_REPORT_UNVERIFIED);

        var unavailable = new IllegalStateException("synthetic store failure");
        when(reports.findForJobResult(JOB_ID, pointer)).thenThrow(unavailable);
        assertThatThrownBy(() -> facade.read(REQUESTER, prepared)).isSameAs(unavailable);

        var jobFailure = new IllegalStateException("synthetic job read failure");
        when(jobs.findById(JOB_ID)).thenReturn(Optional.of(running(queued(JOB_ID, "SALES_REPORT")).succeed(pointer, BEFORE_MIDNIGHT)))
            .thenThrow(jobFailure);
        assertThatThrownBy(() -> facade.readAnswer(REQUESTER, prepared)).isSameAs(unavailable);
        assertThatThrownBy(() -> facade.readAnswer(REQUESTER, prepared)).isSameAs(jobFailure);
    }

    @Test
    void readsOnlyTheSelectedCurrencyFromTheFrozenSnapshotEvenWithGenerationFlagsOff() {
        var question = new Question(DAILY, null, USD, JOB_ID, REQUEST_KEY);
        var prepared = facade.prepare(REQUESTER, question);
        when(clock.withZone(STORE_ZONE)).thenReturn(Clock.fixed(AFTER_MIDNIGHT, STORE_ZONE));
        String pointer = "{\"reportId\":\"91001\"}";
        when(jobs.findSucceededResult(JOB_ID, "SALES_REPORT")).thenReturn(Optional.of(new JobSucceededResult("SALES_REPORT", pointer)));
        when(reports.findForJobResult(JOB_ID, pointer)).thenReturn(Optional.of(new SalesReport(REPORT_ID, prepared.period(),
            SalesReport.Source.SCHEDULED, JOB_ID, "v2", """
                {"periodType":"DAILY","startDate":"2026-11-29","endDate":"2026-11-29","zone":"Asia/Seoul","currencies":[
                  {"currency":"KRW","totals":{"netAmount":10000},"dailyNetSales":[{"date":"2026-11-29","netAmount":10000}]},
                  {"currency":"USD","totals":{"netAmount":0},"dailyNetSales":[{"date":"2026-11-29","netAmount":0}],
                   "topProducts":[{"productName":"synthetic-unused"}]}]}
                """, BEFORE_MIDNIGHT)));

        var evidence = facade.read(REQUESTER, prepared);
        assertThat(evidence.status()).isEqualTo(AVAILABLE);
        assertThat(evidence.currency()).isEqualTo(USD);
        assertThat(evidence.source()).isEqualTo(new Source(JOB_ID, REPORT_ID, BEFORE_MIDNIGHT, "v2"));
        assertThat(evidence.dailyNetSales()).containsExactly(new Day(SUN, 0L));
        assertThat(evidence.periodNetSales()).isZero();
        assertThat(evidence.toString()).doesNotContain("10000", "synthetic-unused");

        when(jobs.findById(JOB_ID)).thenReturn(Optional.of(running(queued(JOB_ID, "SALES_REPORT")).succeed(pointer, BEFORE_MIDNIGHT)));
        assertThat(facade.readAnswer(REQUESTER, prepared)).isEqualTo(new AssistantSalesAnswerView(
            new Scope("DAILY", SUN, SUN, STORE_ZONE.getId(), USD, JOB_ID), SourceJobStatus.SUCCEEDED, null, evidence));
    }

    @Test
    void readsOnlyAnIdentifiedSourceJobAndNeverLoadsReportsForNonSuccess() {
        var prepared = facade.prepare(REQUESTER, question(DAILY, SUN));
        var queued = queued(JOB_ID, "SALES_REPORT");
        var running = running(queued);
        var failed = running.fail("SYNTHETIC_FAILURE", "synthetic-private-error", false, BEFORE_MIDNIGHT, RETRY_POLICY);
        var cancelled = queued.cancel(BEFORE_MIDNIGHT);
        var otherType = running(queued(JOB_ID, "OTHER_TYPE")).succeed(POINTER, BEFORE_MIDNIGHT);
        var otherId = running(queued(JOB_ID + 1, "SALES_REPORT")).succeed(POINTER, BEFORE_MIDNIGHT);
        when(jobs.findById(JOB_ID)).thenReturn(Optional.of(queued), Optional.of(running), Optional.of(failed), Optional.of(cancelled), Optional.of(otherType),
            Optional.of(otherId), Optional.empty());

        var scope = new Scope("DAILY", SUN, SUN, STORE_ZONE.getId(), KRW, JOB_ID);
        for (var expected : List.of(SourceJobStatus.QUEUED, SourceJobStatus.RUNNING, SourceJobStatus.FAILED, SourceJobStatus.CANCELLED,
            SourceJobStatus.UNAVAILABLE, SourceJobStatus.UNAVAILABLE, SourceJobStatus.UNAVAILABLE)) {
            assertThat(facade.readAnswer(REQUESTER, prepared)).isEqualTo(new AssistantSalesAnswerView(scope, expected, null, null));
        }
        verifyNoInteractions(reports);
        verify(jobs, never()).findSucceededResult(JOB_ID, "SALES_REPORT");
    }

    @Test
    void preservesPartialAndUnavailableEvidenceAndOmitsMismatchedReportMetadata() {
        var prepared = facade.prepare(REQUESTER, question(WEEKLY, SUN));
        when(jobs.findById(JOB_ID)).thenReturn(Optional.of(running(queued(JOB_ID, "SALES_REPORT")).succeed(POINTER, BEFORE_MIDNIGHT)));
        String partial = """
            {"periodType":"WEEKLY","startDate":"2026-11-23","endDate":"2026-11-29","zone":"Asia/Seoul","currencies":[
              {"currency":"KRW","totals":{"netAmount":0},"dailyNetSales":[{"date":"2026-11-29","netAmount":0}]}]}
            """;
        when(reports.findForJobResult(JOB_ID, POINTER)).thenReturn(
            Optional.of(report(prepared.period(), "v2", partial)),
            Optional.of(report(prepared.period(), "v2", partial.replace("Asia/Seoul", "UTC"))),
            Optional.of(report(prepared.period(), "v1", partial)),
            Optional.of(report(prepared.period(), "v2", "{")),
            Optional.empty());

        var partialAnswer = facade.readAnswer(REQUESTER, prepared);
        assertThat(partialAnswer.sourceJobStatus()).isEqualTo(SourceJobStatus.SUCCEEDED);
        assertThat(partialAnswer.retryScheduledAt()).isNull();
        assertThat(partialAnswer.evidence()).isEqualTo(new AssistantSalesQuestionEvidence(PARTIAL, KRW,
            new Source(JOB_ID, REPORT_ID, BEFORE_MIDNIGHT, "v2"), List.of(new Day(SUN, 0L)), null));

        var mismatch = facade.readAnswer(REQUESTER, prepared).evidence();
        assertThat(mismatch).isEqualTo(AssistantSalesQuestionEvidence.unavailable(SOURCE_MISMATCH, KRW, Source.job(JOB_ID)));
        assertThat(facade.readAnswer(REQUESTER, prepared).evidence()).isEqualTo(AssistantSalesQuestionEvidence.unavailable(LEGACY_DEFINITION, KRW,
            new Source(JOB_ID, REPORT_ID, BEFORE_MIDNIGHT, "v1")));
        assertThat(facade.readAnswer(REQUESTER, prepared).evidence()).isEqualTo(AssistantSalesQuestionEvidence.unavailable(MALFORMED_SNAPSHOT, KRW,
            new Source(JOB_ID, REPORT_ID, BEFORE_MIDNIGHT, "v2")));
        assertThat(facade.readAnswer(REQUESTER, prepared).evidence())
            .isEqualTo(AssistantSalesQuestionEvidence.unavailable(SOURCE_REPORT_UNVERIFIED, KRW, Source.job(JOB_ID)));
        verify(jobs, never()).findSucceededResult(JOB_ID, "SALES_REPORT");
    }

    @Test
    void leavesTheSourceSucceededWithoutInventingEvidenceForANullResult() {
        var prepared = facade.prepare(REQUESTER, question(DAILY, SUN));
        when(jobs.findById(JOB_ID)).thenReturn(Optional.of(running(queued(JOB_ID, "SALES_REPORT")).succeed(null, BEFORE_MIDNIGHT)));

        var answer = facade.readAnswer(REQUESTER, prepared);

        assertThat(answer.sourceJobStatus()).isEqualTo(SourceJobStatus.SUCCEEDED);
        assertThat(answer.retryScheduledAt()).isNull();
        assertThat(answer.evidence()).isEqualTo(AssistantSalesQuestionEvidence.unavailable(SOURCE_REPORT_UNVERIFIED, KRW, Source.job(JOB_ID)));
        verifyNoInteractions(reports);
    }

    private static SalesReport report(SalesReportPeriod period, String version, String json) {
        return new SalesReport(REPORT_ID, period, SalesReport.Source.SCHEDULED, JOB_ID, version, json, BEFORE_MIDNIGHT);
    }

    private static Job queued(long jobId, String type) {
        return Job.register(jobId, type, "{\"synthetic\":true}", "synthetic-dedup", 99L, 0, BEFORE_MIDNIGHT, 2);
    }

    private static Job running(Job job) {
        return job.claim("synthetic-report-worker", BEFORE_MIDNIGHT, Duration.ofMinutes(1));
    }

    @Test
    void reviewsTheFrozenRequestByExactCanonicalPayloadWithoutRegistration() {
        var prepared = facade.prepare(REQUESTER, question(DAILY, null));
        var request = facade.toJobRequest(REQUESTER, prepared);
        var active = activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), REQUESTER.memberId());
        when(registration.findActiveByDedupKey(request.type(), request.dedupKey())).thenReturn(Optional.empty(), Optional.of(active));

        assertThat(facade.reviewSubmission(REQUESTER, prepared))
            .isEqualTo(new AssistantSalesSubmissionView(Status.AWAITING_REGISTRATION_POLICY, null));
        when(clock.withZone(STORE_ZONE)).thenReturn(Clock.fixed(AFTER_MIDNIGHT, STORE_ZONE));
        assertThat(facade.reviewSubmission(REQUESTER, prepared))
            .isEqualTo(new AssistantSalesSubmissionView(Status.SAME_ACTIVE_REQUEST, active.id()));

        for (var changed : List.of(
            new Question(DAILY, SUN.minusDays(1), KRW, JOB_ID, REQUEST_KEY),
            new Question(WEEKLY, SUN, KRW, JOB_ID, REQUEST_KEY),
            new Question(DAILY, SUN, USD, JOB_ID, REQUEST_KEY),
            new Question(DAILY, SUN, KRW, JOB_ID + 1, REQUEST_KEY))) {
            var alternative = facade.prepare(REQUESTER, changed);
            assertThat(facade.reviewSubmission(REQUESTER, alternative)).isEqualTo(new AssistantSalesSubmissionView(Status.REQUEST_CONFLICT, null));
        }

        var spacedPayload = activeSubmission(request.type(), request.dedupKey(), " " + request.payloadJson(), REQUESTER.memberId());
        when(registration.findActiveByDedupKey(request.type(), request.dedupKey())).thenReturn(Optional.of(spacedPayload));
        assertThat(facade.reviewSubmission(REQUESTER, prepared)).isEqualTo(new AssistantSalesSubmissionView(Status.REQUEST_CONFLICT, null));
        verify(registration, never()).register(any());
        verifyNoInteractions(jobs, reports);
    }

    @Test
    void rejectsUnexpectedActiveRowsWithoutRevealingAnIdOrPayloadMatch() {
        var prepared = facade.prepare(REQUESTER, question(DAILY, SUN));
        var request = facade.toJobRequest(REQUESTER, prepared);
        var invalidId = mock(Job.class);
        when(invalidId.type()).thenReturn(request.type());
        when(invalidId.activeDedupKey()).thenReturn(request.dedupKey());
        when(invalidId.requestedByMemberId()).thenReturn(request.requestedByMemberId());
        when(invalidId.payloadJson()).thenReturn(request.payloadJson());

        for (var unexpected : List.of(
            activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), OTHER.memberId()),
            activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), null),
            activeSubmission("OTHER_TYPE", request.dedupKey(), request.payloadJson(), REQUESTER.memberId()),
            activeSubmission(request.type(), "another-key", request.payloadJson(), REQUESTER.memberId()),
            activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), REQUESTER.memberId()).cancel(BEFORE_MIDNIGHT),
            invalidId)) {
            when(registration.findActiveByDedupKey(request.type(), request.dedupKey())).thenReturn(Optional.of(unexpected));
            assertThatThrownBy(() -> facade.reviewSubmission(REQUESTER, prepared))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("순매출 질문의 활성 작업을 조회할 수 없습니다.");
        }
        verify(registration, never()).register(any());
        verifyNoInteractions(jobs, reports);
    }

    @Test
    void doesNotTreatARegistrationLookupFailureAsAnEmptyResult() {
        var prepared = facade.prepare(REQUESTER, question(DAILY, SUN));
        var request = facade.toJobRequest(REQUESTER, prepared);
        var failure = new IllegalStateException("synthetic active-job lookup failure");
        when(registration.findActiveByDedupKey(request.type(), request.dedupKey())).thenThrow(failure);

        assertThatThrownBy(() -> facade.reviewSubmission(REQUESTER, prepared)).isSameAs(failure);
        verify(registration, never()).register(any());
    }

    @Test
    void deniesLostPermissionBeforeLookingUpTheQuestion() {
        assertThatThrownBy(() -> facade.readResult(FORMER_REQUESTER, QUESTION_ID)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.readResult(null, QUESTION_ID)).isInstanceOf(AccessDeniedException.class);
        assertThat(facade.readResult(REQUESTER, 0)).isEmpty();
        verifyNoInteractions(jobs, reports, registration);
    }

    @Test
    void neverReadsASourceForAMissingForeignOrWrongKindQuestion() {
        var request = facade.toJobRequest(REQUESTER, facade.prepare(REQUESTER, question(DAILY, SUN)));
        var owned = running(activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), REQUESTER.memberId()))
            .succeed(null, BEFORE_MIDNIGHT);
        var system = activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), null);
        var wrongType = activeSubmission("SALES_REPORT", request.dedupKey(), request.payloadJson(), REQUESTER.memberId());
        when(jobs.findById(QUESTION_ID)).thenReturn(Optional.of(owned), Optional.of(system), Optional.of(wrongType), Optional.empty());

        assertThat(facade.readResult(OTHER, QUESTION_ID)).isEmpty();
        assertThat(facade.readResult(REQUESTER, QUESTION_ID)).isEmpty();
        assertThat(facade.readResult(REQUESTER, QUESTION_ID)).isEmpty();
        assertThat(facade.readResult(REQUESTER, QUESTION_ID)).isEmpty();
        verify(jobs, never()).findById(JOB_ID);
        verifyNoInteractions(reports, registration);
    }

    @Test
    void neverReturnsTheStoredModelSelectionToTheRequester() {
        var prepared = facade.prepare(REQUESTER, question(DAILY, SUN));
        var request = facade.toJobRequest(REQUESTER, prepared);
        var question = running(activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), REQUESTER.memberId()));
        when(jobs.findById(JOB_ID)).thenReturn(Optional.of(running(queued(JOB_ID, "SALES_REPORT")).succeed(POINTER, BEFORE_MIDNIGHT)));
        when(jobs.findSucceededResult(JOB_ID, "SALES_REPORT")).thenReturn(Optional.of(new JobSucceededResult("SALES_REPORT", POINTER)));
        when(reports.findForJobResult(JOB_ID, POINTER)).thenReturn(Optional.of(new SalesReport(REPORT_ID, prepared.period(),
            SalesReport.Source.SCHEDULED, JOB_ID, "v2", """
                {"periodType":"DAILY","startDate":"2026-11-29","endDate":"2026-11-29","zone":"Asia/Seoul","currencies":[
                  {"currency":"KRW","totals":{"netAmount":10000},"dailyNetSales":[{"date":"2026-11-29","netAmount":10000}]}]}
                """, BEFORE_MIDNIGHT)));

        when(jobs.findById(QUESTION_ID)).thenReturn(Optional.of(question.succeed(null, BEFORE_MIDNIGHT)));
        var withoutModel = facade.get(REQUESTER, Long.toString(QUESTION_ID));
        when(jobs.findById(QUESTION_ID)).thenReturn(Optional.of(question.succeed("[\"period-total\",\"synthetic-model-output\"]", BEFORE_MIDNIGHT)));
        var withModel = facade.get(REQUESTER, Long.toString(QUESTION_ID));

        assertThat(withModel.source().evidence().periodNetSales()).isNotNull();
        assertThat(mapper.writeValueAsString(withModel)).isEqualTo(mapper.writeValueAsString(withoutModel))
            .doesNotContain("period-total", "synthetic-model-output");
    }

    @Test
    void doesNotReadAnUnverifiedStoredScope() {
        var request = facade.toJobRequest(REQUESTER, facade.prepare(REQUESTER, question(WEEKLY, SUN)));
        String payload = request.payloadJson();
        var invalidPayloads = List.of(
            payload + "{}",
            payload.replace("\"metric\":\"NET_SALES\"", "\"metric\":\"OTHER\",\"metric\":\"NET_SALES\""),
            payload.replace("\"81001\"", "81001"),
            payload.replace("\"81001\"", "\"9999999999999999999\""),
            payload.replace("2026-11-23", "2026-11-24"),
            payload.replace("2026-11-23", "+02026-11-23"),
            payload.replace("2026-11-29", "9999-12-31"),
            payload.replace("2026-11-23", "2026-11-30").replace("2026-11-29", "2026-12-06"),
            payload.replace("Asia/Seoul", "UNKNOWN_ZONE"),
            payload.replace("Asia/Seoul", "GMT+0"),
            payload.replace("KRW", "UNKNOWN_CURRENCY")
        );
        for (String invalid : invalidPayloads) {
            var invalidQuestion = running(activeSubmission(request.type(), request.dedupKey(), invalid, REQUESTER.memberId())).succeed(null, BEFORE_MIDNIGHT);
            when(jobs.findById(QUESTION_ID)).thenReturn(Optional.of(invalidQuestion));
            assertThat(facade.readResult(REQUESTER, QUESTION_ID)).contains(new AssistantSalesQuestionResultView(
                AssistantSalesQuestionResultView.Status.SUCCEEDED, null, null));
        }
        verify(jobs, times(invalidPayloads.size())).findById(QUESTION_ID);
        verifyNoMoreInteractions(jobs);
        verifyNoInteractions(reports, registration);
    }

    @Test
    void distinguishesConfirmedLeaseExpiryFromRunningOrRetrying() {
        var request = facade.toJobRequest(REQUESTER, facade.prepare(REQUESTER, question(DAILY, SUN)));
        var question = running(activeSubmission(request.type(), request.dedupKey(), request.payloadJson(), REQUESTER.memberId()));
        Instant leaseElapsed = question.leaseExpiresAt().plusSeconds(1);
        var retriableQuestion = running(Job.register(QUESTION_ID, request.type(), request.payloadJson(), request.dedupKey(),
            REQUESTER.memberId(), 0, BEFORE_MIDNIGHT, 2));
        var questionRetry = retriableQuestion.expireLease(leaseElapsed);
        var failed = question.fail("SYNTHETIC_FAILURE", "synthetic-private-error", false, BEFORE_MIDNIGHT, RETRY_POLICY);
        var cancelled = question.cancel(BEFORE_MIDNIGHT);
        var expired = question.expireLease(leaseElapsed);
        var succeeded = question.succeed(null, BEFORE_MIDNIGHT);
        when(jobs.findById(QUESTION_ID)).thenReturn(Optional.of(questionRetry), Optional.of(failed), Optional.of(cancelled), Optional.of(expired),
            Optional.of(succeeded));
        assertThat(facade.readResult(REQUESTER, QUESTION_ID)).contains(new AssistantSalesQuestionResultView(
            AssistantSalesQuestionResultView.Status.RETRY_WAITING, leaseElapsed, null));
        for (var status : List.of(AssistantSalesQuestionResultView.Status.FAILED, AssistantSalesQuestionResultView.Status.CANCELLED,
            AssistantSalesQuestionResultView.Status.LEASE_EXPIRED)) {
            assertThat(facade.readResult(REQUESTER, QUESTION_ID)).contains(new AssistantSalesQuestionResultView(status, null, null));
        }
        verify(jobs, never()).findById(JOB_ID);

        var source = running(queued(JOB_ID, "SALES_REPORT"));
        var retry = source.expireLease(leaseElapsed);
        var sourceExpired = retry.claim("second-synthetic-worker", leaseElapsed, Duration.ofMinutes(1))
            .expireLease(leaseElapsed.plusSeconds(61));
        when(jobs.findById(JOB_ID)).thenReturn(Optional.of(source), Optional.of(retry), Optional.of(sourceExpired));

        assertThat(facade.readResult(REQUESTER, QUESTION_ID).orElseThrow().source().sourceJobStatus()).isEqualTo(SourceJobStatus.RUNNING);
        var retryAnswer = facade.readResult(REQUESTER, QUESTION_ID).orElseThrow().source();
        assertThat(retryAnswer.sourceJobStatus()).isEqualTo(SourceJobStatus.RETRY_WAITING);
        assertThat(retryAnswer.retryScheduledAt()).isEqualTo(leaseElapsed);
        var expiredAnswer = facade.readResult(REQUESTER, QUESTION_ID).orElseThrow().source();
        assertThat(expiredAnswer.sourceJobStatus()).isEqualTo(SourceJobStatus.LEASE_EXPIRED);
        assertThat(expiredAnswer.evidence()).isNull();
        verifyNoInteractions(reports, registration);
    }

    private static Job activeSubmission(String type, String key, String payload, Long owner) {
        return Job.register(QUESTION_ID, type, payload, key, owner, 0, BEFORE_MIDNIGHT, 1);
    }

    private static Question question(SalesReportPeriod.Type type, LocalDate date) {
        return new Question(type, date, KRW, JOB_ID, REQUEST_KEY);
    }

    private static MemberPrincipal principal(long id, MemberRole role) {
        return new MemberPrincipal(id, role, "synthetic-token-id", BEFORE_MIDNIGHT);
    }
}
