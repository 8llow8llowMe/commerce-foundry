package com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.custom;

import static com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.QSettlementMismatchEntity.settlementMismatchEntity;

import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchSearchCriteria;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementMismatchAdminQueryResult;
import com.querydsl.core.types.Projections;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

/**
 * 어드민 불일치 목록 조회 (#219 PR3a) — 동적 필터라 QueryDSL 이다. 독립 조회 저장소라 쓰기 JpaRepository 의 빈 구성 · 저장 경로를 바꾸지 않는다
 * ({@code PaymentAdminCustomRepositoryImpl} 선례). 필요한 칸만 projection 하므로 엔티티를 영속성 컨텍스트에 올리지 않는다.
 */
@Repository
@RequiredArgsConstructor
public class SettlementMismatchCustomRepositoryImpl implements SettlementMismatchCustomRepository {

    private final JPAQueryFactory queryFactory;

    @Override
    public Page<SettlementMismatchAdminQueryResult> search(SettlementMismatchSearchCriteria criteria) {
        PageRequest page = PageRequest.of(criteria.page(), criteria.size());
        BooleanExpression[] predicates = {
            criteria.status() == null ? null : settlementMismatchEntity.status.eq(criteria.status()),
            criteria.type() == null ? null : settlementMismatchEntity.mismatchType.eq(criteria.type()),
            criteria.from() == null ? null : settlementMismatchEntity.soldDate.goe(criteria.from()),
            criteria.to() == null ? null : settlementMismatchEntity.soldDate.loe(criteria.to())
        };
        List<SettlementMismatchAdminQueryResult> rows = queryFactory.select(Projections.constructor(SettlementMismatchAdminQueryResult.class,
                settlementMismatchEntity.id, settlementMismatchEntity.soldDate, settlementMismatchEntity.paymentKey, settlementMismatchEntity.paymentId,
                settlementMismatchEntity.mismatchType, settlementMismatchEntity.status, settlementMismatchEntity.resolution,
                settlementMismatchEntity.expectedAmount, settlementMismatchEntity.actualAmount, settlementMismatchEntity.currency,
                settlementMismatchEntity.detectedAt, settlementMismatchEntity.resolvedAt, settlementMismatchEntity.resolutionNote))
            .from(settlementMismatchEntity).where(predicates)
            .orderBy(settlementMismatchEntity.detectedAt.desc(), settlementMismatchEntity.id.desc())
            .offset(page.getOffset()).limit(page.getPageSize()).fetch();
        // 빈 후속 페이지도 목록과 같은 조건의 전체 건수를 돌려준다. Facade 의 같은 스냅숏에서 읽는다.
        Long count = queryFactory.select(settlementMismatchEntity.count()).from(settlementMismatchEntity).where(predicates).fetchOne();
        return new PageImpl<>(rows, page, count == null ? 0 : count);
    }
}
