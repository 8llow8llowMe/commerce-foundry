package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.custom;

import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QSkuEntity.skuEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QStockEntity.stockEntity;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QSkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QSkuPriceEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QStockEntity;
import com.commercefoundry.domainlayer.product.application.port.out.query.SkuAggregateQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.querydsl.core.Tuple;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.core.types.dsl.CaseBuilder;
import com.querydsl.core.types.dsl.Expressions;
import com.querydsl.core.types.dsl.NumberExpression;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.util.Collection;
import java.util.List;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class SkuCustomRepositoryImpl implements SkuCustomRepository {

    private final JPAQueryFactory queryFactory;

    /**
     * 상품별로 "판매중 SKU 가 있는가", "구매 가능한 SKU 가 있는가" 와 판매중 SKU 추가금의 최소 · 최대를 한 번의 group by 로 낸다.
     *
     * <ul>
     *   <li>{@code max(case when 판매중 then 1 else 0 end)} 가 1 이면 판매중 SKU 가 하나 이상 있다</li>
     *   <li>{@code max(case when 판매중 and 재고 있음 then 1 else 0 end)} 가 1 이면 구매 가능한 SKU 가 하나 이상 있다.
     *       재고 있음 = 재고 행이 있고 무제한이거나 판매 가능 수량 &gt; 0 — {@code StockSnapshot#isSoldOut} 의 부정과 같다.
     *       재고 행이 없는 SKU 는 left join 결과가 null 이라 품절로 센다 ({@code StockSnapshot#empty})</li>
     *   <li>{@code min · max(case when 판매중 then 추가금 else null end)} — 집계 함수는 null 을 건너뛰므로 판매 종료 SKU 의 추가금은
     *       섞이지 않고, 판매중 SKU 가 없으면 null 이다</li>
     * </ul>
     *
     * <p>stock 은 PK 가 {@code sku_id} 라 SKU 행마다 많아야 한 행이 붙는다 — left join 이 SKU 행을 늘리지 않는다.
     *
     * <p>{@code count(sku.id)} 는 판매 상태와 무관한 SKU 수다(어드민 목록의 skuCount). left join 이 행을 늘리지 않아 그대로 센다.
     *
     * <p>1 · 0 은 바인드 파라미터가 아니라 리터럴로 넣는다 — 집계 함수 안의 타입 없는 파라미터는 PostgreSQL 이 타입을 정하지 못한다.
     * 집계 결과의 Java 타입(Integer · Long)은 방언 · 버전에 따라 달라질 수 있어 {@link Number} 로 받아 바꾼다.
     *
     * <p>빈 컬렉션 검사는 방어용이다 — "빈 컬렉션이면 쿼리 없이 빈 결과" 계약은 어댑터({@code SkuRepositoryAdapter})가 지킨다.
     */
    @Override
    public List<SkuAggregateQueryResult> aggregateByProductIds(Collection<Long> productIds) {
        if (productIds.isEmpty()) {
            return List.of();
        }

        BooleanExpression onSale = onSale(skuEntity);
        BooleanExpression inStock = inStock(stockEntity);
        NumberExpression<Integer> hasOnSaleSku = flagMax(onSale);
        NumberExpression<Integer> hasPurchasableSku = flagMax(onSale.and(inStock));
        NumberExpression<Long> onSaleAdditionalAmount = new CaseBuilder()
            .when(onSale).then(skuEntity.additionalPriceAmount)
            .otherwise(Expressions.nullExpression(Long.class));
        NumberExpression<Long> minOnSaleAdditionalAmount = onSaleAdditionalAmount.min();
        NumberExpression<Long> maxOnSaleAdditionalAmount = onSaleAdditionalAmount.max();

        List<Tuple> rows = queryFactory
            .select(skuEntity.productId, hasOnSaleSku, hasPurchasableSku, minOnSaleAdditionalAmount, maxOnSaleAdditionalAmount, skuEntity.id.count())
            .from(skuEntity)
            .leftJoin(stockEntity).on(stockEntity.skuId.eq(skuEntity.id))
            .where(skuEntity.productId.in(productIds))
            .groupBy(skuEntity.productId)
            .fetch();

        return rows.stream()
            .map(row -> new SkuAggregateQueryResult(
                row.get(skuEntity.productId),
                isOne(row.get(1, Number.class)),
                isOne(row.get(2, Number.class)),
                toLong(row.get(3, Number.class)),
                toLong(row.get(4, Number.class)),
                row.get(5, Number.class).longValue()
            ))
            .toList();
    }

    /**
     * 명시 통화(#20 C2)의 상품별 SKU 집계 — {@link #aggregateByProductIds} 와 같은 한 번의 group by 에 상품 · 그 통화 SKU 가격행을 붙인다.
     *
     * <pre>
     * from sku s join product p on p.id = s.product_id
     * left join sku_price sp on sp.sku_id = s.id and sp.additional_price_currency = :C
     * left join stock st on st.sku_id = s.id
     * where s.product_id in (:ids) group by s.product_id
     * </pre>
     *
     * <ul>
     *   <li>그 통화로 파는 SKU = 상품 기준통화가 C 이거나 C SKU 가격행이 있다. 판매중 · 구매 가능 플래그와 추가금 최소 · 최대는 그 SKU 만 센다</li>
     *   <li>추가금 = 기준통화가 C 면 legacy 컬럼, 아니면 C SKU 가격행 — 통화는 목록 행의 그 통화 기본 판매가와 같다</li>
     *   <li>은퇴 옵션 SKU 는 거르지 않는다 — 은퇴 SKU 는 판매 종료라 판매중 집계에 들지 않는다. 노출 판정(은퇴 제외)은 상품 행 질의가 한다</li>
     * </ul>
     *
     * <p>product 는 PK, sku_price 는 {@code uk_sku_price_sku_id_additional_price_currency}, stock 은 PK 라 SKU 행마다 많아야 한 행씩 붙는다 — 조인이 SKU 행을 늘리지 않는다.
     * 통화는 컬럼과 비교하는 바인드 파라미터라 PostgreSQL 이 타입을 정한다. 1 · 0 은 기존 집계처럼 리터럴이다.
     */
    @Override
    public List<SkuAggregateQueryResult> aggregateByProductIdsSoldIn(Collection<Long> productIds, CurrencyCode currency) {
        if (productIds.isEmpty()) {
            return List.of();
        }

        QProductEntity product = new QProductEntity("aggregateProduct");
        QSkuPriceEntity skuPrice = new QSkuPriceEntity("aggregateSkuPrice");
        BooleanExpression baseCurrency = product.salePriceCurrency.eq(currency);
        BooleanExpression soldOnSale = baseCurrency.or(skuPrice.id.isNotNull()).and(onSale(skuEntity));
        NumberExpression<Long> additionalAmount = new CaseBuilder()
            .when(baseCurrency).then(skuEntity.additionalPriceAmount)
            .otherwise(skuPrice.additionalPriceAmount);
        NumberExpression<Long> soldOnSaleAdditionalAmount = new CaseBuilder()
            .when(soldOnSale).then(additionalAmount)
            .otherwise(Expressions.nullExpression(Long.class));

        List<Tuple> rows = queryFactory
            .select(skuEntity.productId, flagMax(soldOnSale), flagMax(soldOnSale.and(inStock(stockEntity))),
                soldOnSaleAdditionalAmount.min(), soldOnSaleAdditionalAmount.max(), skuEntity.id.count())
            .from(skuEntity)
            .innerJoin(product).on(product.id.eq(skuEntity.productId))
            .leftJoin(skuPrice).on(skuPrice.skuId.eq(skuEntity.id), skuPrice.additionalPriceCurrency.eq(currency))
            .leftJoin(stockEntity).on(stockEntity.skuId.eq(skuEntity.id))
            .where(skuEntity.productId.in(productIds))
            .groupBy(skuEntity.productId)
            .fetch();

        return rows.stream().map(SkuCustomRepositoryImpl::toAggregate).toList();
    }

    private static SkuAggregateQueryResult toAggregate(Tuple row) {
        return new SkuAggregateQueryResult(
            row.get(skuEntity.productId),
            isOne(row.get(1, Number.class)),
            isOne(row.get(2, Number.class)),
            toLong(row.get(3, Number.class)),
            toLong(row.get(4, Number.class)),
            row.get(5, Number.class).longValue()
        );
    }

    /**
     * 판매중 SKU. 어드민 목록의 판매 가능 상태 조건({@code ProductCustomRepositoryImpl})도 이것을 쓴다 — 집계와 조건이 같은 규칙이어야
     * 목록에 보이는 상태와 필터 결과가 어긋나지 않는다.
     */
    static BooleanExpression onSale(QSkuEntity sku) {
        return sku.saleStatus.eq(SaleStatus.ON_SALE);
    }

    /**
     * 재고 있음 — 재고 행이 있고 무제한이거나 판매 가능 수량 &gt; 0 ({@code StockSnapshot#isSoldOut} 의 부정). 재고 행이 없으면(left join 의 null) 품절이다.
     * 어드민 목록의 판매 가능 상태 조건도 이것을 쓴다.
     */
    static BooleanExpression inStock(QStockEntity stock) {
        return stock.skuId.isNotNull().and(stock.stockManaged.isFalse().or(stock.availableQuantity.gt(0L)));
    }

    /** {@code max(case when condition then 1 else 0 end)} — 조건을 만족하는 행이 하나라도 있으면 1. */
    private static NumberExpression<Integer> flagMax(BooleanExpression condition) {
        return new CaseBuilder()
            .when(condition).then(Expressions.ONE)
            .otherwise(Expressions.ZERO)
            .max();
    }

    private static boolean isOne(Number flag) {
        return flag != null && flag.intValue() == 1;
    }

    private static Long toLong(Number value) {
        return value == null ? null : value.longValue();
    }
}
