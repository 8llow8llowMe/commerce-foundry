package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.custom;

import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QProductEntity.productEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QReorderSuggestionEntity.reorderSuggestionEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QSkuEntity.skuEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QSkuReorderSettingEntity.skuReorderSettingEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QStockAdjustmentHistoryEntity.stockAdjustmentHistoryEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QStockEntity.stockEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QStockReservationEntity.stockReservationEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QStockReservationItemEntity.stockReservationItemEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QStockRestorationEntity.stockRestorationEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QStockRestorationItemEntity.stockRestorationItemEntity;

import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.StockAdjustmentReason;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import com.querydsl.core.Tuple;
import com.querydsl.core.types.Projections;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.core.types.dsl.CaseBuilder;
import com.querydsl.core.types.dsl.DateTimePath;
import com.querydsl.core.types.dsl.NumberExpression;
import com.querydsl.core.types.dsl.NumberPath;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

@RequiredArgsConstructor
public class ReorderSuggestionCustomRepositoryImpl implements ReorderSuggestionCustomRepository {

    private final JPAQueryFactory queryFactory;

    @Override
    public Page<StockReorderQueryResult.SuggestionRow> findSuggestions(StockReorderPolicy.Status status, Pageable pageable) {
        BooleanExpression filter = productEntity.deletedAt.isNull();
        if (status != null) {
            filter = filter.and(reorderSuggestionEntity.status.eq(status));
        }
        List<StockReorderQueryResult.SuggestionRow> rows = queryFactory.select(Projections.constructor(StockReorderQueryResult.SuggestionRow.class,
                reorderSuggestionEntity.skuId, productEntity.id, productEntity.name, skuEntity.optionValueKey, reorderSuggestionEntity.availableQuantity,
                reorderSuggestionEntity.netSoldQuantity, reorderSuggestionEntity.effectiveDays, reorderSuggestionEntity.daysOfCover,
                reorderSuggestionEntity.leadTimeDays, reorderSuggestionEntity.leadTimeSource, reorderSuggestionEntity.incomingQuantity,
                reorderSuggestionEntity.reorderPointQuantity, reorderSuggestionEntity.recommendedQuantity, reorderSuggestionEntity.recentSoldQuantity,
                reorderSuggestionEntity.previousSoldQuantity, reorderSuggestionEntity.status, reorderSuggestionEntity.uncertainties))
            .from(reorderSuggestionEntity)
            .join(skuEntity).on(skuEntity.id.eq(reorderSuggestionEntity.skuId))
            .join(productEntity).on(productEntity.id.eq(skuEntity.productId))
            .where(filter)
            .orderBy(reorderSuggestionEntity.statusRank.asc(), reorderSuggestionEntity.daysOfCover.asc().nullsLast(), reorderSuggestionEntity.skuId.asc())
            .offset(pageable.getOffset()).limit(pageable.getPageSize())
            .fetch();
        Long total = queryFactory.select(reorderSuggestionEntity.skuId.count())
            .from(reorderSuggestionEntity)
            .join(skuEntity).on(skuEntity.id.eq(reorderSuggestionEntity.skuId))
            .join(productEntity).on(productEntity.id.eq(skuEntity.productId))
            .where(filter)
            .fetchOne();
        return new PageImpl<>(rows, pageable, total == null ? 0 : total);
    }

    @Override
    public Optional<StockReorderQueryResult.ExplanationRow> findExplanationInput(long skuId) {
        return Optional.ofNullable(queryFactory.select(Projections.constructor(StockReorderQueryResult.ExplanationRow.class,
                reorderSuggestionEntity.skuId, productEntity.name, reorderSuggestionEntity.availableQuantity, reorderSuggestionEntity.netSoldQuantity,
                reorderSuggestionEntity.effectiveDays, reorderSuggestionEntity.recentSoldQuantity, reorderSuggestionEntity.previousSoldQuantity,
                reorderSuggestionEntity.daysOfCover, reorderSuggestionEntity.leadTimeDays, reorderSuggestionEntity.leadTimeSource,
                reorderSuggestionEntity.incomingQuantity, reorderSuggestionEntity.reorderPointQuantity, reorderSuggestionEntity.recommendedQuantity,
                reorderSuggestionEntity.status, reorderSuggestionEntity.uncertainties))
            .from(reorderSuggestionEntity)
            .join(skuEntity).on(skuEntity.id.eq(reorderSuggestionEntity.skuId))
            .join(productEntity).on(productEntity.id.eq(skuEntity.productId))
            .where(reorderSuggestionEntity.skuId.eq(skuId), productEntity.deletedAt.isNull())
            .fetchOne());
    }

