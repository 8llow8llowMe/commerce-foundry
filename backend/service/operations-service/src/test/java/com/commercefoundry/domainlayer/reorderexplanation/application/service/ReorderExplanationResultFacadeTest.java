package com.commercefoundry.domainlayer.reorderexplanation.application.service;

import static com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess.REORDER_EXPLANATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor.RegisteredJobHandler;
import com.commercefoundry.domainlayer.job.application.service.processor.ReorderExplanationJobVisibilityProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.presenter.ReorderExplanationResultPresenter;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationResultQuery;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationResultProcessor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class ReorderExplanationResultFacadeTest {

    private final ReorderExplanationResultProcessor results = mock(ReorderExplanationResultProcessor.class);
    private final ReorderExplanationJobVisibilityProcessor jobs = mock(ReorderExplanationJobVisibilityProcessor.class);
    private final JobHandlerProcessor handlers = mock(JobHandlerProcessor.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final ReorderExplanationResultFacade facade = new ReorderExplanationResultFacade(results, jobs, handlers,
        new ReorderExplanationResultPresenter(), transactions);
    private final ReorderExplanationResultQuery query = new ReorderExplanationResultQuery(List.of(1L), Instant.parse("2026-11-29T00:00:00.123456Z"), 7);

    @Test
    void disabledResultLookupOpensNoTransactionAndReadsNoResults() {
        given(handlers.find(REORDER_EXPLANATION)).willReturn(Optional.empty());

        var result = facade.find(query);

        assertThat(result.calculatedAt()).isEqualTo(query.calculatedAt().toString());
        assertThat(result.items()).isEmpty();
        verifyNoInteractions(results, jobs, transactions);
    }

    @Test
    void absentCandidatesSkipTheJobLookup() {
        given(handlers.find(REORDER_EXPLANATION)).willReturn(Optional.of(mock(RegisteredJobHandler.class)));
        given(transactions.getTransaction(any())).willReturn(new SimpleTransactionStatus());
        given(results.findCandidates(query)).willReturn(List.of());

        assertThat(facade.find(query).items()).isEmpty();
        verifyNoInteractions(jobs);
    }
}
