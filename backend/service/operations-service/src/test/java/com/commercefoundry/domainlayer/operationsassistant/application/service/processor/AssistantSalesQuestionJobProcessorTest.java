package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.DENIED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.GRANTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.SourceJobStatus;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Fact;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Failure;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Task;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Tier;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionSourceFacade;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AssistantSalesQuestionJobProcessorTest {

    private final AssistantSalesQuestionSourceFacade source = mock(AssistantSalesQuestionSourceFacade.class);
    private final AssistantSalesQuestionExecutionAccessPort access = mock(AssistantSalesQuestionExecutionAccessPort.class);
    private final AssistantModelPort model = mock(AssistantModelPort.class);
    private final JobExecution execution = mock(JobExecution.class);

    @BeforeEach
    void setup() {
        when(source.executionRequester(execution)).thenReturn(7L);
        when(execution.jobId()).thenReturn(13L);
    }

    @Test
    void permissionDenialStopsBeforeClassification() {
        when(access.checkReportRead(7L)).thenReturn(DENIED);
        when(source.observeQuestion(execution, 7L, DENIED)).thenThrow(new JobExecutionException("ASSISTANT_SALES_ACCESS_DENIED", false));

        assertThatThrownBy(() -> worker(true).execute(execution)).isInstanceOfSatisfying(JobExecutionException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo("ASSISTANT_SALES_ACCESS_DENIED"));
        verifyNoInteractions(model);
    }

    @Test
    void disabledModelAndUnverifiedEvidencePreserveExistingOutcome() {
        observed(new AssistantSalesQuestionEvidence(Status.AVAILABLE, CurrencyCode.KRW, Source.job(21), List.of(), 1200L));
        assertThat(worker(false).execute(execution).resultJson()).isNull();

        observed(AssistantSalesQuestionEvidence.unavailable(Status.SOURCE_REPORT_UNVERIFIED, CurrencyCode.KRW, Source.job(21)));
        assertThat(worker(true).execute(execution).resultJson()).isNull();
        verifyNoInteractions(model);
    }

    @Test
    void verifiedEvidenceRunsAfterAccessAndOnlyStoresSelectedFactIds() {
        observed(new AssistantSalesQuestionEvidence(Status.AVAILABLE, CurrencyCode.KRW, Source.job(21), List.of(), 1200L));
        var facts = List.of(new Fact("period-total", "KRW 1,200"));
        when(model.classify(Task.NET_SALES, 13L)).thenReturn(Tier.FINANCIAL);
        when(model.selectFacts(Task.NET_SALES, Tier.FINANCIAL, facts, 13L)).thenReturn(List.of("period-total"));

        assertThat(worker(true).execute(execution).resultJson()).isEqualTo("[\"period-total\"]");

        var order = inOrder(source, access, model);
        order.verify(source).executionRequester(execution);
        order.verify(access).checkReportRead(7L);
        order.verify(source).observeQuestion(execution, 7L, GRANTED);
        order.verify(model).classify(Task.NET_SALES, 13L);
        order.verify(model).selectFacts(Task.NET_SALES, Tier.FINANCIAL, facts, 13L);
        order.verifyNoMoreInteractions();
    }

    @Test
    void leaseLossAfterClassificationStopsBeforeFinancialDispatch() {
        observed(new AssistantSalesQuestionEvidence(Status.AVAILABLE, CurrencyCode.KRW, Source.job(21), List.of(), 1200L));
        when(model.classify(Task.NET_SALES, 13L)).thenReturn(Tier.FINANCIAL);
        doThrow(new JobCancelledException(JobCancelledException.Reason.LEASE_LOST))
            .when(execution).checkpoint(70, "운영 비서 작업 분류를 확인했습니다.");

        assertThatThrownBy(() -> worker(true).execute(execution)).isInstanceOf(JobCancelledException.class);

        var order = inOrder(model);
        order.verify(model).classify(Task.NET_SALES, 13L);
        order.verifyNoMoreInteractions();
    }

    @Test
    void exceededFinancialBudgetFailsWithoutDowngradeOrRetry() {
        observed(new AssistantSalesQuestionEvidence(Status.AVAILABLE, CurrencyCode.KRW, Source.job(21), List.of(), 1200L));
        var facts = List.of(new Fact("period-total", "KRW 1,200"));
        when(model.classify(Task.NET_SALES, 13L)).thenReturn(Tier.FINANCIAL);
        when(model.selectFacts(Task.NET_SALES, Tier.FINANCIAL, facts, 13L)).thenThrow(new Failure(Failure.Reason.BUDGET_EXCEEDED, false));

        assertThatThrownBy(() -> worker(true).execute(execution)).isInstanceOfSatisfying(JobExecutionException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo("ASSISTANT_AI_BUDGET_EXCEEDED");
            assertThat(failure.isRetryable()).isFalse();
        });
        var order = inOrder(model);
        order.verify(model).classify(Task.NET_SALES, 13L);
        order.verify(model).selectFacts(Task.NET_SALES, Tier.FINANCIAL, facts, 13L);
        order.verifyNoMoreInteractions();
    }

    private void observed(AssistantSalesQuestionEvidence evidence) {
        when(access.checkReportRead(7L)).thenReturn(GRANTED);
        when(source.observeQuestion(execution, 7L, GRANTED)).thenReturn(new AssistantSalesAnswerView(null, SourceJobStatus.SUCCEEDED, null, evidence));
    }

    private AssistantSalesQuestionJobProcessor worker(boolean modelEnabled) {
        var processor = modelEnabled ? Optional.of(new AssistantModelProcessor(model)) : Optional.<AssistantModelProcessor>empty();
        return new AssistantSalesQuestionJobProcessor(source, access, processor, JsonMapper.builder().build());
    }
}
