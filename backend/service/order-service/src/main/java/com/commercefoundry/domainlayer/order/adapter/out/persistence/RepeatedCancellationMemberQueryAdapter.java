package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QClaimEntity.claimEntity;
import static com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.QOrderEntity.orderEntity;

import com.commercefoundry.domainlayer.order.application.command.RepeatedCancellationMemberQuery;
import com.commercefoundry.domainlayer.order.application.port.out.RepeatedCancellationMemberQueryPort;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.querydsl.core.types.Projections;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * 반복 취소 회원 집계 (#224) — 결제 후 취소 클레임(결제 전 취소는 클레임이 없다)을 상태와 무관하게 접수 시각 범위로 골라 주문의 회원으로 묶는다.
 * 부분 취소로 한 주문에 클레임이 여럿이어도 주문 하나로 센다. {@code claim.created_at} 인덱스가 없어 범위 조건은 인덱스 밖에서 걸러지고,
 * keyset 쪽마다 같은 집계를 처음부터 반복한다 — 실행 계획 후보와 인덱스 후속은 {@code api-design-guide.md} §1-5g 한계.
 */
@Repository
@RequiredArgsConstructor
public class RepeatedCancellationMemberQueryAdapter implements RepeatedCancellationMemberQueryPort {

    private final JPAQueryFactory queryFactory;

    @Override
    public List<MemberQueryResult> findMembers(RepeatedCancellationMemberQuery query, int fetchLimit) {
        var canceledOrders = claimEntity.orderId.countDistinct();
        return queryFactory.select(Projections.constructor(MemberQueryResult.class, orderEntity.memberId, canceledOrders, claimEntity.createdAt.max()))
            .from(claimEntity)
            .join(orderEntity).on(orderEntity.id.eq(claimEntity.orderId))
            .where(claimEntity.type.eq(Claim.Type.CANCELLATION),
                claimEntity.createdAt.goe(query.fromInclusive()), claimEntity.createdAt.lt(query.cutoffExclusive()),
                orderEntity.memberId.gt(query.afterMemberId()))
            .groupBy(orderEntity.memberId)
            .having(canceledOrders.goe((long) query.minOrders()))
            .orderBy(orderEntity.memberId.asc())
            .limit(fetchLimit)
            .fetch();
    }
}
