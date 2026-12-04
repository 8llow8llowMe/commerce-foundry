package com.commercefoundry.domainlayer.reorderexplanation.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationRegistrationResponse;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.presenter.ReorderExplanationInternalPresenter;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationRegistrationCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationErrorCode;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationException;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationInputConflictException;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.in.ReorderExplanationRegistrationUseCase;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationRegistrationProcessor;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ReorderExplanationRegistrationFacade implements ReorderExplanationRegistrationUseCase {

    private final ReorderExplanationRegistrationProcessor receipts;
    private final JobRegistrationProcessor jobs;
    private final JobHandlerProcessor handlers;
    private final ReorderExplanationInternalPresenter presenter;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    public ReorderExplanationRegistrationFacade(ReorderExplanationRegistrationProcessor receipts, JobRegistrationProcessor jobs,
                                                 JobHandlerProcessor handlers, ReorderExplanationInternalPresenter presenter,
                                                 PlatformTransactionManager transactions) {
        this.receipts = receipts;
        this.jobs = jobs;
        this.handlers = handlers;
        this.presenter = presenter;
        read = transaction(transactions, true);
        write = transaction(transactions, false);
    }

    /** Product 조회는 트랜잭션 밖에서 하고, 커밋된 영수증은 기능 게이트와 무관하게 먼저 재생한다. */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ReorderExplanationRegistrationResponse register(ReorderExplanationRegistrationCommand command) {
        var existing = findReceipt(command);
        if (existing.isPresent()) {
            return presenter.registration(existing.get());
        }
        if (handlers.find(JobRequesterAccess.REORDER_EXPLANATION).isEmpty()) {
            throw unavailable();
        }
        Facts facts;
        try {
            facts = receipts.loadSnapshot(command);
        } catch (ReorderExplanationException snapshotFailure) {
            // 조회 중 다른 요청이 먼저 확정한 영수증은 스냅숏이 이후 바뀌어도 재생한다.
            return presenter.registration(findReceipt(command).orElseThrow(() -> snapshotFailure));
        }
        return presenter.registration(registerWithReceipt(command, facts));
    }

    private long registerWithReceipt(ReorderExplanationRegistrationCommand command, Facts facts) {
        try {
            Long jobId = write.execute(status -> receipts.replay(command).orElseGet(() -> {
                var registration = jobs.register(receipts.prepare(command, facts));
                if (!registration.created()) {
                    // 활성 작업이 있다는 사실만으로 입력이나 영수증을 소급해 묶을 수 없다.
                    status.setRollbackOnly();
                    return null;
                }
                receipts.record(command, registration.job().id());
                return registration.job().id();
            }));
            if (jobId != null) {
                return jobId;
            }
        } catch (ReorderExplanationInputConflictException conflict) {
            throw new ReorderExplanationException(ReorderExplanationErrorCode.INPUT_CONFLICT);
        } catch (ReorderExplanationException failure) {
            throw failure;
        } catch (RuntimeException failedWrite) {
            // 중복 키나 커밋 오류가 났으면 쓰기 종료 뒤 별도 트랜잭션으로 확인한다.
        }
        return findReceipt(command).orElseThrow(ReorderExplanationRegistrationFacade::unavailable);
    }

    private Optional<Long> findReceipt(ReorderExplanationRegistrationCommand command) {
        try {
            return Objects.requireNonNull(read.execute(status -> receipts.replay(command)));
        } catch (ReorderExplanationException conflict) {
            throw conflict;
        } catch (RuntimeException failure) {
            throw unavailable();
        }
    }

    private static TransactionTemplate transaction(PlatformTransactionManager manager, boolean readOnly) {
        var template = new TransactionTemplate(manager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setReadOnly(readOnly);
        template.setTimeout(5);
        return template;
    }

    private static ReorderExplanationException unavailable() {
        return new ReorderExplanationException(ReorderExplanationErrorCode.UNAVAILABLE);
    }
}
