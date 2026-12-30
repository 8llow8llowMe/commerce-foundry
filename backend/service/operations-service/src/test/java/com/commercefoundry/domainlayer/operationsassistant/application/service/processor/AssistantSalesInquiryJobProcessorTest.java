package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.DENIED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.GRANTED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Answer;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Evidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.Kind;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesInquiryResultView.UnsupportedReason;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Failure;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantJobSourceFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesInquiryStorageProcessor.Input;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesInquiryInterpretation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesInquiryInterpretation.Period;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesInquiryInterpretation.Tool;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals.CurrencyTotal;
import com.commercefoundry.global.properties.AssistantSalesInquiryProperties;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.json.JsonMapper;

/** 매출 문장 문의 실행 — 모델을 부르기 전의 관문, 오류 코드, 읽는 범위. 모델은 대역이다. */
class AssistantSalesInquiryJobProcessorTest {

    private static final long JOB_ID = 13L;
    private static final long REQUESTER = 7L;
    private static final String QUESTION = "합성 질문 지난달 순매출";
    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final LocalDate ASKED_ON = LocalDate.of(2026, 12, 30);

    private final AssistantJobSourceFacade source = mock(AssistantJobSourceFacade.class);
    private final AssistantSalesQuestionExecutionAccessPort access = mock(AssistantSalesQuestionExecutionAccessPort.class);
    private final AssistantModelPort model = mock(AssistantModelPort.class);
    private final JobExecution execution = mock(JobExecution.class);
    private final AssistantSalesInquiryStorageProcessor storage = new AssistantSalesInquiryStorageProcessor(JsonMapper.builder().build());

    @BeforeEach
    void setup() {
        when(execution.jobId()).thenReturn(JOB_ID);
        when(execution.payloadJson()).thenReturn(storage.writeInput(new Input(QUESTION, ASKED_ON, ZONE)));
        when(source.runningRequester(execution, "ASSISTANT_SALES_INQUIRY")).thenReturn(REQUESTER);
        when(access.checkReportRead(REQUESTER)).thenReturn(GRANTED);
    }

    @Test
    @DisplayName("요청자 · 권한을 확인하고 해석한 뒤, 해석한 기간만 읽어 서버의 숫자로 답한다")
    void answersWithServerNumbersAfterInterpretation() {
        interpretAs(interpretation(Tool.NET_SALES, Period.LAST_MONTH, null, null));
        when(source.readSalesTotals(any(), any(), any())).thenReturn(new SalesRangeTotals(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30),
            List.of(new CurrencyTotal(CurrencyCode.KRW, 12_000, 2, List.of(), List.of())), List.of(), List.of()));

        var answer = storage.readAnswer(worker(true, true).execute(execution).resultJson()).orElseThrow();

