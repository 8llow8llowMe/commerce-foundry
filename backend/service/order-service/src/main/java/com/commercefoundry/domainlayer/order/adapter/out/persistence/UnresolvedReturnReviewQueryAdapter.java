package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QClaimEntity.claimEntity;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.APPROVED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REFUNDED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REFUND_FAILED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REQUESTED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.RESTORATION_FAILED;

import com.commercefoundry.domainlayer.order.application.command.UnresolvedReturnReviewQuery;
import com.commercefoundry.domainlayer.order.application.port.out.UnresolvedReturnReviewQueryPort;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.querydsl.core.types.Projections;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class UnresolvedReturnReviewQueryAdapter implements UnresolvedReturnReviewQueryPort {

    private final JPAQueryFactory queryFactory;

    @Override
    public List<CandidateQueryResult> findCandidates(UnresolvedReturnReviewQuery query, int fetchLimit) {
        return queryFactory.select(Projections.constructor(CandidateQueryResult.class, claimEntity.id, claimEntity.orderId,
                claimEntity.status, claimEntity.createdAt, claimEntity.approvedAt, claimEntity.attemptCount, claimEntity.nextAttemptAt))
            .from(claimEntity)
            .where(claimEntity.type.eq(Claim.Type.RETURN),
                claimEntity.status.in(REQUESTED, APPROVED, REFUNDED, REFUND_FAILED, RESTORATION_FAILED),
                claimEntity.createdAt.goe(query.fromInclusive()), claimEntity.createdAt.lt(query.cutoffExclusive()))
            .orderBy(claimEntity.createdAt.asc(), claimEntity.id.asc())
            .limit(fetchLimit)
            .fetch();
    }
}
