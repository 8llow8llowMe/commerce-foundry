package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.job.support.JobFixtures.handlers;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.properties;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.PAYMENT_FAILURE_SPIKE;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.PAYMENT_UNKNOWN_STUCK;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.UNRESOLVED_RETURN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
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
import com.commercefoundry.domainlayer.job.domain.model.RetryPolicy;
import com.commercefoundry.domainlayer.job.support.InMemoryJobRepositoryPort;
import com.commercefoundry.domainlayer.job.support.RecordingJobDispatchPort;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantFindingExplanationResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantFindingExplanationAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantFindingExplanationSubmitCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantFindingException;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingQueryPort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingExplanationFactProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingExplanationJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingExplanationStorageProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingQueryProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingTypePolicy;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantModelProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot.ScanState;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.support.AssistantFindingFixtures;
import com.commercefoundry.global.properties.AssistantFindingExplanationProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.json.JsonMapper;

/** 탐지 결과 설명의 접수 규칙과 상태 표현. 볼 수 있는 종류의 판정과 작업 엔진의 등록 부품은 실물이고 저장소만 메모리다. */
class AssistantFindingExplanationFacadeTest {

    private static final Instant NOW = Instant.parse("2026-12-30T01:00:00Z");
    private static final String TYPE = "ASSISTANT_FINDING_EXPLANATION";
    private static final String KEY = "11f0a000-0000-4000-8000-000000000001";
    private static final String DEDUP = "assistant-finding-explanation:7:" + KEY;
    private static final Set<AssistantFindingType> ALL = EnumSet.allOf(AssistantFindingType.class);
    private static final MemberPrincipal REQUESTER = principal(7L, MemberRole.MANAGER);
    private static final RetryPolicy RETRY = new RetryPolicy(Duration.ofSeconds(30), 2, Duration.ofMinutes(1), 0);

    private final InMemoryJobRepositoryPort repository = new InMemoryJobRepositoryPort();
    private final JobContextReadProcessor jobs = mock(JobContextReadProcessor.class);
    private final AssistantFindingQueryPort findings = mock(AssistantFindingQueryPort.class);
    private final OperationsAdminAuditProcessor audit = mock(OperationsAdminAuditProcessor.class);
    private final AssistantFindingExplanationStorageProcessor storage = new AssistantFindingExplanationStorageProcessor(JsonMapper.builder().build());
    private final AssistantFindingExplanationFacade facade = facade(true, true, ALL);

    @BeforeEach
    void readTheMemoryRepository() {
        when(jobs.findById(anyLong())).thenAnswer(call -> repository.findById(call.getArgument(0)));
    }

    // ── 접수 ────────────────────────────────────────────────