    @Override
    public List<StockReorderQueryResult.Sales> sumConfirmedSales(Instant from, Instant recentFrom, Instant previousFrom, Instant until) {
        DateTimePath<Instant> confirmedAt = stockReservationEntity.confirmedAt;
        NumberPath<Integer> quantity = stockReservationItemEntity.quantity;
        List<Tuple> rows = queryFactory.select(stockReservationItemEntity.skuId, quantity.sumLong(), bucket(quantity, confirmedAt, recentFrom, until),
                bucket(quantity, confirmedAt, previousFrom, recentFrom))
            .from(stockReservationItemEntity)
            .join(stockReservationEntity).on(stockReservationEntity.id.eq(stockReservationItemEntity.reservationId))
            .where(confirmedAt.goe(from), confirmedAt.lt(until))
            .groupBy(stockReservationItemEntity.skuId)
            .fetch();
        return rows.stream().map(ReorderSuggestionCustomRepositoryImpl::toSales).toList();
    }

    @Override
    public List<StockReorderQueryResult.Sales> sumRestoredSales(Instant from, Instant recentFrom, Instant previousFrom, Instant until) {
        DateTimePath<Instant> confirmedAt = stockReservationEntity.confirmedAt;
        NumberPath<Integer> quantity = stockRestorationItemEntity.quantity;
        List<Tuple> rows = queryFactory.select(stockRestorationItemEntity.skuId, quantity.sumLong(), bucket(quantity, confirmedAt, recentFrom, until),
                bucket(quantity, confirmedAt, previousFrom, recentFrom))
            .from(stockRestorationItemEntity)
            .join(stockRestorationEntity).on(stockRestorationEntity.id.eq(stockRestorationItemEntity.restorationId))
            .join(stockReservationEntity).on(stockReservationEntity.id.eq(stockRestorationEntity.reservationId))
            .where(confirmedAt.goe(from), confirmedAt.lt(until))
            .groupBy(stockRestorationItemEntity.skuId)
            .fetch();
        return rows.stream().map(ReorderSuggestionCustomRepositoryImpl::toSales).toList();
    }

    @Override
    public List<StockReorderQueryResult.Candidate> findCandidates(Collection<Long> skuIds) {
        if (skuIds.isEmpty()) {
            return List.of();
        }
        List<Tuple> rows = queryFactory.select(skuEntity.id, skuEntity.createdAt, stockEntity.availableQuantity.coalesce(0L))
            .from(skuEntity)
            .join(productEntity).on(productEntity.id.eq(skuEntity.productId))
            .leftJoin(stockEntity).on(stockEntity.skuId.eq(skuEntity.id))
            .where(skuEntity.id.in(skuIds), productEntity.deletedAt.isNull(), stockEntity.stockManaged.coalesce(true).isTrue())
            .fetch();
        return rows.stream().map(row -> new StockReorderQueryResult.Candidate(
            row.get(0, Long.class), row.get(1, Instant.class), number(row, 2))).toList();
    }

    @Override
    public List<Long> findSkuIdsRestockedAfterIncoming() {
        return queryFactory.selectDistinct(stockAdjustmentHistoryEntity.skuId)
            .from(stockAdjustmentHistoryEntity)
            .join(skuReorderSettingEntity).on(skuReorderSettingEntity.skuId.eq(stockAdjustmentHistoryEntity.skuId))
            .where(stockAdjustmentHistoryEntity.reason.eq(StockAdjustmentReason.RESTOCK), skuReorderSettingEntity.incomingUpdatedAt.isNotNull(),
                stockAdjustmentHistoryEntity.createdAt.gt(skuReorderSettingEntity.incomingUpdatedAt))
            .fetch();
    }

    /** [from, until) 에 확정된 수량만 더한다. QueryDSL 7(OpenFeign) 은 인자 없는 sum() 대신 sumLong() 을 쓴다 — JPQL SUM(정수)은 Long 이다. */
    private static NumberExpression<Long> bucket(NumberPath<Integer> quantity, DateTimePath<Instant> confirmedAt, Instant from, Instant until) {
        return new CaseBuilder().when(confirmedAt.goe(from).and(confirmedAt.lt(until))).then(quantity).otherwise(0).sumLong();
    }

    /** JPQL SUM 은 정수 칸이어도 Long 으로 돌아올 수 있어 Number 로 받는다. */
    private static StockReorderQueryResult.Sales toSales(Tuple row) {
        return new StockReorderQueryResult.Sales(row.get(0, Long.class), number(row, 1), number(row, 2), number(row, 3));
    }

    private static long number(Tuple row, int index) {
        Number value = row.get(index, Number.class);
        return value == null ? 0 : value.longValue();
    }
}
