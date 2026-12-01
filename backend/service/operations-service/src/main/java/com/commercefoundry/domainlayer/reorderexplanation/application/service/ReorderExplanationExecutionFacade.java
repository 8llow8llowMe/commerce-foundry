package com.commercefoundry.domainlayer.reorderexplanation.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationJobFailure;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationExecutionStoreProcessor;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationExecutionStoreProcessor.DuplicateReservation;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution.Result;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import java.time.Clock;
import java.util.UUID;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** provider를 부르기 전에 예약을 독립 커밋한다. 실패한 UNIQUE 트랜잭션 밖에서 승자를 읽는다. */
public class ReorderExplanationExecutionFacade {

    private final JobContextReadProcessor jobs;
    private final ReorderExplanationExecutionStoreProcessor store;
    private final Clock clock;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    public ReorderExplanationExecutionFacade(JobContextReadProcessor jobs, ReorderExplanationExecutionStoreProcessor store,
                                             Clock clock, PlatformTransactionManager transactions) {
        this.jobs = jobs;
        this.store = store;
        this.clock = clock;
        this.read = template(transactions, true);
        this.write = template(transactions, false);
    }

    public ReorderExplanationInput readInput(JobExecution execution, Key key) {
        return read.execute(status -> {
            Job job = jobs.findById(execution.jobId()).filter(current -> isCurrent(current, execution))
                .orElseThrow(ReorderExplanationJobFailure.INPUT_INVALID::failure);
            return store.findInput(key).filter(input -> input.requestedByMemberId() == job.requestedByMemberId())
                .orElseThrow(ReorderExplanationJobFailure.INPUT_INVALID::failure);
        });
    }

    private boolean isCurrent(Job job, JobExecution execution) {
        return JobRequesterAccess.REORDER_EXPLANATION.equals(job.type()) && job.type().equals(execution.type())
            && job.status() == JobStatus.RUNNING && job.attempt() == execution.attempt()
            && job.leaseExpiresAt().isAfter(clock.instant()) && !job.cancelRequested()
            && job.requestedByMemberId() != null && job.payloadJson().equals(execution.payloadJson());
    }

    public Reservation reserve(Key key, long jobId) {
        try {
            return write.execute(status -> store.findExecution(key)
                .map(execution -> replay(execution, jobId)).orElseGet(() -> {
                    UUID token = UUID.randomUUID();
                    store.insert(new ReorderExplanationExecution(key, jobId, token, null));
                    return new Acquired(token);
                }));
        } catch (DuplicateReservation duplicate) {
            return read.execute(status -> store.findExecution(key).map(execution -> replay(execution, jobId))
                .orElseThrow(ReorderExplanationJobFailure.SEND_UNKNOWN::failure));
        }
    }

    private static Reservation replay(ReorderExplanationExecution execution, long jobId) {
        if (execution.jobId() != jobId || execution.result() == null) {
            throw ReorderExplanationJobFailure.SEND_UNKNOWN.failure();
        }
        return new Replayed(execution.result());
    }

    public void complete(Key key, long jobId, UUID token, Result result) {
        if (!Boolean.TRUE.equals(write.execute(status -> store.complete(key, jobId, token, result)))) {
            throw ReorderExplanationJobFailure.SEND_UNKNOWN.failure();
        }
    }

    private static TransactionTemplate template(PlatformTransactionManager transactions, boolean readOnly) {
        var template = new TransactionTemplate(transactions);
        template.setReadOnly(readOnly);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setTimeout(5);
        return template;
    }

    public sealed interface Reservation permits Acquired, Replayed {
    }

    public record Acquired(UUID token) implements Reservation {
    }

    public record Replayed(Result result) implements Reservation {
    }
}