    @Test
    @DisplayName("접수하면 종류만 담은 작업 하나를 저장하고 설명 아이디로 감사한다. 탐지 결과는 읽지 않는다")
    void storesTheTypeOnce() {
        var accepted = facade.submit(REQUESTER, command(KEY.toUpperCase(), "OVERDUE_FULFILLMENT"));

        var job = active();
        assertThat(accepted.explanationId()).isEqualTo(Long.toString(job.id()));
        assertThat(accepted.replayed()).isFalse();
        assertThat(accepted.type().name()).isEqualTo("출고 지연 주문");
        assertThat(job.type()).isEqualTo(TYPE);
        assertThat(job.requestedByMemberId()).isEqualTo(7L);
        assertThat(job.payloadJson()).isEqualTo("{\"v\":1,\"type\":\"OVERDUE_FULFILLMENT\"}");
        verify(audit).assistantFindingExplanationRequested(7L, job.id(), true);
        verifyNoMoreInteractions(audit);
        verifyNoInteractions(findings);
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER"})
    @DisplayName("역할마다 목록에서 볼 수 있는 종류만 받는다 — 결제 두 종류는 대표 관리자만이고, 거절은 404 · 실패 감사다")
    void acceptsOnlyTheTypesVisibleToTheRole(MemberRole role) {
        var denied = role == MemberRole.MANAGER ? EnumSet.of(PAYMENT_UNKNOWN_STUCK, PAYMENT_FAILURE_SPIKE) : EnumSet.noneOf(AssistantFindingType.class);

        for (AssistantFindingType type : AssistantFindingType.values()) {
            String key = "11f0a000-0000-4000-8000-00000000010" + type.ordinal();
            if (denied.contains(type)) {
                assertError(facade, principal(7L, role), command(key, type.name()), AssistantFindingErrorCode.EXPLANATION_TYPE_NOT_FOUND);
            } else {
                assertThat(facade.submit(principal(7L, role), command(key, type.name())).type().code()).isEqualTo(type.name());
            }
        }
        verify(audit, times(denied.size())).assistantFindingExplanationRequested(7L, null, false);
    }

    @Test
    @DisplayName("꺼진 종류와 모르는 종류는 권한 밖 종류와 같은 404 이고 작업을 만들지 않는다")
    void hidesDisabledAndUnknownTypes() {
        var withoutReturns = facade(true, true, EnumSet.of(OVERDUE_FULFILLMENT));

        assertError(withoutReturns, REQUESTER, command(KEY, "UNRESOLVED_RETURN"), AssistantFindingErrorCode.EXPLANATION_TYPE_NOT_FOUND);
        assertError(withoutReturns, REQUESTER, command(KEY, "FUTURE_KIND"), AssistantFindingErrorCode.EXPLANATION_TYPE_NOT_FOUND);
        assertNothingRegistered();
        verify(audit, times(2)).assistantFindingExplanationRequested(7L, null, false);
    }

    @Test
    @DisplayName("같은 키 · 같은 종류는 진행 중인 설명을 돌려주고, 종류가 다르면 아이디 없이 409 다")
    void replaysTheSameTypeAndRejectsAnother() {
        String id = facade.submit(REQUESTER, command(KEY, "OVERDUE_FULFILLMENT")).explanationId();

        var replayed = facade.submit(REQUESTER, command(KEY, "OVERDUE_FULFILLMENT"));
        assertThat(replayed.explanationId()).isEqualTo(id);
        assertThat(replayed.replayed()).isTrue();
        verify(audit, times(2)).assistantFindingExplanationRequested(7L, Long.parseLong(id), true);

        assertError(facade, REQUESTER, command(KEY, "UNRESOLVED_RETURN"), AssistantFindingErrorCode.EXPLANATION_REQUEST_CONFLICT);
        verify(audit).assistantFindingExplanationRequested(7L, null, false);
    }

    @Test
    @DisplayName("다른 운영자의 같은 키는 따로 접수하고, 끝난 설명의 키는 새 설명이 된다")
    void scopesTheKeyToTheRequesterAndTheActiveExplanation() {
        String first = facade.submit(REQUESTER, command(KEY, "OVERDUE_FULFILLMENT")).explanationId();
        String other = facade.submit(principal(8L, MemberRole.OWNER), command(KEY, "OVERDUE_FULFILLMENT")).explanationId();
        repository.overwrite(repository.get(Long.parseLong(first)).claim("worker", NOW, Duration.ofMinutes(1)).succeed("{}", NOW));

        var again = facade.submit(REQUESTER, command(KEY, "UNRESOLVED_RETURN"));

        assertThat(again.replayed()).isFalse();
        assertThat(again.explanationId()).isNotEqualTo(first).isNotEqualTo(other);
    }

    @Test
    @DisplayName("동시 등록에서 지면 이긴 설명을 돌려준다")
    void joinsTheWinnerOfAConcurrentRegistration() {
        repository.loseNextInsertTo(Job.register(81L, TYPE, storage.writeInput(OVERDUE_FULFILLMENT), DEDUP, 7L, 0, NOW, 2));

        var joined = facade.submit(REQUESTER, command(KEY, "OVERDUE_FULFILLMENT"));

        assertThat(joined.explanationId()).isEqualTo("81");
        assertThat(joined.replayed()).isTrue();
        verify(audit).assistantFindingExplanationRequested(7L, 81L, true);
    }

    @Test
    @DisplayName("권한이 가장 먼저이고, 플래그가 꺼졌거나 모델이 없으면 입력을 보기 전에 503 이며 실패로 감사한다")
    void checksPermissionThenAvailabilityBeforeInput() {
        var invalid = command(null, null);
        // STAFF 는 출고 · 주문 종류를 목록에서 보지만 매출 조회 권한이 없어 설명은 요청할 수 없다
        for (MemberPrincipal denied : new MemberPrincipal[] {null, principal(7L, MemberRole.STAFF), principal(7L, MemberRole.CUSTOMER)}) {
            assertThatThrownBy(() -> facade(false, false, ALL).submit(denied, invalid)).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> facade.get(denied, "bad")).isInstanceOf(AccessDeniedException.class);
        }
        verifyNoInteractions(audit, jobs);

        assertError(facade(false, true, ALL), REQUESTER, invalid, AssistantFindingErrorCode.EXPLANATION_UNAVAILABLE);
        assertError(facade(true, false, ALL), REQUESTER, command(KEY, "OVERDUE_FULFILLMENT"), AssistantFindingErrorCode.EXPLANATION_UNAVAILABLE);
        verify(audit, times(2)).assistantFindingExplanationRequested(7L, null, false);
        assertNothingRegistered();
    }

