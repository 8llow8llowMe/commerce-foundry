package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.repository.custom;

import static com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.QReorderExplanationExecutionEntity.reorderExplanationExecutionEntity;
import static com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.QReorderExplanationRegistrationEntity.reorderExplanationRegistrationEntity;
import static com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationRegistrationCommand.CURRENT_RECIPE_VERSION;

import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationResultQuery;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationResultPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationResultCandidate;
import com.querydsl.core.types.Projections;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ReorderExplanationResultCustomRepositoryImpl implements ReorderExplanationResultPort {

    private final JPAQueryFactory queries;

    @Override
    public List<ReorderExplanationResultCandidate> findCandidates(ReorderExplanationResultQuery query) {
        var receipt = reorderExplanationRegistrationEntity;
        var execution = reorderExplanationExecutionEntity;
        return queries.select(Projections.constructor(ReorderExplanationResultCandidate.class,
                receipt.key.skuId, receipt.jobId, execution.explanation, execution.generatedAt))
            .from(receipt)
            .join(execution).on(
                execution.key.skuId.eq(receipt.key.skuId), execution.key.calculatedAt.eq(receipt.key.calculatedAt),
                execution.key.recipeVersion.eq(receipt.key.recipeVersion), execution.jobId.eq(receipt.jobId))
            .where(receipt.key.skuId.in(query.skuIds()), receipt.key.calculatedAt.eq(query.calculatedAt()),
                receipt.key.recipeVersion.eq(CURRENT_RECIPE_VERSION), receipt.requestedByMemberId.eq(query.requestedByMemberId()),
                execution.explanation.isNotNull(), execution.generatedAt.goe(query.calculatedAt()))
            .fetch();
    }
}
