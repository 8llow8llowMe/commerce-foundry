package com.commercefoundry.domainlayer.contributionmargin.application.service;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortEvidence;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportAttempt;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportJob;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginCohortEvidenceProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginCohortEvidenceProcessor.DuplicateEvidence;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportJobProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException.Reason;
import com.commercefoundry.global.properties.JobProperties;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 작업의 코호트 증거를 한 번만 고정하고, 같은 작업의 재시도에는 고정한 증거를 돌려준다.
 *
 * <p>원천 조회와 증거 작성(직렬화·해시)은 트랜잭션 밖에서 끝낸다. 작업 행을 잠그는 쓰기 트랜잭션에는 소유권 확인과 INSERT만 둔다.
 * 길어지면 같은 행을 갱신하는 정기 heartbeat와 취소 요청이 기다린다.
 */
@Slf4j
@Service
public class ContributionMarginReportExecutionFacade {

    private static final int TIMEOUT_SECONDS = 5;

    private final JobContextReadProcessor jobs;
    private final JobRunProcessor jobRuns;
    private final ContributionMarginCohortEvidenceProcessor evidence;
    private final Clock clock;
    private final Duration lease;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    public ContributionMarginReportExecutionFacade(JobContextReadProcessor jobs, JobRunProcessor jobRuns, ContributionMarginCohortEvidenceProcessor evidence,
        JobProperties jobProperties, Clock clock, PlatformTransactionManager transactions) {
        this.jobs = jobs;
        this.jobRuns = jobRuns;
        this.evidence = evidence;
        this.clock = clock;
        // 이 작업의 핸들러는 옵션을 따로 두지 않으므로 워커의 heartbeat도 같은 기본 lease를 쓴다.
        this.lease = jobProperties.defaultHandlerOptions().leaseDuration();
        this.read = template(transactions, true);
        this.write = template(transactions, false);
    }

    /**
     * @param capture 원천을 읽어 완결된 증거를 만든다. 아직 고정하지 않은 작업에서만 트랜잭션 밖에서 한 번 부른다
     * @return 이 작업에 커밋된 증거. 본문 검증은 호출자가 {@link ContributionMarginCohortEvidence#toCohort}로 한다
     * @throws JobCancelledException 고정하기 전에 취소됐거나 실행 소유권을 잃었다. 워커가 사유에 따라 끝낸다
     */
    public ContributionMarginCohortEvidence load(ContributionMarginReportAttempt attempt, Supplier<ContributionMarginCohortEvidence> capture) {
        return findPinned(attempt.jobId()).orElseGet(() -> pin(attempt, capture.get()));
    }

    private Optional<ContributionMarginCohortEvidence> findPinned(long jobId) {
        return inTransaction(read, () -> evidence.find(jobId));
    }

    private ContributionMarginCohortEvidence pin(ContributionMarginReportAttempt attempt, ContributionMarginCohortEvidence captured) {
        try {
            return inTransaction(write, () -> pinOwned(attempt, captured));
        } catch (DuplicateEvidence lost) {
            // 유일 키 경합에서 진 트랜잭션은 이미 롤백됐다. 자기 관측은 버리고 새 트랜잭션에서 승자를 읽는다.
            return findPinned(attempt.jobId()).orElseThrow(() -> new ContributionMarginSourceFailure(Kind.UNAVAILABLE));
        }
    }

    private ContributionMarginCohortEvidence pinOwned(ContributionMarginReportAttempt attempt, ContributionMarginCohortEvidence captured) {
        // heartbeat는 만료된 lease도 연장하므로 먼저 확인한다.
        requireOwned(attempt);
        jobRuns.heartbeat(attempt.jobId(), attempt.workerId(), attempt.number(), ContributionMarginReportJobProcessor.COHORT_PROGRESS_PERCENT,
            ContributionMarginReportJobProcessor.COHORT_PROGRESS_MESSAGE, lease);
        // 위 UPDATE가 작업 행을 잠근다. 반환값은 job Processor의 중첩 타입이라 쓰지 않고(계층 규칙 H8), 잠근 뒤의 행을 다시 읽어 판정한다.
        // 0행이었다면 먼저 커밋된 취소나 회수가 여기서 보인다.
        // 이 UPDATE는 워커의 실행 잠금 밖에서 version을 올린다. 종료 반환과 겹치면 반환이 JOB_CONFLICT로 버려지고 lease 만료 뒤 회수된다.
        requireOwned(attempt);
        // 같은 프로세스가 재시작하면 워커와 시도 번호가 같은 새 실행이 있을 수 있다. 옛 실행은 자기에게 온 멈춤 신호로 가린다.
        attempt.checkpoint().run();
        return evidence.find(attempt.jobId()).orElseGet(() -> {
            evidence.insert(captured);
            return captured;
        });
    }

    private void requireOwned(ContributionMarginReportAttempt attempt) {
        Job job = jobs.findById(attempt.jobId())
            .filter(current -> current.isOwnedBy(attempt.workerId(), attempt.number()) && ContributionMarginReportJob.TYPE.equals(current.type())
                && current.payloadJson().equals(attempt.payloadJson()))
            .orElseThrow(() -> new JobCancelledException(Reason.LEASE_LOST));
        if (job.cancelRequested()) {
            throw new JobCancelledException(Reason.CANCEL_REQUESTED);
        }
        if (!JobResultFileProcessor.owns(job, attempt.workerId(), attempt.number(), clock.instant())) {
            throw new JobCancelledException(Reason.LEASE_LOST);
        }
    }

    private static <T> T inTransaction(TransactionTemplate transaction, Supplier<T> action) {
        try {
            return transaction.execute(status -> action.get());
        } catch (DataIntegrityViolationException violation) {
            // 작업 유일 키가 아닌 제약 위반은 다시 시도해도 같다.
            throw failure(Kind.REJECTED, violation);
        } catch (DataAccessException | TransactionException unavailable) {
            // 커밋 결과를 모를 수 있으므로 메모리의 관측을 쓰지 않는다. 다음 시도가 저장소에서 고정 여부를 확인한다.
            throw failure(Kind.UNAVAILABLE, unavailable);
        }
    }

    /** DB 오류 원문에는 행의 값이 섞일 수 있어 클래스 이름만 남긴다. */
    private static ContributionMarginSourceFailure failure(Kind kind, RuntimeException cause) {
        log.warn("Contribution margin cohort pinning failed. kind={}, causeType={}", kind, cause.getClass().getSimpleName());
        return new ContributionMarginSourceFailure(kind);
    }

    private static TransactionTemplate template(PlatformTransactionManager transactions, boolean readOnly) {
        var template = new TransactionTemplate(transactions);
        template.setReadOnly(readOnly);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // 작업 행을 잠근 뒤의 재조회가 먼저 커밋된 증거를 봐야 한다.
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setTimeout(TIMEOUT_SECONDS);
        return template;
    }
}
