package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.DENIED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.GRANTED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.Explanation;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.Sentence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.SentenceCode;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Failure;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Task;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Tier;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantJobSourceFacade;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.support.AssistantFindingFixtures;
import com.commercefoundry.global.properties.AssistantFindingExplanationProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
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

/** 탐지 결과 설명 실행 — 모델을 부르기 전의 관문, 오류 코드, 결과 조립. 모델은 대역이다. */
class AssistantFindingExplanationJobProcessorTest {

    private static final long JOB_ID = 13L;
    private static final long REQUESTER = 7L;
    private static final Instant NOW = Instant.parse("2026-12-30T01:00:00.123456789Z");
    private static final AssistantFindingType TYPE = AssistantFindingType.UNRESOLVED_RETURN;
    private static final AssistantFindingOpenSnapshot SNAPSHOT = AssistantFindingFixtures.completed(new AssistantFindingOpenCounts(0, 3, 2), NOW.minusSeconds(600));

    private final AssistantJobSourceFacade source = mock(AssistantJobSourceFacade.class);
    private final AssistantSalesQuestionExecutionAccessPort access = mock(AssistantSalesQuestionExecutionAccessPort.class);
    private final AssistantModelPort model = mock(AssistantModelPort.class);
    private final JobExecution execution = mock(JobExecution.class);
    private final AssistantFindingExplanationStorageProcessor storage = new AssistantFindingExplanationStorageProcessor(JsonMapper.builder().build());

    @BeforeEach
    void setup() {
        when(execution.jobId()).thenReturn(JOB_ID);
        when(execution.payloadJson()).thenReturn("{\"v\":1,\"type\":\"UNRESOLVED_RETURN\"}");
        when(source.runningRequester(execution, "ASSISTANT_FINDING_EXPLANATION")).thenReturn(REQUESTER);
        when(access.checkReportRead(REQUESTER)).thenReturn(GRANTED);
        when(source.readOpenFindings(TYPE)).thenReturn(SNAPSHOT);
        when(model.classify(Task.SIMPLE_SUMMARY, JOB_ID)).thenReturn(Tier.ROUTINE);
    }

    @Test
    @DisplayName("요청자 · 권한 · 건수를 읽은 뒤 모델을 부르고, 필수 문장 뒤에 고른 문장을 고른 순서대로 둔다")
    void explainsWithServerSentencesInTheSelectedOrder() {
        when(model.selectFacts(any(), any(), any(), anyLong())).thenReturn(List.of("NEXT", "SEVERITY"));

        var explanation = executed(worker(true, true));

        assertThat(explanation.type()).isEqualTo(TYPE);
        assertThat(explanation.countedAt()).isEqualTo("2026-12-30T01:00:00.123456Z");
        assertThat(explanation.snapshot()).isEqualTo(SNAPSHOT);
        assertThat(explanation.sentences()).extracting(Sentence::code)
            .containsExactly(SentenceCode.COUNT, SentenceCode.RULE, SentenceCode.NEXT, SentenceCode.SEVERITY);
        assertThat(explanation.sentences().getFirst().text()).isEqualTo("확인이 필요한 ‘미처리 반품’ 탐지 결과는 5건입니다.");
        assertThat(explanation.sentences().getLast().text()).isEqualTo("심각도는 긴급 2건, 주의 3건입니다.");
        var order = inOrder(source, access, model);
        order.verify(source).runningRequester(execution, "ASSISTANT_FINDING_EXPLANATION");
        order.verify(access).checkReportRead(REQUESTER);
        order.verify(source).readOpenFindings(TYPE);
        order.verify(model).classify(Task.SIMPLE_SUMMARY, JOB_ID);
        order.verify(model).selectFacts(any(), any(), any(), anyLong());
        order.verifyNoMoreInteractions();
    }

