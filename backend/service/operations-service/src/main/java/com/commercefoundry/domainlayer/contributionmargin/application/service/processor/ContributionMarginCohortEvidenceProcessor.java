package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortEvidence;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginCohortEvidenceRepositoryPort;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 저장소 장애는 재시도할 수 있는 UNAVAILABLE로 바꾼다. 미고정(빈 결과)이나 제약 위반으로 해석하지 않는다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class ContributionMarginCohortEvidenceProcessor {

    private final ContributionMarginCohortEvidenceRepositoryPort repository;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    public Optional<ContributionMarginCohortEvidence> find(long jobId) {
        try {
            return repository.findByJobId(jobId);
        } catch (DataAccessException failure) {
            throw unavailable("read", failure);
        }
    }

    /**
     * 작업 소유권·취소 확인과 같은 트랜잭션에서만 고정한다. 호출자가 연 트랜잭션이 없으면 실패한다.
     * {@link DuplicateEvidence}를 받으면 그 트랜잭션을 롤백하고 새 트랜잭션에서 고정된 증거를 읽어야 한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(ContributionMarginCohortEvidence evidence) {
        try {
            repository.insert(snowflakeIdGenerator.generateId(), evidence);
        } catch (ContributionMarginCohortEvidenceRepositoryPort.DuplicateJob duplicate) {
            throw new DuplicateEvidence();
        } catch (DataIntegrityViolationException violation) {
            throw violation;
        } catch (DataAccessException failure) {
            throw unavailable("insert", failure);
        }
    }

    private static ContributionMarginSourceFailure unavailable(String operation, DataAccessException failure) {
        log.warn("Contribution margin cohort evidence {} failed. causeType={}", operation, failure.getClass().getSimpleName());
        return new ContributionMarginSourceFailure(Kind.UNAVAILABLE);
    }

    public static final class DuplicateEvidence extends RuntimeException {
    }
}
