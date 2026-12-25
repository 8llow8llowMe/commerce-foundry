package com.commercefoundry.domainlayer.contributionmargin.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.contributionmargin.adapter.out.persistence.entity.ContributionMarginCohortEvidenceEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ContributionMarginCohortEvidenceRepository extends JpaRepository<ContributionMarginCohortEvidenceEntity, Long> {

    Optional<ContributionMarginCohortEvidenceEntity> findByJobId(long jobId);
}
