package com.commercefoundry.domainlayer.contributionmargin.adapter.out.persistence;

import com.commercefoundry.domainlayer.contributionmargin.adapter.out.persistence.entity.ContributionMarginCohortEvidenceEntity;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.persistence.repository.ContributionMarginCohortEvidenceRepository;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortEvidence;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginCohortEvidenceRepositoryPort;
import com.commercefoundry.persistence.util.ConstraintViolations;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ContributionMarginCohortEvidenceRepositoryAdapter implements ContributionMarginCohortEvidenceRepositoryPort {

    private final ContributionMarginCohortEvidenceRepository repository;

    @Override
    public Optional<ContributionMarginCohortEvidence> findByJobId(long jobId) {
        return repository.findByJobId(jobId).map(ContributionMarginCohortEvidenceEntity::toModel);
    }

    /** 커밋 전에 경합을 드러내도록 바로 flush한다. 작업 유일 키가 아닌 위반은 그대로 올린다. */
    @Override
    public void insert(long id, ContributionMarginCohortEvidence evidence) {
        try {
            repository.saveAndFlush(ContributionMarginCohortEvidenceEntity.of(id, evidence));
        } catch (DataIntegrityViolationException violation) {
            if (ConstraintViolations.violates(violation, ContributionMarginCohortEvidenceEntity.JOB_ID_CONSTRAINT)) {
                throw new DuplicateJob();
            }
            throw violation;
        }
    }
}
