package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.custom;

import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QProductEntity.productEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QReorderSuggestionEntity.reorderSuggestionEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QSkuEntity.skuEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QStockAlertPolicyEntity.stockAlertPolicyEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QStockEntity.stockEntity;

import com.commercefoundry.domainlayer.product.application.port.out.query.StockAlertQueryResult;
import com.querydsl.core.Tuple;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.core.types.dsl.CaseBuilder;
import com.querydsl.core.types.dsl.NumberExpression;
import com.querydsl.core.types.dsl.NumberPath;
import com.querydsl.jpa.impl.JPAQuery;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

/**
 * 품절 임박 목록. 판매 속도 기준(#229 B안)을 쓰지 않으면 기존과 같은 조인 · 조건 · 정렬이다.
 *
 * <p>쓸 때(재주문 추천 스냅숏이 신선할 때)만 {@code reorder_suggestion}(PK {@code sku_id})을 LEFT JOIN 하고 적용 기준을
 * {@code case when opt-in and 재주문 시점 수량 > 고정 기준 then 재주문 시점 수량 else 고정 기준 end} 로 둔다 — max(고정, 속도) 이며
 * 재주문 시점 수량이 null(납기 없음) · 행 없음이면 비교가 거짓이라 고정 기준이다. PK 조인이라 SKU당 한 행이 유지된다.
 * 목록 · count · 커서가 같은 적용 기준으로 판정하고 정렬은 바뀌지 않는다.
 */
@RequiredArgsConstructor
public class StockAlertPolicyCustomRepositoryImpl implements StockAlertPolicyCustomRepository {

    /** 재고 행이 없으면 기존 재고 규칙대로 판매 가능 0 이다. */
    private static final NumberExpression<Long> AVAILABLE = stockEntity.availableQuantity.coalesce(0L);
    private static final NumberPath<Long> REORDER_POINT = reorderSuggestionEntity.reorderPointQuantity;
    /** 신선한 스냅숏을 조인했을 때만 쓴다. opt-in 이고 재주문 시점 수량이 고정 기준보다 크면 그 값, 아니면 고정 기준. */
    private static final NumberExpression<Long> APPLIED_THRESHOLD = new CaseBuilder()
        .when(stockAlertPolicyEntity.velocityThresholdEnabled.isTrue().and(REORDER_POINT.gt(stockAlertPolicyEntity.thresholdQuantity))).then(REORDER_POINT)
        .otherwise(stockAlertPolicyEntity.thresholdQuantity);

    private final JPAQueryFactory queryFactory;

    @Override
    public Page<StockAlertQueryResult> findLowStocks(Pageable pageable, boolean velocityThreshold) {
        BooleanExpression eligible = eligible(velocityThreshold);
        List<StockAlertQueryResult> rows = lowStockQuery(velocityThreshold).where(eligible)
            .orderBy(AVAILABLE.asc(), skuEntity.id.asc()).offset(pageable.getOffset()).limit(pageable.getPageSize()).fetch()
            .stream().map(row -> toResult(row, velocityThreshold)).toList();
        Long total = joined(queryFactory.select(stockAlertPolicyEntity.skuId.count()), velocityThreshold).where(eligible).fetchOne();
        return new PageImpl<>(rows, pageable, total == null ? 0 : total);
    }

    @Override
    public List<StockAlertQueryResult> findLowStocksAfter(long afterSkuId, int limit, boolean velocityThreshold) {
        return lowStockQuery(velocityThreshold).where(eligible(velocityThreshold), skuEntity.id.gt(afterSkuId)).orderBy(skuEntity.id.asc()).limit(limit).fetch()
            .stream().map(row -> toResult(row, velocityThreshold)).toList();
    }

    private JPAQuery<Tuple> lowStockQuery(boolean velocityThreshold) {
        if (!velocityThreshold) {
            return joined(queryFactory.select(skuEntity.id, productEntity.id, productEntity.name, skuEntity.optionValueKey, AVAILABLE,
                stockAlertPolicyEntity.thresholdQuantity, productEntity.visible, productEntity.saleStatus, skuEntity.saleStatus,
                stockAlertPolicyEntity.updatedAt), false);
        }
        return joined(queryFactory.select(skuEntity.id, productEntity.id, productEntity.name, skuEntity.optionValueKey, AVAILABLE,
            stockAlertPolicyEntity.thresholdQuantity, productEntity.visible, productEntity.saleStatus, skuEntity.saleStatus,
            stockAlertPolicyEntity.updatedAt, stockAlertPolicyEntity.velocityThresholdEnabled, REORDER_POINT, APPLIED_THRESHOLD), true);
    }

    private StockAlertQueryResult toResult(Tuple row, boolean velocityThreshold) {
        long configured = row.get(stockAlertPolicyEntity.thresholdQuantity);
        Long velocity = null;
        long applied = configured;
        if (velocityThreshold) {
            velocity = Boolean.TRUE.equals(row.get(stockAlertPolicyEntity.velocityThresholdEnabled)) ? row.get(REORDER_POINT) : null;
            applied = row.get(APPLIED_THRESHOLD);
        }
        return new StockAlertQueryResult(row.get(skuEntity.id), row.get(productEntity.id), row.get(productEntity.name), row.get(skuEntity.optionValueKey),
            row.get(AVAILABLE), applied, configured, velocity, row.get(productEntity.visible), row.get(productEntity.saleStatus),
            row.get(skuEntity.saleStatus), row.get(stockAlertPolicyEntity.updatedAt));
    }

    private BooleanExpression eligible(boolean velocityThreshold) {
        return productEntity.deletedAt.isNull().and(stockEntity.stockManaged.coalesce(true).isTrue())
            .and(AVAILABLE.loe(velocityThreshold ? APPLIED_THRESHOLD : stockAlertPolicyEntity.thresholdQuantity));
    }

    private <T> JPAQuery<T> joined(JPAQuery<T> query, boolean velocityThreshold) {
        JPAQuery<T> joined = query.from(stockAlertPolicyEntity)
            .join(skuEntity).on(skuEntity.id.eq(stockAlertPolicyEntity.skuId))
            .join(productEntity).on(productEntity.id.eq(skuEntity.productId))
            .leftJoin(stockEntity).on(stockEntity.skuId.eq(skuEntity.id));
        return velocityThreshold ? joined.leftJoin(reorderSuggestionEntity).on(reorderSuggestionEntity.skuId.eq(stockAlertPolicyEntity.skuId)) : joined;
    }
}
