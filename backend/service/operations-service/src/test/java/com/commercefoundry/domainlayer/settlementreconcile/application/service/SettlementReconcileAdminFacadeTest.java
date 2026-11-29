package com.commercefoundry.domainlayer.settlementreconcile.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.OperationsAdminAuditProcessor;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRegistration;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.dto.response.SettlementReconcileJobsResponse;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.in.admin.presenter.SettlementReconcileAdminPresenter;
import com.commercefoundry.domainlayer.settlementreconcile.application.command.SettlementReconcileRegisterCommand;
import com.commercefoundry.domainlayer.settlementreconcile.application.exception.SettlementReconcileErrorCode;
import com.commercefoundry.domainlayer.settlementreconcile.application.exception.SettlementReconcileException;
import com.commercefoundry.domainlayer.settlementreconcile.application.service.processor.SettlementReconcileJobProcessor;
import com.commercefoundry.domainlayer.settlementreconcile.application.service.processor.SettlementReconcileRegistrationProcessor;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 정산 재대사 등록 Facade — 작업 엔진 · 감사는 mock 이다(엔진의 멱등은 {@code JobRegistrationProcessor} 가 지키므로 같은 멱등 키에 같은 작업을 돌려주는 가짜로 흉내 낸다).
 * 오늘은 2026-11-30(KST) 이라 어제는 11-29, 가장 오래된 허용일(오늘 − 90일)은 09-01 이다.
 */
class SettlementReconcileAdminFacadeTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T16:30:00Z"), ZoneOffset.UTC);
    private static final long MEMBER_ID = 7L;
    private static final LocalDate YESTERDAY = LocalDate.of(2026, 11, 29);
    private static final LocalDate OLDEST = LocalDate.of(2026, 9, 1);

    private final JobRegistrationProcessor jobRegistration = mock(JobRegistrationProcessor.class);
    private final OperationsAdminAuditProcessor audit = mock(OperationsAdminAuditProcessor.class);
    private final Map<String, Job> activeByDedupKey = new HashMap<>();
    private final AtomicLong nextJobId = new AtomicLong(1000);

    @BeforeEach
    void setUp() {
        when(jobRegistration.register(any())).thenAnswer(invocation -> {
            JobRequest request = invocation.getArgument(0);
            Job existing = activeByDedupKey.get(request.dedupKey());
            if (existing != null) {
                return new JobRegistration(existing, false);
            }
            Job created = Job.register(nextJobId.incrementAndGet(), request.type(), request.payloadJson(), request.dedupKey(),
                request.requestedByMemberId(), request.priority(), CLOCK.instant(), 3);
            activeByDedupKey.put(request.dedupKey(), created);
            return new JobRegistration(created, true);
        });
    }

    private SettlementReconcileAdminFacade facade(boolean enabled) {
        return new SettlementReconcileAdminFacade(new SettlementReconcileRegistrationProcessor(CLOCK, enabled), jobRegistration, audit,
            new SettlementReconcileAdminPresenter());
    }

    private static SettlementReconcileRegisterCommand command(LocalDate from, LocalDate to) {
        return new SettlementReconcileRegisterCommand(MEMBER_ID, from, to);
    }

    private List<JobRequest> registeredRequests(int expectedCount) {
        var captor = ArgumentCaptor.forClass(JobRequest.class);
        verify(jobRegistration, times(expectedCount)).register(captor.capture());
        return captor.getAllValues();
    }

    @Test
    @DisplayName("90일은 최신 묶음부터 13개 작업으로 등록한다 — 종류 · payload · 멱등 키 · 요청 관리자")
    void registersThirteenBatchesNewestFirstForNinetyDays() {
        SettlementReconcileJobsResponse response = facade(true).register(command(OLDEST, YESTERDAY));

        List<JobRequest> requests = registeredRequests(13);
        assertThat(requests).allSatisfy(request -> {
            assertThat(request.type()).isEqualTo(SettlementReconcileJobProcessor.TYPE);
            assertThat(request.requestedByMemberId()).isEqualTo(MEMBER_ID);
            assertThat(request.priority()).isZero();
            assertThat(request.scheduledAt()).isNull();
        });
        assertThat(requests.get(0).payloadJson()).isEqualTo("{\"from\":\"2026-11-23\",\"to\":\"2026-11-29\"}");
        assertThat(requests.get(0).dedupKey()).isEqualTo("settlement-reconcile:2026-11-23:2026-11-29");
        assertThat(requests.get(12).payloadJson()).isEqualTo("{\"from\":\"2026-09-01\",\"to\":\"2026-09-06\"}");
        assertThat(requests.get(12).dedupKey()).isEqualTo("settlement-reconcile:2026-09-01:2026-09-06");
        assertThat(requests.stream().map(JobRequest::dedupKey).distinct()).hasSize(13);

        assertThat(response.dayCount()).isEqualTo(90);
        assertThat(response.jobs()).hasSize(13);
        assertThat(response.jobs().get(0)).isEqualTo(new SettlementReconcileJobsResponse.Job("1001", LocalDate.of(2026, 11, 23), YESTERDAY));
        assertThat(response.jobs().get(12)).isEqualTo(new SettlementReconcileJobsResponse.Job("1013", OLDEST, LocalDate.of(2026, 9, 6)));
        verify(audit).settlementReconcileRequested(MEMBER_ID, OLDEST, YESTERDAY, true);
    }

    @Test
    @DisplayName("7일 이하 기간은 작업 하나다")
    void registersOneBatchForSevenDays() {
        SettlementReconcileJobsResponse response = facade(true).register(command(YESTERDAY.minusDays(6), YESTERDAY));

        assertThat(registeredRequests(1)).singleElement().satisfies(request ->
            assertThat(request.payloadJson()).isEqualTo("{\"from\":\"2026-11-23\",\"to\":\"2026-11-29\"}"));
        assertThat(response.jobs()).hasSize(1);
        assertThat(response.dayCount()).isEqualTo(7);
    }

    @Test
    @DisplayName("같은 요청을 두 번 보내면 같은 작업 아이디를 받는다 — 엔진이 같은 묶음의 활성 작업을 돌려준다")
    void sameRequestTwiceReturnsSameJobIds() {
        var facade = facade(true);

        var first = facade.register(command(YESTERDAY.minusDays(9), YESTERDAY));
        var second = facade.register(command(YESTERDAY.minusDays(9), YESTERDAY));

        assertThat(first.jobs()).hasSize(2);
        assertThat(second).isEqualTo(first);
        verify(jobRegistration, times(4)).register(any());
        verify(audit, times(2)).settlementReconcileRequested(MEMBER_ID, YESTERDAY.minusDays(9), YESTERDAY, true);
    }

    @Test
    @DisplayName("정산 대사가 꺼져 있으면 409 · SETTLEMENT_RECONCILE_001 이고 작업을 등록하지 않는다 — 감사는 실패로 남는다")
    void disabledFlagRejectsWithoutRegistering() {
        assertThatThrownBy(() -> facade(false).register(command(OLDEST, YESTERDAY)))
            .isInstanceOfSatisfying(SettlementReconcileException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo(SettlementReconcileErrorCode.DISABLED);
                assertThat(exception.getErrorCode().getCode()).isEqualTo("SETTLEMENT_RECONCILE_001");
                assertThat(exception.getErrorCode().getHttpStatus().value()).isEqualTo(409);
                assertThat(exception.getMessage()).isEqualTo("정산 대사가 꺼져 있습니다.");
            });

        verifyNoInteractions(jobRegistration);
        verify(audit).settlementReconcileRequested(MEMBER_ID, OLDEST, YESTERDAY, false);
    }

    @Test
    @DisplayName("기간이 허용 밖이면 400 이고 등록하지 않는다 — 순서 · 종료일 오늘 · 시작일 91일 전")
    void invalidPeriodRejectsWithoutRegistering() {
        var facade = facade(true);
        LocalDate today = YESTERDAY.plusDays(1);

        assertCode(facade, command(YESTERDAY, YESTERDAY.minusDays(1)), SettlementReconcileErrorCode.PERIOD_ORDER_INVALID);
        assertCode(facade, command(YESTERDAY, today), SettlementReconcileErrorCode.TO_NOT_PAST);
        assertCode(facade, command(today, today), SettlementReconcileErrorCode.TO_NOT_PAST);
        assertCode(facade, command(OLDEST.minusDays(1), YESTERDAY), SettlementReconcileErrorCode.FROM_TOO_OLD);

        verifyNoInteractions(jobRegistration);
        verify(audit, times(4)).settlementReconcileRequested(anyLong(), any(), any(), eq(false));
    }

    private static void assertCode(SettlementReconcileAdminFacade facade, SettlementReconcileRegisterCommand command,
                                   SettlementReconcileErrorCode expected) {
        assertThatThrownBy(() -> facade.register(command)).isInstanceOfSatisfying(SettlementReconcileException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(expected);
            assertThat(exception.getErrorCode().getHttpStatus().value()).isEqualTo(400);
        });
    }

    @Test
    @DisplayName("등록 도중 작업 엔진 예외는 그대로 올라간다 — Facade 트랜잭션이 앞서 등록한 작업도 함께 롤백하고, 성공으로 감사하지 않는다")
    void engineFailurePropagatesAndAuditsFailure() {
        var failure = new JobException(JobErrorCode.JOB_DEDUP_CONFLICT);
        // setUp 의 스텁을 덮는다 — when(...) 으로 다시 스텁하면 기존 answer 가 null 인자로 실행돼 NPE 가 나므로 doAnswer 를 쓴다
        doAnswer(invocation -> {
            JobRequest request = invocation.getArgument(0);
            if (request.payloadJson().contains("2026-11-16")) {
                throw failure;
            }
            return new JobRegistration(
                Job.register(1L, request.type(), request.payloadJson(), request.dedupKey(), MEMBER_ID, 0, CLOCK.instant(), 3), true);
        }).when(jobRegistration).register(any());

        assertThatThrownBy(() -> facade(true).register(command(YESTERDAY.minusDays(13), YESTERDAY))).isSameAs(failure);

        verify(audit).settlementReconcileRequested(MEMBER_ID, YESTERDAY.minusDays(13), YESTERDAY, false);
        verify(audit, never()).settlementReconcileRequested(MEMBER_ID, YESTERDAY.minusDays(13), YESTERDAY, true);
    }
}