    @ParameterizedTest(name = "모델 있음 {0} · 끝까지 탐지한 적 있음 {1}")
    @CsvSource({"true, true", "false, true", "true, false", "false, false"})
    @DisplayName("저장된 결과가 없으면 0건이든 아직 모르든 모델을 부르지 않고 필수 문장만으로 완료한다 — 모델이 없는 작업자에서도 같다")
    void explainsAnEmptyListWithoutTheModel(boolean modelPresent, boolean scanned) {
        var none = new AssistantFindingOpenCounts(0, 0, 0);
        when(source.readOpenFindings(TYPE)).thenReturn(scanned ? AssistantFindingFixtures.completed(none, NOW) : AssistantFindingOpenSnapshot.of(none, null));

        var explanation = executed(worker(true, modelPresent));

        assertThat(explanation.snapshot().countUnknown()).isEqualTo(!scanned);
        assertThat(explanation.sentences()).extracting(Sentence::code).containsExactly(SentenceCode.COUNT, SentenceCode.RULE);
        verifyNoInteractions(model);
    }

    @ParameterizedTest(name = "권한 {0} · 플래그 {1} · 탐지 켜짐 {2} · 모델 {3} → {4}")
    @CsvSource({
        "DENIED,      true,  true,  true,  ASSISTANT_SALES_ACCESS_DENIED,      false",
        "UNAVAILABLE, true,  true,  true,  ASSISTANT_SALES_ACCESS_UNAVAILABLE, true",
        "DENIED,      false, false, false, ASSISTANT_SALES_ACCESS_DENIED,      false",
        "GRANTED,     false, false, false, ASSISTANT_EXPLAIN_DISABLED,         false",
        "GRANTED,     true,  false, false, ASSISTANT_EXPLAIN_TYPE_DISABLED,    false"
    })
    @DisplayName("권한 → 플래그 → 탐지 켜짐 순서로 막고, 막히면 건수도 모델도 부르지 않는다")
    void stopsBeforeReadingCounts(String granted, boolean enabled, boolean typeEnabled, boolean modelPresent, String errorCode, boolean retryable) {
        when(access.checkReportRead(REQUESTER)).thenReturn("DENIED".equals(granted) ? DENIED : "GRANTED".equals(granted) ? GRANTED : UNAVAILABLE);

        assertFailure(worker(enabled, typeEnabled, modelPresent), errorCode, retryable);

        verify(source, never()).readOpenFindings(any());
        verifyNoInteractions(model);
    }

    @Test
    @DisplayName("확인할 건이 있는데 모델이 없으면 다른 작업자가 받도록 다시 시도한다")
    void retriesOnAWorkerWithoutTheModel() {
        assertFailure(worker(true, false), "ASSISTANT_EXPLAIN_MODEL_ABSENT", true);
    }

    @Test
    @DisplayName("권한 조회 · 건수 읽기가 예외로 끝나면 원문 없이 다시 시도하고, 읽을 수 없는 입력은 다시 시도하지 않는다")
    void hidesErrorTextAndRejectsUnreadableInput() {
        when(source.readOpenFindings(TYPE)).thenThrow(new DataAccessResourceFailureException("synthetic-private-sql"));
        var unreadable = assertFailure(worker(true, true), "ASSISTANT_EXPLAIN_SOURCE_UNAVAILABLE", true);
        assertThat(unreadable.getMessage()).isEqualTo("DataAccessResourceFailureException");
        assertThat(unreadable.getCause()).isNull();

        when(access.checkReportRead(REQUESTER)).thenThrow(new IllegalStateException("synthetic-private-auth-body"));
        assertThat(assertFailure(worker(true, true), "ASSISTANT_SALES_ACCESS_UNAVAILABLE", true).getMessage()).isNull();

        when(access.checkReportRead(anyLong())).thenReturn(GRANTED);
        when(execution.payloadJson()).thenReturn("{\"v\":1,\"type\":\"FUTURE_KIND\"}");
        assertFailure(worker(true, true), "ASSISTANT_EXPLAIN_PAYLOAD_INVALID", false);
        verifyNoInteractions(model);
    }