    @Test
    @DisplayName("요청 키 오류가 종류 오류보다 먼저이고, 형식 오류는 감사하지 않는다")
    void checksTheKeyBeforeTheType() {
        for (String key : new String[] {null, "", "not-a-uuid", "11f0a000000040008000000000000001", " " + KEY, "1-1-1-1-1"}) {
            assertError(facade, REQUESTER, command(key, null), AssistantFindingErrorCode.INVALID_REQUEST_KEY);
        }
        for (String type : new String[] {null, "", " ", "overdue_fulfillment", "_OVERDUE", " OVERDUE_FULFILLMENT", "OVERDUE-FULFILLMENT", "A".repeat(49)}) {
            assertError(facade, REQUESTER, command(KEY, type), AssistantFindingErrorCode.INVALID_EXPLANATION_TYPE);
        }
        assertNothingRegistered();
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("작업 엔진 거절과 저장소 오류는 실패로 감사하고 예외를 그대로 올린다")
    void auditsEngineAndStorageFailures() {
        var withoutHandler = registration(new JobHandlerProcessor(handlers(), properties()));
        assertThatThrownBy(() -> facade(true, true, ALL, withoutHandler).submit(REQUESTER, command(KEY, "OVERDUE_FULFILLMENT")))
            .isInstanceOfSatisfying(JobException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(JobErrorCode.UNKNOWN_JOB_TYPE));

        var failing = mock(JobRegistrationProcessor.class);
        when(failing.register(any())).thenThrow(new DataAccessResourceFailureException("synthetic"));
        assertThatThrownBy(() -> facade(true, true, ALL, failing).submit(REQUESTER, command(KEY, "OVERDUE_FULFILLMENT")))
            .isInstanceOf(DataAccessResourceFailureException.class);

        verify(audit, times(2)).assistantFindingExplanationRequested(7L, null, false);
        assertNothingRegistered();
    }

    // ── 조회 ────────────────────────────────────────────────

    @Test
    @DisplayName("없는 설명 · 다른 사람의 설명 · 다른 종류의 작업 · 읽을 수 없는 입력은 모두 같은 404 이고, 아이디 형식 오류는 작업을 읽지 않는다")
    void hidesExplanationsOfOthers() {
        repository.insert(job(1L, TYPE, 8L, storage.writeInput(OVERDUE_FULFILLMENT)));
        repository.insert(job(2L, "ASSISTANT_SALES_INQUIRY", 7L, storage.writeInput(OVERDUE_FULFILLMENT)));
        repository.insert(job(3L, TYPE, 7L, "{\"v\":1,\"type\":\"FUTURE_KIND\"}"));

        for (String id : new String[] {"1", "2", "3", "4"}) {
            assertNotFound(facade, REQUESTER, id);
        }
        verify(jobs, times(4)).findById(anyLong());
        for (String id : new String[] {"0", "-1", "01", "1.0", "abc", "9223372036854775808"}) {
            assertThat(catchThrowableOfType(AssistantFindingException.class, () -> facade.get(REQUESTER, id)).getErrorCode())
                .isEqualTo(AssistantFindingErrorCode.INVALID_EXPLANATION_ID);
        }
        verifyNoMoreInteractions(jobs);
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("접수한 뒤 역할이 바뀌었거나 그 탐지가 꺼지면 본인의 설명도 404 다. 접수만 꺼졌으면 조회된다")
    void judgesTheTypeAgainWhenReading() {
        String id = facade.submit(principal(7L, MemberRole.OWNER), command(KEY, "PAYMENT_FAILURE_SPIKE")).explanationId();

        assertThat(facade.get(principal(7L, MemberRole.OWNER), id).type().code()).isEqualTo("PAYMENT_FAILURE_SPIKE");
        assertThat(facade(false, false, ALL).get(principal(7L, MemberRole.OWNER), id).explanationId()).isEqualTo(id);
        assertNotFound(facade, REQUESTER, id);
        assertNotFound(facade(true, true, EnumSet.of(OVERDUE_FULFILLMENT)), principal(7L, MemberRole.OWNER), id);
    }

    @Test
    @DisplayName("작업 상태를 설명 상태로 옮기고, 실패 안내에 내부 코드 · 오류 원문을 싣지 않는다")
    void mapsJobStates() {
        var queued = job(1L, TYPE, 7L, storage.writeInput(UNRESOLVED_RETURN));
        var running = queued.claim("worker", NOW, Duration.ofMinutes(1));

        assertState(queued, "QUEUED", null);
        assertState(running, "RUNNING", null);
        assertState(queued.requestCancel(7L, NOW), "CANCELLED", null);
        var retrying = running.fail("ASSISTANT_AI_UNAVAILABLE", "synthetic-private-error", true, NOW, RETRY);
        assertThat(assertState(retrying, "RETRY_WAITING", null).retryScheduledAt()).isEqualTo(retrying.scheduledAt());
        assertState(running.fail("ASSISTANT_AI_BUDGET_EXCEEDED", "synthetic-private-error", false, NOW, RETRY), "FAILED", "목록은 그대로");
        assertState(running.fail("HANDLER_ERROR", "synthetic-private-error", false, NOW, RETRY), "FAILED", AssistantFindingExplanationFacade.NOTICE_FAILED);
        assertState(running.fail(Job.LEASE_EXPIRED, "synthetic-private-error", false, NOW, RETRY), "LEASE_EXPIRED", null);
    }

    @Test
    @DisplayName("완료하면 스캔 상태 · 심각도 셋(0건 포함)과 저장한 문장, 그 상태에 맞는 고정 안내를 준다")
    void presentsTheStoredExplanation() {
        var facts = new AssistantFindingExplanationFactProcessor(AssistantFindingFixtures.enabled(ALL));
        var counts = new AssistantFindingOpenCounts(0, 3, 2);
        var snapshot = new AssistantFindingOpenSnapshot(counts, ScanState.INCOMPLETE, NOW.minusSeconds(600));
        var stored = facts.withSelection(UNRESOLVED_RETURN, NOW, snapshot, facts.candidates(UNRESOLVED_RETURN, counts), List.of("UNIT"));

        var response = assertState(succeeded(storage.writeExplanation(stored)), "SUCCEEDED", null);

        var explanation = response.explanation();
        assertThat(explanation.countedAt()).isEqualTo(NOW);
        assertThat(explanation.scanState().code()).isEqualTo("INCOMPLETE");
        assertThat(explanation.lastCompleteScanAt()).isEqualTo(NOW.minusSeconds(600));
        assertThat(explanation.openCount()).isEqualTo(5);
        assertThat(explanation.severityCounts()).extracting(row -> row.severity().name() + " " + row.count()).containsExactly("긴급 2", "주의 3", "안내 0");
        assertThat(explanation.sentences()).extracting(AssistantFindingExplanationResponse.Sentence::code).containsExactly("COUNT", "RULE", "UNIT");
        assertThat(explanation.notices()).isEqualTo(facts.notices(snapshot)).hasSize(3);
    }

    @Test
    @DisplayName("저장 결과가 약속한 형식이 아니거나 다른 종류의 설명이면 비워 둔다")
    void returnsNoExplanationForUnreadableResults() {
        var facts = new AssistantFindingExplanationFactProcessor(AssistantFindingFixtures.enabled(ALL));
        String other = storage.writeExplanation(facts.withoutSelection(OVERDUE_FULFILLMENT, NOW,
            AssistantFindingFixtures.completed(new AssistantFindingOpenCounts(0, 0, 0), NOW)));

        for (String result : new String[] {null, "{\"v\":2,\"explanation\":{}}", "[\"UNIT\"]", other}) {
            assertThat(assertState(succeeded(result), "SUCCEEDED", null).explanation()).isNull();
        }
    }

    private AssistantFindingExplanationResponse assertState(Job job, String state, String notice) {
        when(jobs.findById(1L)).thenReturn(Optional.of(job));
        var response = facade.get(REQUESTER, "1");
        assertThat(response.status().code()).isEqualTo(state);
        assertThat(response.type().code()).isEqualTo("UNRESOLVED_RETURN");
        if (notice == null) {
            assertThat(response.failureNotice()).isNull();
        } else {
            assertThat(response.failureNotice()).contains(notice);
        }
        assertThat(response.toString()).doesNotContain("synthetic-private-error", "ASSISTANT_", "HANDLER_ERROR");
        return response;
    }

    private void assertNotFound(AssistantFindingExplanationFacade target, MemberPrincipal principal, String id) {
        assertThat(catchThrowableOfType(AssistantFindingException.class, () -> target.get(principal, id)).getErrorCode())
            .isEqualTo(AssistantFindingErrorCode.EXPLANATION_NOT_FOUND);
    }

    private static void assertError(
        AssistantFindingExplanationFacade target, MemberPrincipal principal, AssistantFindingExplanationSubmitCommand command, AssistantFindingErrorCode code
    ) {
        var failure = catchThrowableOfType(AssistantFindingException.class, () -> target.submit(principal, command));
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(code);
    }

    private void assertNothingRegistered() {
        assertThat(repository.findActiveByDedupKey(TYPE, DEDUP)).isEmpty();
    }

    private Job active() {
        return repository.findActiveByDedupKey(TYPE, DEDUP).orElseThrow();
    }

    private Job succeeded(String result) {
        return job(1L, TYPE, 7L, storage.writeInput(UNRESOLVED_RETURN)).claim("worker", NOW, Duration.ofMinutes(1)).succeed(result, NOW);
    }

    private static Job job(long id, String type, long requester, String payload) {
        return Job.register(id, type, payload, "key-" + id, requester, 0, NOW, 2);
    }

    private AssistantFindingExplanationFacade facade(boolean enabled, boolean modelPresent, Set<AssistantFindingType> types) {
        return facade(enabled, modelPresent, types, registration(new JobHandlerProcessor(handlers(handler(enabled, modelPresent, types)), properties())));
    }

    private AssistantFindingExplanationFacade facade(
        boolean enabled, boolean modelPresent, Set<AssistantFindingType> types, JobRegistrationProcessor registration
    ) {
        var settings = AssistantFindingFixtures.enabled(types);
        return new AssistantFindingExplanationFacade(new AssistantFindingExplanationProperties(enabled), handler(enabled, modelPresent, types),
            new AssistantFindingExplanationFactProcessor(settings), storage, new AssistantFindingQueryProcessor(findings, new AssistantFindingTypePolicy(settings)),
            new JobConcurrentRegistrationProcessor(registration), jobs, new AssistantFindingExplanationAdminPresenter(), audit);
    }

    private AssistantFindingExplanationJobProcessor handler(boolean enabled, boolean modelPresent, Set<AssistantFindingType> types) {
        var settings = AssistantFindingFixtures.enabled(types);
        return new AssistantFindingExplanationJobProcessor(new AssistantFindingExplanationProperties(enabled), new AssistantFindingTypePolicy(settings),
            mock(AssistantJobSourceFacade.class), mock(AssistantSalesQuestionExecutionAccessPort.class),
            modelPresent ? Optional.of(new AssistantModelProcessor(mock(AssistantModelPort.class))) : Optional.empty(),
            new AssistantFindingExplanationFactProcessor(settings), storage, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private JobRegistrationProcessor registration(JobHandlerProcessor handlers) {
        return new JobRegistrationProcessor(repository, new RecordingJobDispatchPort(), handlers, new SnowflakeIdGenerator(1, 1), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static AssistantFindingExplanationSubmitCommand command(String key, String type) {
        return new AssistantFindingExplanationSubmitCommand(key, type);
    }

    private static MemberPrincipal principal(long id, MemberRole role) {
        return new MemberPrincipal(id, role, "synthetic-token-id", NOW);
    }
}
