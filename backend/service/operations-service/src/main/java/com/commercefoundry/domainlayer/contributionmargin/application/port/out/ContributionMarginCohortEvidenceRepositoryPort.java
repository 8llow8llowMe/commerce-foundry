package com.commercefoundry.domainlayer.contributionmargin.application.port.out;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortEvidence;
import java.util.Optional;

/** 작업별로 한 번만 고정하는 코호트 증거. 고정한 행은 고치지 않는다. */
public interface ContributionMarginCohortEvidenceRepositoryPort {

    /** 본문이 소실된 행도 반환한다. 빈 결과는 조회 시점에 고정 표식이 없다는 뜻이다. */
    Optional<ContributionMarginCohortEvidence> findByJobId(long jobId);

    /** 같은 작업의 증거가 이미 고정됐으면 {@link DuplicateJob}을 던진다. 호출한 트랜잭션은 롤백해야 한다. */
    void insert(long id, ContributionMarginCohortEvidence evidence);

    final class DuplicateJob extends RuntimeException {

        public DuplicateJob() {
            super("공헌이익 코호트 증거의 작업 유일 키 경합");
        }
    }
}