    @ParameterizedTest
    @EnumSource(Failure.Reason.class)
    @DisplayName("모델 실패는 고정 코드로만 남고, 문장을 대신 만들어 완료하지 않는다")
    void mapsModelFailures(Failure.Reason reason) {
        boolean retryable = reason == Failure.Reason.UNAVAILABLE;
        when(model.selectFacts(any(), any(), any(), anyLong())).thenThrow(new Failure(reason, retryable));

        assertFailure(worker(true, true), "ASSISTANT_AI_" + reason.name(), retryable);
    }

    @Test
    @DisplayName("실패 안내와 진행 문구는 운영자가 읽는 말이고 내부 이름을 쓰지 않는다. 모르는 코드는 null 이다")
    void explainsFailuresInPlainKorean() {
        var worker = worker(true, true);

        for (String code : List.of("ASSISTANT_SALES_ACCESS_DENIED", "ASSISTANT_SALES_ACCESS_UNAVAILABLE", "ASSISTANT_EXPLAIN_DISABLED",
            "ASSISTANT_EXPLAIN_MODEL_ABSENT", "ASSISTANT_EXPLAIN_TYPE_DISABLED", "ASSISTANT_EXPLAIN_SOURCE_UNAVAILABLE", "ASSISTANT_AI_BUDGET_EXCEEDED",
            "ASSISTANT_AI_UNAVAILABLE", "ASSISTANT_AI_INVALID_CLASSIFICATION", "ASSISTANT_AI_INVALID_SELECTION", "ASSISTANT_AI_REJECTED")) {
            assertThat(worker.failureNotice(code)).as(code).isNotBlank().doesNotContain("_", "null").endsWith(".");
        }
        // 키 · 설정 오류도 거절로 온다
        assertThat(worker.failureNotice("ASSISTANT_AI_REJECTED")).contains("계속되면 담당자에게 문의");
        assertThat(worker.failureNotice("HANDLER_ERROR")).isNull();
        assertThat(worker.failureNotice(null)).isNull();

        when(model.selectFacts(any(), any(), any(), anyLong())).thenReturn(List.of("UNIT"));
        worker.execute(execution);
        var messages = ArgumentCaptor.forClass(String.class);
        verify(execution, atLeastOnce()).checkpoint(anyInt(), messages.capture());
        assertThat(messages.getAllValues()).isNotEmpty().allSatisfy(message -> assertThat(message).doesNotContainPattern("[A-Za-z_]"));
    }

    private Explanation executed(AssistantFindingExplanationJobProcessor worker) {
        return storage.readExplanation(worker.execute(execution).resultJson()).orElseThrow();
    }

    private JobExecutionException assertFailure(AssistantFindingExplanationJobProcessor worker, String errorCode, boolean retryable) {
        var failure = catchThrowableOfType(JobExecutionException.class, () -> worker.execute(execution));
        assertThat(failure).isNotNull();
        assertThat(failure.getErrorCode()).isEqualTo(errorCode);
        assertThat(failure.isRetryable()).isEqualTo(retryable);
        return failure;
    }

    private AssistantFindingExplanationJobProcessor worker(boolean enabled, boolean modelPresent) {
        return worker(enabled, true, modelPresent);
    }

    private AssistantFindingExplanationJobProcessor worker(boolean enabled, boolean typeEnabled, boolean modelPresent) {
        var settings = AssistantFindingFixtures.enabled(typeEnabled ? EnumSet.of(TYPE) : EnumSet.complementOf(EnumSet.of(TYPE)));
        return new AssistantFindingExplanationJobProcessor(new AssistantFindingExplanationProperties(enabled), new AssistantFindingTypePolicy(settings), source, access,
            modelPresent ? Optional.of(new AssistantModelProcessor(model)) : Optional.empty(), new AssistantFindingExplanationFactProcessor(settings), storage,
            Clock.fixed(NOW, ZoneOffset.UTC));
    }
}
