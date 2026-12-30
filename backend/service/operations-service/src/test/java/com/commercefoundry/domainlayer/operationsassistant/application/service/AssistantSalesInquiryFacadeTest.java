package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.job.support.JobFixtures.handlers;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.properties;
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
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesInquiryResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantSalesInquiryAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.command.AssistantSalesInquirySubmitCommand;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionErrorCode;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.AssistantSalesQuestionException;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantModelProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryAnswerProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryJobProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryStorageProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryStorageProcessor.Input;
import com.commercefoundry.global.properties.AssistantSalesInquiryProperties;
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
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.json.JsonMapper;

/** 매출 문장 문의의 접수 규칙과 상태 표현. 작업 엔진의 등록 부품은 실물이고 저장소만 메모리다. 질문은 모두 가짜 문장이다. */
class AssistantSalesInquiryFacadeTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final Instant BEFORE_MIDNIGHT = Instant.parse("2026-11-30T14:59:59Z");
    private static final String KEY = "11f0a000-0000-4000-8000-000000000001";
    private static final String DEDUP = "assistant-sales-inquiry:7:" + KEY;
    private static final String QUESTION = "지난달 순매출 알려줘";
    private static final MemberPrincipal REQUESTER = principal(7L, MemberRole.MANAGER);
    private static final RetryPolicy RETRY = new RetryPolicy(Duration.ofSeconds(30), 2, Duration.ofMinutes(1), 0);

    private final Clock clock = mock(Clock.class);
    private final InMemoryJobRepositoryPort repository = new InMemoryJobRepositoryPort();
    private final RecordingJobDispatchPort signals = new RecordingJobDispatchPort();
    private final JobContextReadProcessor jobs = mock(JobContextReadProcessor.class);
    private final OperationsAdminAuditProcessor audit = mock(OperationsAdminAuditProcessor.class);
    private final AssistantSalesInquiryAnswerProcessor answers = new AssistantSalesInquiryAnswerProcessor();
    private final AssistantSalesInquiryStorageProcessor storage = new AssistantSalesInquiryStorageProcessor(JsonMapper.builder().build());
    private final AssistantSalesInquiryFacade facade = facade(true, true);

    @BeforeEach
    void setStoreTime() {
        at(BEFORE_MIDNIGHT);
        when(jobs.findById(anyLong())).thenAnswer(call -> repository.findById(call.getArgument(0)));
    }

    // ── 접수 ────────────────────────────────────────────────

    @Test
    @DisplayName("접수하면 정규화한 문장 · 매장 날짜 · 시간대를 작업 하나로 저장하고 문의 아이디로 감사한다")
    void storesTheNormalizedQuestionOnce() {
        var accepted = facade.submit(REQUESTER, command(KEY.toUpperCase(), "  지난달　순매출 알려줘 "));

        var job = active();
        assertThat(accepted.inquiryId()).isEqualTo(Long.toString(job.id()));
        assertThat(accepted.replayed()).isFalse();
        assertThat(job.type()).isEqualTo("ASSISTANT_SALES_INQUIRY");
        assertThat(job.requestedByMemberId()).isEqualTo(7L);
        assertThat(storage.readInput(job.payloadJson())).contains(new Input(QUESTION, LocalDate.of(2026, 11, 30), ZONE));
        verify(audit).assistantSalesInquirySubmitted(7L, job.id(), true);
        verifyNoMoreInteractions(audit);
    }

    @Test
    @DisplayName("같은 키 · 같은 문장은 자정을 넘겨도 진행 중인 문의를 돌려주고, 문장이 다르면 아이디 없이 409 다")
    void replaysTheSameQuestionAcrossMidnightAndRejectsAnother() {
        String id = facade.submit(REQUESTER, command(KEY, QUESTION)).inquiryId();
        at(BEFORE_MIDNIGHT.plusSeconds(1));

        var replayed = facade.submit(REQUESTER, command(KEY, QUESTION));
        assertThat(replayed.inquiryId()).isEqualTo(id);
        assertThat(replayed.replayed()).isTrue();
        assertThat(storage.readInput(active().payloadJson()).orElseThrow().askedOn()).isEqualTo("2026-11-30");
        verify(audit, times(2)).assistantSalesInquirySubmitted(7L, Long.parseLong(id), true);

        assertError(facade, command(KEY, "지난주 순매출 알려줘"), AssistantSalesQuestionErrorCode.REQUEST_CONFLICT);
        verify(audit).assistantSalesInquirySubmitted(7L, null, false);
    }

    @Test
    @DisplayName("다른 운영자의 같은 키는 따로 접수하고, 끝난 문의의 키는 새 문의가 된다")
    void scopesTheKeyToTheRequesterAndTheActiveInquiry() {
        String first = facade.submit(REQUESTER, command(KEY, QUESTION)).inquiryId();
        String other = facade.submit(principal(8L, MemberRole.OWNER), command(KEY, QUESTION)).inquiryId();
        var job = repository.get(Long.parseLong(first));
        repository.overwrite(job.claim("worker", BEFORE_MIDNIGHT, Duration.ofMinutes(1)).succeed("{}", BEFORE_MIDNIGHT));

        var again = facade.submit(REQUESTER, command(KEY, "지난주 순매출 알려줘"));

        assertThat(again.replayed()).isFalse();
        assertThat(again.inquiryId()).isNotEqualTo(first).isNotEqualTo(other);
    }

    @Test
    @DisplayName("동시 등록에서 지면 이긴 문의를 돌려준다")
    void joinsTheWinnerOfAConcurrentRegistration() {
        String payload = storage.writeInput(new Input(QUESTION, LocalDate.of(2026, 11, 30), ZONE));
        repository.loseNextInsertTo(Job.register(81L, "ASSISTANT_SALES_INQUIRY", payload, DEDUP, 7L, 0, BEFORE_MIDNIGHT, 2));

        var joined = facade.submit(REQUESTER, command(KEY, QUESTION));

        assertThat(joined.inquiryId()).isEqualTo("81");
        assertThat(joined.replayed()).isTrue();
        verify(audit).assistantSalesInquirySubmitted(7L, 81L, true);
    }

    @Test
    @DisplayName("권한이 가장 먼저이고, 플래그가 꺼졌거나 모델이 없으면 입력을 보기 전에 503 이며 실패로 감사한다")
    void checksPermissionThenAvailabilityBeforeInput() {
        var invalid = command(null, null);
        for (MemberPrincipal denied : new MemberPrincipal[] {null, principal(7L, MemberRole.STAFF), principal(7L, MemberRole.CUSTOMER)}) {
            assertThatThrownBy(() -> facade(false, false).submit(denied, invalid)).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> facade.get(denied, "bad")).isInstanceOf(AccessDeniedException.class);
        }
        verifyNoInteractions(audit, jobs);

        assertError(facade(false, true), invalid, AssistantSalesQuestionErrorCode.SUBMISSION_UNAVAILABLE);
        assertError(facade(true, false), command(KEY, QUESTION), AssistantSalesQuestionErrorCode.SUBMISSION_UNAVAILABLE);
        verify(audit, times(2)).assistantSalesInquirySubmitted(7L, null, false);
        assertNothingRegistered();
    }

    @Test
    @DisplayName("요청 키 오류가 문장 오류보다 먼저이고, 형식 오류는 감사하지 않는다")
    void checksTheKeyBeforeTheText() {
        for (String key : new String[] {null, "", "not-a-uuid", "11f0a000000040008000000000000001", " " + KEY, "1-1-1-1-1"}) {
            assertError(facade, command(key, null), AssistantSalesQuestionErrorCode.INVALID_REQUEST_KEY);
        }
        assertNothingRegistered();
        verifyNoInteractions(audit);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "　", "어제\n매출", "어제\t매출", "어제 매출\u0000", "어제\u200B매출", "어제\u202E매출", "어제\u2028매출", "어제 매출\uD83D"})
    @DisplayName("빈 문장 · 줄바꿈 · 제어 문자 · 보이지 않는 문자 · 짝 없는 서로게이트는 105 다")
    void rejectsUnprintableText(String question) {
        assertError(facade, command(KEY, question), AssistantSalesQuestionErrorCode.INVALID_INQUIRY_TEXT);
        assertNothingRegistered();
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("문장은 정규화한 뒤 200자(코드 포인트)까지다")
    void limitsTheTextToTwoHundredCodePoints() {
        assertError(facade, command(KEY, "가".repeat(201)), AssistantSalesQuestionErrorCode.INVALID_INQUIRY_TEXT);
        assertNothingRegistered();

        // 이모지는 char 2개지만 한 글자로 센다. 앞뒤 공백은 세지 않는다
        String longest = "가".repeat(199) + "\uD83D\uDCC8";
        facade.submit(REQUESTER, command(KEY, " " + longest + " "));
        assertThat(storage.readInput(active().payloadJson()).orElseThrow().question()).isEqualTo(longest);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "010-1234-5678 고객 매출", "０１０－１２３４－５６７８ 고객 매출", "synthetic@example.com 매출", "테헤란로 123 매장 매출",
        "신라별로 3 매장 매출", "카테고리별로 3개월 010-1234-5678 매출", "요일별로 3개월 매출",
        "금화달러로 3 매장 매출", "기준로 3 매장 매출", "달러로 010-1234-5678 매출",
        "주별로 12 매장 매출", "주별로 12-3 매장 매출", "테헤란로  123 매장 매출"
    })
    @DisplayName("마스커가 바꾸는 문장은 가려서 보내지 않고 106 으로 거절하며, 오류에 문장을 싣지 않는다")
    void rejectsPersonalDataLookalikes(String question) {
        var failure = assertError(facade, command(KEY, question), AssistantSalesQuestionErrorCode.PERSONAL_DATA_IN_INQUIRY);

        assertThat(failure.getMessage()).doesNotContain(question).isEqualTo(AssistantSalesQuestionErrorCode.PERSONAL_DATA_IN_INQUIRY.getMessage());
        assertNothingRegistered();
        verifyNoInteractions(audit);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
        "카테고리별로 3개월 매출, 카테고리별 3개월 매출",
        "상품별로 5개만 11월 매출, 상품별 5개만 11월 매출",
        "11월 매출을 채널별로 2개, 11월 매출을 채널별 2개",
        "날짜별로 7일 매출, 날짜별 7일 매출",
        "일별로 7일 매출, 일별 7일 매출",
        "주별로 4주 매출, 주별 4주 매출",
        "월별로 3개월 매출, 월별 3개월 매출",
        "통화별로 2개 매출, 통화별 2개 매출",
        "결제수단별로 3개 매출, 결제수단별 3개 매출",
        "카테고리별로3개월 매출, 카테고리별 3개월 매출",
        "지난달 많이 팔린 순으로 5개 보여줘, 지난달 많이 팔린 순 5개 보여줘",
        "지난달 상품 금액순으로 5개, 지난달 상품 금액순 5개",
        "지난달 매출 높은 순서대로 10개, 지난달 매출 높은 순서 10개",
        "지난달 주문 금액 기준으로 3개만, 지난달 주문 금액 기준 3개만",
        "달러로 11월 매출 알려줘, 달러 11월 매출 알려줘",
        "원화로 12월 순매출, 원화 12월 순매출",
        "지난달 달러로 순매출, 지난달 달러로 순매출",
        "달러로 2026-12-01부터 2026-12-07까지 매출, 달러 2026-12-01부터 2026-12-07까지 매출",
        "지난달   순매출, 지난달 순매출",
        "카테고리별로 지난달 매출, 카테고리별로 지난달 매출"
    })
    @DisplayName("정해진 말 뒤의 '별로 · 으로 · 대로 · 로 + 숫자'만 조사를 빼고 저장하고, 숫자가 없으면 그대로 둔다")
    void relaxesCommonParticlesBeforeTheMasker(String question, String stored) {
        String id = facade.submit(REQUESTER, command(KEY, question)).inquiryId();

        assertThat(storage.readInput(active().payloadJson()).orElseThrow().question()).isEqualTo(stored);
        // 바꾼 문장으로 대조한다 — 원래 문장과 바뀐 문장 모두 같은 문의다
        assertThat(facade.submit(REQUESTER, command(KEY, question)).inquiryId()).isEqualTo(id);
        assertThat(facade.submit(REQUESTER, command(KEY, stored)).inquiryId()).isEqualTo(id);
    }

    @Test
    @DisplayName("작업 엔진이 거절하면 예외를 그대로 올리고 실패로 감사한다")
    void auditsEngineRejectionsAsFailures() {
        var withoutHandler = registration(new JobHandlerProcessor(handlers(), properties()));
        var rejecting = facade(true, true, withoutHandler);

        assertThatThrownBy(() -> rejecting.submit(REQUESTER, command(KEY, QUESTION)))
            .isInstanceOfSatisfying(JobException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(JobErrorCode.UNKNOWN_JOB_TYPE));

        verify(audit).assistantSalesInquirySubmitted(7L, null, false);
        assertNothingRegistered();
    }

    // ── 조회 ────────────────────────────────────────────────

    @Test
    @DisplayName("없는 문의 · 다른 사람의 문의 · 다른 종류의 작업은 모두 같은 404 이고, 아이디 형식 오류는 작업을 읽지 않는다")
    void hidesInquiriesOfOthers() {
        repository.insert(job(1L, "ASSISTANT_SALES_INQUIRY", 8L));
        repository.insert(job(2L, "ASSISTANT_SALES_QUESTION", 7L));

        for (String id : new String[] {"1", "2", "3"}) {
            assertThat(catchThrowableOfType(AssistantSalesQuestionException.class, () -> facade.get(REQUESTER, id)).getErrorCode())
                .isEqualTo(AssistantSalesQuestionErrorCode.INQUIRY_NOT_FOUND);
        }
        verify(jobs, times(3)).findById(anyLong());
        for (String id : new String[] {"0", "-1", "01", "1.0", "abc", "9223372036854775808"}) {
            assertThat(catchThrowableOfType(AssistantSalesQuestionException.class, () -> facade.get(REQUESTER, id)).getErrorCode())
                .isEqualTo(AssistantSalesQuestionErrorCode.INVALID_QUESTION_ID);
        }
        verifyNoMoreInteractions(jobs);
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("작업 상태를 문의 상태로 옮기고, 실패 안내에 내부 코드 · 오류 원문을 싣지 않는다")
    void mapsJobStates() {
        var queued = job(1L, "ASSISTANT_SALES_INQUIRY", 7L);
        var running = queued.claim("worker", BEFORE_MIDNIGHT, Duration.ofMinutes(1));

        assertState(queued, "QUEUED", null);
        assertState(running, "RUNNING", null);
        assertState(queued.requestCancel(7L, BEFORE_MIDNIGHT), "CANCELLED", null);
        var retrying = running.fail("ASSISTANT_AI_UNAVAILABLE", "synthetic-private-error", true, BEFORE_MIDNIGHT, RETRY);
        assertThat(assertState(retrying, "RETRY_WAITING", null).retryScheduledAt()).isEqualTo(retrying.scheduledAt());
        assertState(running.fail("ASSISTANT_SALES_ACCESS_DENIED", "synthetic-private-error", false, BEFORE_MIDNIGHT, RETRY), "FAILED", "권한");
        assertState(running.fail("HANDLER_ERROR", "synthetic-private-error", false, BEFORE_MIDNIGHT, RETRY), "FAILED",
            AssistantSalesInquiryFacade.NOTICE_FAILED);
        assertState(running.fail(Job.LEASE_EXPIRED, "synthetic-private-error", false, BEFORE_MIDNIGHT, RETRY), "LEASE_EXPIRED", null);
    }

    @Test
    @DisplayName("저장 결과가 약속한 형식이 아니면 답을 만들지 않고 비워 둔다")
    void returnsNoAnswerForUnreadableResults() {
        var running = job(1L, "ASSISTANT_SALES_INQUIRY", 7L).claim("worker", BEFORE_MIDNIGHT, Duration.ofMinutes(1));

        for (String result : new String[] {null, "{\"v\":2,\"answer\":{}}", "[\"period-total\"]"}) {
            assertThat(assertState(running.succeed(result, BEFORE_MIDNIGHT), "SUCCEEDED", null).answer()).isNull();
        }
    }

    @Test
    @DisplayName("접수를 꺼도 이미 접수한 문의는 조회된다")
    void readsWhileSubmissionIsOff() {
        String id = facade.submit(REQUESTER, command(KEY, QUESTION)).inquiryId();

        assertThat(facade(false, false).get(REQUESTER, id).inquiryId()).isEqualTo(id);
    }

    @Test
    @DisplayName("저장소 오류는 접수 실패로 감사하고 그대로 올린다. 질문 문장은 명령의 toString 에도 없다")
    void propagatesStorageFailures() {
        var failing = mock(JobRegistrationProcessor.class);
        when(failing.register(any())).thenThrow(new DataAccessResourceFailureException("synthetic"));

        assertThatThrownBy(() -> facade(true, true, failing).submit(REQUESTER, command(KEY, QUESTION))).isInstanceOf(DataAccessResourceFailureException.class);

        verify(audit).assistantSalesInquirySubmitted(7L, null, false);
        assertThat(command(KEY, QUESTION).toString()).doesNotContain(QUESTION);
    }

    private AssistantSalesInquiryResponse assertState(Job job, String state, String notice) {
        when(jobs.findById(1L)).thenReturn(Optional.of(job));
        var response = facade.get(REQUESTER, "1");
        assertThat(response.status().code()).isEqualTo(state);
        if (notice == null) {
            assertThat(response.failureNotice()).isNull();
        } else {
            assertThat(response.failureNotice()).contains(notice);
        }
        assertThat(response.toString()).doesNotContain("synthetic-private-error", "ASSISTANT_", "HANDLER_ERROR", QUESTION);
        return response;
    }

    private AssistantSalesQuestionException assertError(
        AssistantSalesInquiryFacade target, AssistantSalesInquirySubmitCommand command, AssistantSalesQuestionErrorCode code
    ) {
        var failure = catchThrowableOfType(AssistantSalesQuestionException.class, () -> target.submit(REQUESTER, command));
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(code);
        return failure;
    }

    private void assertNothingRegistered() {
        assertThat(repository.findActiveByDedupKey("ASSISTANT_SALES_INQUIRY", DEDUP)).isEmpty();
    }

    private Job active() {
        return repository.findActiveByDedupKey("ASSISTANT_SALES_INQUIRY", DEDUP).orElseThrow();
    }

    private void at(Instant instant) {
        when(clock.withZone(ZONE)).thenReturn(Clock.fixed(instant, ZONE));
    }

    private Job job(long id, String type, long requester) {
        return Job.register(id, type, storage.writeInput(new Input(QUESTION, LocalDate.of(2026, 11, 30), ZONE)), "key-" + id, requester, 0, BEFORE_MIDNIGHT, 2);
    }

    private AssistantSalesInquiryFacade facade(boolean enabled, boolean modelPresent) {
        return facade(enabled, modelPresent, registration(new JobHandlerProcessor(handlers(handler(enabled, modelPresent)), properties())));
    }

    private AssistantSalesInquiryFacade facade(boolean enabled, boolean modelPresent, JobRegistrationProcessor registration) {
        return new AssistantSalesInquiryFacade(new AssistantSalesInquiryProperties(enabled), new SalesReportProperties(false, ZONE, null, false), clock,
            handler(enabled, modelPresent), answers, storage, new JobConcurrentRegistrationProcessor(registration), jobs, new AssistantSalesInquiryAdminPresenter(), audit);
    }

    private AssistantSalesInquiryJobProcessor handler(boolean enabled, boolean modelPresent) {
        return new AssistantSalesInquiryJobProcessor(new AssistantSalesInquiryProperties(enabled), mock(AssistantJobSourceFacade.class),
            mock(AssistantSalesQuestionExecutionAccessPort.class),
            modelPresent ? Optional.of(new AssistantModelProcessor(mock(AssistantModelPort.class))) : Optional.empty(), answers, storage);
    }

    private JobRegistrationProcessor registration(JobHandlerProcessor handlers) {
        return new JobRegistrationProcessor(repository, signals, handlers, new SnowflakeIdGenerator(1, 1), Clock.fixed(BEFORE_MIDNIGHT, ZoneOffset.UTC));
    }

    private static AssistantSalesInquirySubmitCommand command(String key, String question) {
        return new AssistantSalesInquirySubmitCommand(key, question);
    }

    private static MemberPrincipal principal(long id, MemberRole role) {
        return new MemberPrincipal(id, role, "synthetic-token-id", BEFORE_MIDNIGHT);
    }
}