        assertThat(answer.kind()).isEqualTo(Kind.NET_SALES);
        assertThat(answer.evidence()).isEqualTo(Evidence.AVAILABLE);
        assertThat(answer.currencies().getFirst().netSales()).isEqualTo(12_000L);
        var order = inOrder(source, access, model);
        order.verify(source).runningRequester(execution, "ASSISTANT_SALES_INQUIRY");
        order.verify(access).checkReportRead(REQUESTER);
        order.verify(model).interpretSalesQuestion(QUESTION, ASKED_ON, JOB_ID);
        order.verify(source).readSalesTotals(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), ZONE);
        order.verifyNoMoreInteractions();
    }

    @Test
    @DisplayName("답할 수 없는 질문은 완료로 끝나고 매출을 읽지 않는다 — 모델이 400일 범위를 돌려줘도 같다")
    void readsNoSalesForUnsupportedQuestions() {
        interpretAs(new AssistantSalesInquiryInterpretation(Tool.UNSUPPORTED, AssistantSalesInquiryInterpretation.UnsupportedReason.CHANNEL,
            Period.LAST_MONTH, null, null, null));
        assertThat(executed().unsupportedReason()).isEqualTo(UnsupportedReason.CHANNEL);

        interpretAs(interpretation(Tool.TOP_PRODUCTS, Period.DATE_RANGE, LocalDate.of(2025, 1, 1), LocalDate.of(2026, 2, 4)));
        assertThat(executed().unsupportedReason()).isEqualTo(UnsupportedReason.PERIOD_TOO_LONG);

        verify(source, never()).readSalesTotals(any(), any(), any());
    }

    @ParameterizedTest(name = "권한 {0} · 플래그 {1} · 모델 {2} → {3}")
    @CsvSource({
        "DENIED,      true,  true,  ASSISTANT_SALES_ACCESS_DENIED,      false",
        "UNAVAILABLE, true,  true,  ASSISTANT_SALES_ACCESS_UNAVAILABLE, true",
        "DENIED,      false, false, ASSISTANT_SALES_ACCESS_DENIED,      false",
        "GRANTED,     false, true,  ASSISTANT_INQUIRY_DISABLED,         false",
        "GRANTED,     true,  false, ASSISTANT_INQUIRY_MODEL_ABSENT,     true"
    })
    @DisplayName("권한 → 플래그 → 모델 유무 순서로 막고, 막히면 모델도 매출도 부르지 않는다")
    void stopsBeforeTheModel(String granted, boolean enabled, boolean modelPresent, String errorCode, boolean retryable) {
        when(access.checkReportRead(REQUESTER)).thenReturn("DENIED".equals(granted) ? DENIED : "GRANTED".equals(granted) ? GRANTED : UNAVAILABLE);

        assertFailure(worker(enabled, modelPresent), errorCode, retryable);

        verifyNoInteractions(model);
        verify(source, never()).readSalesTotals(any(), any(), any());
    }

    @Test
    @DisplayName("권한 조회가 예외로 끝나면 원문을 남기지 않고 다시 시도하고, 읽을 수 없는 입력은 다시 시도하지 않는다")
    void hidesAccessErrorsAndRejectsUnreadableInput() {
        when(access.checkReportRead(REQUESTER)).thenThrow(new IllegalStateException("synthetic-private-auth-body"));
        assertThat(assertFailure(worker(true, true), "ASSISTANT_SALES_ACCESS_UNAVAILABLE", true).getMessage()).isNull();

        when(access.checkReportRead(anyLong())).thenReturn(GRANTED);
        when(execution.payloadJson()).thenReturn("{\"v\":2}");
        var worker = worker(true, true);
        assertFailure(worker, "ASSISTANT_INQUIRY_PAYLOAD_INVALID", false);
        verifyNoInteractions(model);
    }

    @ParameterizedTest
    @EnumSource(Failure.Reason.class)
    @DisplayName("모델 실패는 고정 코드로만 남고 매출을 읽지 않는다")
    void mapsModelFailures(Failure.Reason reason) {
        boolean retryable = reason == Failure.Reason.UNAVAILABLE;
        when(model.interpretSalesQuestion(anyString(), any(), anyLong())).thenThrow(new Failure(reason, retryable));

        assertFailure(worker(true, true), "ASSISTANT_AI_" + reason.name(), retryable);

        verify(source, never()).readSalesTotals(any(), any(), any());
    }

    @Test
    @DisplayName("매출을 읽지 못하면 원문 없이 다시 시도하고, 진행 문구에는 질문이 없다")
    void retriesWhenSalesCannotBeReadWithoutLeakingTheQuestion() {
        interpretAs(interpretation(Tool.NET_SALES, Period.YESTERDAY, null, null));
        when(source.readSalesTotals(any(), any(), any())).thenThrow(new DataAccessResourceFailureException("synthetic-private-sql"));

        var failure = assertFailure(worker(true, true), "ASSISTANT_INQUIRY_SOURCE_UNAVAILABLE", true);

        assertThat(failure.getMessage()).isEqualTo("DataAccessResourceFailureException");
        assertThat(failure.getCause()).isNull();
        var messages = ArgumentCaptor.forClass(String.class);
        verify(execution, atLeastOnce()).checkpoint(anyInt(), messages.capture());
        assertThat(messages.getAllValues()).isNotEmpty().allSatisfy(message -> assertThat(message).doesNotContain("합성", "순매출"));
    }

    @Test
    @DisplayName("실패 안내는 운영자가 읽는 말이고 내부 코드를 쓰지 않는다. 모르는 코드는 null 이다")
    void explainsFailuresInPlainKorean() {
        var worker = worker(true, true);

        for (String code : List.of("ASSISTANT_SALES_ACCESS_DENIED", "ASSISTANT_SALES_ACCESS_UNAVAILABLE", "ASSISTANT_INQUIRY_DISABLED",
            "ASSISTANT_INQUIRY_MODEL_ABSENT", "ASSISTANT_INQUIRY_SOURCE_UNAVAILABLE", "ASSISTANT_AI_BUDGET_EXCEEDED", "ASSISTANT_AI_UNAVAILABLE",
            "ASSISTANT_AI_INVALID_INTERPRETATION", "ASSISTANT_AI_REJECTED")) {
            assertThat(worker.failureNotice(code)).as(code).isNotBlank().doesNotContain("_", "null");
        }
        assertThat(worker.failureNotice("HANDLER_ERROR")).isNull();
        assertThat(worker.failureNotice(null)).isNull();
    }

    private Answer executed() {
        return storage.readAnswer(worker(true, true).execute(execution).resultJson()).orElseThrow();
    }

    private void interpretAs(AssistantSalesInquiryInterpretation interpretation) {
        when(model.interpretSalesQuestion(QUESTION, ASKED_ON, JOB_ID)).thenReturn(interpretation);
    }

    private JobExecutionException assertFailure(AssistantSalesInquiryJobProcessor worker, String errorCode, boolean retryable) {
        var failure = catchThrowableOfType(JobExecutionException.class, () -> worker.execute(execution));
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(errorCode);
        assertThat(failure.isRetryable()).isEqualTo(retryable);
        assertThat(String.valueOf(failure.getMessage())).doesNotContain(QUESTION);
        return failure;
    }

    private static AssistantSalesInquiryInterpretation interpretation(Tool tool, Period period, LocalDate start, LocalDate end) {
        return new AssistantSalesInquiryInterpretation(tool, AssistantSalesInquiryInterpretation.UnsupportedReason.NONE, period, start, end, null);
    }

    private AssistantSalesInquiryJobProcessor worker(boolean enabled, boolean modelPresent) {
        return new AssistantSalesInquiryJobProcessor(new AssistantSalesInquiryProperties(enabled), source, access,
            modelPresent ? Optional.of(new AssistantModelProcessor(model)) : Optional.empty(), new AssistantSalesInquiryAnswerProcessor(), storage);
    }
}
