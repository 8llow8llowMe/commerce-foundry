package com.commercefoundry.domainlayer.reorderexplanation.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.ReorderExplanationJobVisibilityProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationResultResponse;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.presenter.ReorderExplanationResultPresenter;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationResultQuery;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.in.ReorderExplanationResultInternalUseCase;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationResultProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationResultCandidate;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ReorderExplanationResultFacade implements ReorderExplanationResultInternalUseCase {

    private final ReorderExplanationResultProcessor results;
    private final ReorderExplanationJobVisibilityProcessor jobs;
    private final JobHandlerProcessor handlers;
    private final ReorderExplanationResultPresenter presenter;
    private final TransactionTemplate read;

    public ReorderExplanationResultFacade(ReorderExplanationResultProcessor results, ReorderExplanationJobVisibilityProcessor jobs,
                                          JobHandlerProcessor handlers, ReorderExplanationResultPresenter presenter, PlatformTransactionManager transactions) {
        this.results = results;
        this.jobs = jobs;
        this.handlers = handlers;
        this.presenter = presenter;
        read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.setTimeout(2);
    }

    @Override
    public ReorderExplanationResultResponse find(ReorderExplanationResultQuery query) {
        if (handlers.find(JobRequesterAccess.REORDER_EXPLANATION).isEmpty()) {
            return presenter.present(query.calculatedAt(), List.of());
        }
        var visible = read.execute(status -> findVisible(query));
        return presenter.present(query.calculatedAt(), visible);
    }

    private List<ReorderExplanationResultCandidate> findVisible(ReorderExplanationResultQuery query) {
        var candidates = results.findCandidates(query);
        if (candidates.isEmpty()) {
            return candidates;
        }
        var jobIds = candidates.stream().map(ReorderExplanationResultCandidate::jobId).toList();
        var visibleJobIds = jobs.findVisibleJobIds(jobIds, query.requestedByMemberId());
        return candidates.stream().filter(candidate -> visibleJobIds.contains(candidate.jobId())).toList();
    }
}
