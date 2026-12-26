package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.custom;

import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QProductCategoryEntity.productCategoryEntity;
import static com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QProductEntity.productEntity;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QProductOptionGroupEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QProductOptionValueEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QProductPriceEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QSkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QSkuPriceEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.QStockEntity;
import com.commercefoundry.domainlayer.product.application.model.ProductAdminSearchCriteria;
import com.commercefoundry.domainlayer.product.application.model.ProductAdminSortType;
import com.commercefoundry.domainlayer.product.application.model.ProductSearchCriteria;
import com.commercefoundry.domainlayer.product.application.model.ProductSortType;
import com.commercefoundry.domainlayer.product.application.port.out.query.DirectCategoryAvailability;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductAdminListQueryResult;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductListQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.SaleAvailability;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.querydsl.core.Tuple;
import com.querydsl.core.types.ConstructorExpression;
import com.querydsl.core.types.Expression;
import com.querydsl.core.types.OrderSpecifier;
import com.querydsl.core.types.Predicate;
import com.querydsl.core.types.Projections;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.core.types.dsl.CaseBuilder;
import com.querydsl.core.types.dsl.Expressions;
import com.querydsl.core.types.dsl.NumberExpression;
import com.querydsl.core.types.dsl.StringExpression;
import com.querydsl.jpa.JPAExpressions;
import com.querydsl.jpa.impl.JPAQuery;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.data.support.PageableExecutionUtils;

@RequiredArgsConstructor
public class ProductCustomRepositoryImpl implements ProductCustomRepository {

    private final JPAQueryFactory queryFactory;

    @Override
    public boolean existsPurchasableProduct() {
        return queryFactory.selectOne().from(productEntity)
            .where(visibleToCustomer(), productEntity.saleStatus.eq(SaleStatus.ON_SALE), hasPurchasableSku())
            .fetchFirst() != null;
    }

    @Override
    public List<DirectCategoryAvailability> findDirectCategoryAvailability(Collection<Long> categoryIds, CurrencyCode currency) {
        QSkuEntity sku = new QSkuEntity("marketSku");
        QStockEntity stock = new QStockEntity("marketStock");
        BooleanExpression invalidPrice = sku.additionalPriceCurrency.ne(currency)
            .or(sku.additionalPriceAmount.gt(productEntity.salePriceAmount.negate().add(Long.MAX_VALUE)));
        BooleanExpression hasInvalidPrice = new CaseBuilder().when(invalidPrice).then(1).otherwise(0).max().eq(1);

        return queryFactory
            .select(Projections.constructor(DirectCategoryAvailability.class, productCategoryEntity.categoryId, hasInvalidPrice))
            .from(productCategoryEntity)
            .innerJoin(productEntity).on(productEntity.id.eq(productCategoryEntity.productId))
            .innerJoin(sku).on(sku.productId.eq(productEntity.id))
            .innerJoin(stock).on(stock.skuId.eq(sku.id))
            .where(productCategoryEntity.categoryId.in(categoryIds), visibleToCustomer(),
                productEntity.saleStatus.eq(SaleStatus.ON_SALE), productEntity.salePriceCurrency.eq(currency),
                SkuCustomRepositoryImpl.onSale(sku), SkuCustomRepositoryImpl.inStock(stock))
            .groupBy(productCategoryEntity.categoryId)
            .fetch();
    }

    @Override
    public Optional<Instant> findFirstRegisteredAt(long memberId) {
        return Optional.ofNullable(queryFactory.select(productEntity.createdAt.min()).from(productEntity)
            .where(notDeleted(), productEntity.createdByMemberId.eq(memberId)).fetchOne());
    }

    /**
     * 전체 건수를 세지 않는 Slice 다 — {@code size + 1} 건을 읽어 다음 페이지 유무만 본다.
     *
     * <p>카테고리 필터는 {@code product_category} 에 EXISTS 로 건다. JOIN 하면 한 상품이 고른 카테고리 여러 곳에 진열됐을 때
     * 행이 겹쳐 같은 상품이 두 번 나오고 페이지 크기가 어긋난다.
     *
     * <p>검색어는 국문명 또는 영문명 부분 일치다({@link #nameOrNameEnContains}). 앞이 열린 {@code like} 라 인덱스를 타지 않는다 —
     * 노출 · 카테고리 조건과 함께 product 표 스캔을 상품 수 규모에서 받아들인다.
     *
     * <p>빈 카테고리 집합 검사는 방어용이다 — "빈 집합이면 쿼리 없이 빈 Slice" 계약은 어댑터({@code ProductRepositoryAdapter})가 지킨다.
     */
    @Override
    public Slice<ProductListQueryResult> searchVisible(ProductSearchCriteria criteria) {
        PageRequest pageRequest = PageRequest.of(criteria.page(), criteria.size());
        Set<Long> categoryIds = criteria.categoryIds();
        if (categoryIds != null && categoryIds.isEmpty()) {
            return new SliceImpl<>(List.of(), pageRequest, false);
        }

        List<ProductListQueryResult> rows = queryFactory
            .select(listRow())
            .from(productEntity)
            .where(visibleToCustomer(), nameOrNameEnContains(criteria.keyword()), displayedInAny(categoryIds))
            .orderBy(orderOf(criteria.sortType()))
            .offset(pageRequest.getOffset())
            .limit(criteria.size() + 1L)
            .fetch();

        boolean hasNext = rows.size() > criteria.size();
        List<ProductListQueryResult> contents = hasNext ? rows.subList(0, criteria.size()) : rows;
        return new SliceImpl<>(List.copyOf(contents), pageRequest, hasNext);
    }

    /**
     * 목록과 같은 프로젝션({@link #listRow()}) · 같은 노출 조건({@link #visibleToCustomer()})으로 아이디 묶음을 읽는다 — PK in 절이다.
     * 빈 컬렉션 검사는 어댑터({@code ProductRepositoryAdapter})가 한다.
     */
    @Override
    public List<ProductListQueryResult> findVisibleListRowsByIds(Collection<Long> productIds) {
        return List.copyOf(queryFactory
            .select(listRow())
            .from(productEntity)
            .where(productEntity.id.in(productIds), visibleToCustomer())
            .orderBy(productEntity.id.asc())
            .fetch());
    }

    /**
     * 명시 통화 목록(#20 C2) — {@link #searchVisible} 의 조건에 "그 통화로 판다"({@link #soldIn})를 WHERE 로 더한다. 거른 뒤 offset · limit 이라
     * 페이지 크기 · hasNext 가 그 통화로 파는 상품 기준이다. 그 통화 상품 가격행은 left join 한다 — {@code uk_product_price_product_id_sale_price_currency}
     * 라 상품 행이 늘지 않는다. 금액은 CASE 프로젝션 대신 원시 컬럼으로 읽어 {@link #currencyRow} 가 고른다.
     *
     * <p>가격 정렬({@link #currencyOrderOf})은 그 통화 기본 판매가 CASE 식이라 인덱스를 타지 않는다 — 거른 행의 top-N 정렬을 상품 수 규모에서 받아들인다.
     * PostgreSQL 은 {@link #soldIn} 의 EXISTS 를 그 통화 SKU 가격행 전체의 hashed SubPlan 으로 풀어 비용이 페이지 크기가 아니라 그 통화 SKU 수에 비례한다
     * (상품 2,000 · SKU 2만 로컬 실측 약 30 ms, {@code usd-pricing-guide.md} §7 "C2 구현 범위").
     */
    @Override
    public Slice<ProductListQueryResult> searchVisibleSoldIn(ProductSearchCriteria criteria, CurrencyCode currency) {
        PageRequest pageRequest = PageRequest.of(criteria.page(), criteria.size());
        Set<Long> categoryIds = criteria.categoryIds();
        if (categoryIds != null && categoryIds.isEmpty()) {
            return new SliceImpl<>(List.of(), pageRequest, false);
        }

        QProductPriceEntity price = new QProductPriceEntity("currencyPrice");
        List<ProductListQueryResult> rows = queryFactory
            .select(currencyListColumns(price))
            .from(productEntity)
            .leftJoin(price).on(price.productId.eq(productEntity.id), price.salePriceCurrency.eq(currency))
            .where(visibleToCustomer(), soldIn(currency, price), nameOrNameEnContains(criteria.keyword()), displayedInAny(categoryIds))
            .orderBy(currencyOrderOf(criteria.sortType(), currency, price))
            .offset(pageRequest.getOffset())
            .limit(criteria.size() + 1L)
            .fetch()
            .stream()
            .map(row -> currencyRow(row, currency, price))
            .toList();

        boolean hasNext = rows.size() > criteria.size();
        List<ProductListQueryResult> contents = hasNext ? rows.subList(0, criteria.size()) : rows;
        return new SliceImpl<>(List.copyOf(contents), pageRequest, hasNext);
    }

    /** {@link #findVisibleListRowsByIds} 의 명시 통화판(#20 C2) — 판정 · 금액은 {@link #searchVisibleSoldIn} 과 같다. 빈 컬렉션 검사는 어댑터가 한다. */
    @Override
    public List<ProductListQueryResult> findVisibleListRowsByIdsSoldIn(Collection<Long> productIds, CurrencyCode currency) {
        QProductPriceEntity price = new QProductPriceEntity("currencyPrice");
        return queryFactory
            .select(currencyListColumns(price))
            .from(productEntity)
            .leftJoin(price).on(price.productId.eq(productEntity.id), price.salePriceCurrency.eq(currency))
            .where(productEntity.id.in(productIds), visibleToCustomer(), soldIn(currency, price))
            .orderBy(productEntity.id.asc())
            .fetch()
            .stream()
            .map(row -> currencyRow(row, currency, price))
            .toList();
    }

    @Override
    public Optional<ProductEntity> findVisibleById(long productId) {
        return Optional.ofNullable(queryFactory
            .selectFrom(productEntity)
            .where(productEntity.id.eq(productId), visibleToCustomer())
            .fetchOne());
    }

    /**
     * 어드민 상품 목록 — 숨김 상품을 포함하고 삭제(soft delete) 상품은 늘 뺀다(삭제 상품을 보는 필터는 없다). 전체 건수를 센다.
     * 목록 1번 + count 1번이고, 첫 페이지가 다 차지 않으면 count 를 건너뛴다 ({@link PageableExecutionUtils#getPage}).
     *
     * <p>조건은 모두 product 행 기준이다. 카테고리는 {@code product_category} EXISTS({@code idx_product_category_category_id_product_id}),
     * 판매 가능 상태는 sku EXISTS({@code uk_sku_product_id_option_value_key} 선두 product_id) · stock PK 로 건다 — JOIN 하지 않아 행이 겹치지 않고
     * count 가 상품 수 그대로다. 상품명 부분 일치는 앞이 열린 {@code like} 라 인덱스를 타지 않는다 — 어드민 전용 · 상품 수 규모에서 product 표 스캔을 받아들인다.
     *
     * <p>빈 카테고리 집합 검사는 방어용이다 — "빈 집합이면 쿼리 없이 빈 Page" 계약은 어댑터({@code ProductRepositoryAdapter})가 지킨다.
     */
    @Override
    public Page<ProductAdminListQueryResult> searchForAdmin(ProductAdminSearchCriteria criteria) {
        PageRequest pageRequest = PageRequest.of(criteria.page(), criteria.size());
        Set<Long> categoryIds = criteria.categoryIds();
        if (categoryIds != null && categoryIds.isEmpty()) {
            return new PageImpl<>(List.of(), pageRequest, 0);
        }

        // 목록 · count 가 같은 배열을 쓴다 — 삭제 제외도 여기 한 번만 건다
        Predicate[] conditions = {
            notDeleted(),
            nameContains(criteria.keyword()),
            displayedInAny(categoryIds),
            criteria.saleStatus() == null ? null : productEntity.saleStatus.eq(criteria.saleStatus()),
            criteria.visible() == null ? null : productEntity.visible.eq(criteria.visible()),
            availabilityIs(criteria.availability())
        };

        List<ProductAdminListQueryResult> rows = queryFactory
            .select(Projections.constructor(
                ProductAdminListQueryResult.class,
                productEntity.id, productEntity.name, productEntity.salePriceAmount, productEntity.salePriceCurrency,
                productEntity.listPriceAmount, productEntity.listPriceCurrency, productEntity.saleStatus, productEntity.visible, productEntity.updatedAt
            ))
            .from(productEntity)
            .where(conditions)
            .orderBy(adminOrderOf(criteria.sortType()))
            .offset(pageRequest.getOffset())
            .limit(criteria.size())
            .fetch();

        JPAQuery<Long> count = queryFactory.select(productEntity.count()).from(productEntity).where(conditions);
        return PageableExecutionUtils.getPage(List.copyOf(rows), pageRequest, count::fetchOne);
    }

    /**
     * 고객 상품 카드 한 행의 프로젝션 — 목록({@link #searchVisible})과 전시 상품 카드({@link #findVisibleListRowsByIds})가 함께 쓴다.
     * {@link ProductListQueryResult} 에 칸을 더하면 여기 한 곳만 고친다 — 두 벌로 두면 한쪽만 고쳐져 런타임에 생성자를 못 찾는다(#61 리베이스에서 실제로 났다).
     */
    private static ConstructorExpression<ProductListQueryResult> listRow() {
        return Projections.constructor(
            ProductListQueryResult.class,
            productEntity.id, productEntity.name, productEntity.salePriceAmount, productEntity.salePriceCurrency,
            productEntity.listPriceAmount, productEntity.listPriceCurrency, productEntity.saleStatus, productEntity.customOrder,
            productEntity.preorder, productEntity.nameEn
        );
    }

    /** 명시 통화 카드 한 행의 원시 컬럼 — {@link #listRow()} 의 칸 순서에 그 통화 상품 가격행 금액을 붙인다. */
    private static Expression<?>[] currencyListColumns(QProductPriceEntity price) {
        return new Expression<?>[] {
            productEntity.id, productEntity.name, productEntity.salePriceAmount, productEntity.salePriceCurrency,
            productEntity.listPriceAmount, productEntity.listPriceCurrency, productEntity.saleStatus, productEntity.customOrder,
            productEntity.preorder, productEntity.nameEn, price.salePriceAmount, price.listPriceAmount, price.listPriceCurrency
        };
    }

    /**
     * 기준통화가 그 통화면 legacy 컬럼, 아니면 그 통화 상품 가격행 금액으로 {@link ProductListQueryResult} 를 만든다 — 통화는 늘 요청 통화다.
     * 가격행이 없는 행은 {@link #soldIn} 이 이미 뺐다.
     */
    private static ProductListQueryResult currencyRow(Tuple row, CurrencyCode currency, QProductPriceEntity price) {
        boolean baseCurrency = row.get(productEntity.salePriceCurrency) == currency;
        Long saleAmount = baseCurrency ? row.get(productEntity.salePriceAmount) : row.get(price.salePriceAmount);
        return new ProductListQueryResult(
            Objects.requireNonNull(row.get(productEntity.id)), row.get(productEntity.name), Objects.requireNonNull(saleAmount, "salePriceAmount"), currency,
            baseCurrency ? row.get(productEntity.listPriceAmount) : row.get(price.listPriceAmount),
            baseCurrency ? row.get(productEntity.listPriceCurrency) : row.get(price.listPriceCurrency),
            row.get(productEntity.saleStatus), Boolean.TRUE.equals(row.get(productEntity.customOrder)), Boolean.TRUE.equals(row.get(productEntity.preorder)),
            row.get(productEntity.nameEn)
        );
    }

    /**
     * 고객이 고른 통화로 파는 상품 — 같은 통화 상세가 404 가 아닌 조건과 같다(#20 C2, {@code ProductDetailProcessor#getDetail}).
     * 기준통화가 그 통화면 판다. 아니면 그 통화 상품 가격행(left join 된 {@code price})이 있고 {@link #hasVisibleSkuPricedIn} 이다.
     * 판매 상태 · 재고는 조건이 아니다 — 카드의 판매 상태로 알린다.
     *
     * <p>같은 규칙의 Java 구현이 {@code ProductDetailProcessor#getDetail} 의 은퇴 판정({@code retiredValueIds}) · {@code currencyPrices} 의 404 다 — 한쪽을 바꾸면
     * 다른 쪽도 함께 바꾼다. 둘이 갈라지면 {@code PriceSourceSnapshotIntegrationTest} 의 대조 행렬이 깨진다.
     */
    private static BooleanExpression soldIn(CurrencyCode currency, QProductPriceEntity price) {
        return productEntity.salePriceCurrency.eq(currency).or(price.id.isNotNull().and(hasVisibleSkuPricedIn(currency)));
    }

    /**
     * 그 통화 SKU 가격행이 있으면서 고객에게 보이는 SKU 가 하나 이상인가. 보이는 SKU = 은퇴 옵션 값을 하나도 쓰지 않는다 — 값이 은퇴했거나 값의 그룹이 은퇴했으면 은퇴다
     * (상세의 은퇴 판정과 같다: 같은 상품의 값만 보고, 그룹은 같은 상품의 그룹일 때만 본다).
     *
     * <p>{@code sku.option_value_key} 는 값 아이디를 쉼표로 이은 문자열이라, 양쪽을 쉼표로 감싼 키에 {@code ,값아이디,} 토큰이 있는지 {@code like} 로 본다 —
     * 값 1 과 키 {@code 11} 은 맞지 않는다. 아이디는 숫자라 {@code %} · {@code _} 가 섞이지 않는다. 바깥 EXISTS 의 SKU 는
     * {@code uk_sku_product_id_option_value_key}(선두 product_id)로 상품 단위로 찾고, 그 통화 SKU 가격행은 {@code uk_sku_price_sku_id_additional_price_currency} 로 붙인다.
     * 안쪽 EXISTS 의 옵션 값은 {@code idx_product_option_value_product_id} 로 상품 단위로 읽고, 그룹은 PK 로 붙인다.
     */
    private static BooleanExpression hasVisibleSkuPricedIn(CurrencyCode currency) {
        QSkuEntity sku = new QSkuEntity("currencySku");
        QSkuPriceEntity skuPrice = new QSkuPriceEntity("currencySkuPrice");
        QProductOptionValueEntity value = new QProductOptionValueEntity("retiredValue");
        QProductOptionGroupEntity group = new QProductOptionGroupEntity("retiredGroup");
        StringExpression wrappedKey = Expressions.asString(",").concat(sku.optionValueKey).concat(",");
        StringExpression token = Expressions.asString("%,").concat(value.id.stringValue()).concat(",%");
        BooleanExpression usesRetiredValue = JPAExpressions.selectOne()
            .from(value)
            .leftJoin(group).on(group.id.eq(value.optionGroupId), group.productId.eq(value.productId))
            .where(value.productId.eq(sku.productId), value.retiredAt.isNotNull().or(group.retiredAt.isNotNull()), wrappedKey.like(token))
            .exists();
        return JPAExpressions.selectOne()
            .from(sku)
            .innerJoin(skuPrice).on(skuPrice.skuId.eq(sku.id), skuPrice.additionalPriceCurrency.eq(currency))
            .where(sku.productId.eq(productEntity.id), usesRetiredValue.not())
            .exists();
    }

    /** 명시 통화 정렬 — 가격순은 그 통화 기본 판매가(기준통화면 legacy, 아니면 가격행), 같은 값끼리는 최신순. 최신순은 {@link #orderOf} 와 같다. */
    private static OrderSpecifier<?>[] currencyOrderOf(ProductSortType sortType, CurrencyCode currency, QProductPriceEntity price) {
        NumberExpression<Long> salePrice = new CaseBuilder()
            .when(productEntity.salePriceCurrency.eq(currency)).then(productEntity.salePriceAmount)
            .otherwise(price.salePriceAmount);
        return switch (sortType) {
            case NEWEST -> new OrderSpecifier<?>[] {productEntity.id.desc()};
            case PRICE_ASC -> new OrderSpecifier<?>[] {salePrice.asc(), productEntity.id.desc()};
            case PRICE_DESC -> new OrderSpecifier<?>[] {salePrice.desc(), productEntity.id.desc()};
        };
    }

    /**
     * 삭제되지 않은 상품이 이 카테고리를 진열 또는 대표 카테고리로 쓰는가 (어드민 카테고리 삭제 판정) — 숨김 · 판매 종료 상품은 센다.
     *
     * <p>진열 카테고리({@code product_category} → product 조인, {@code idx_product_category_category_id_product_id} 선두)를 먼저 보고,
     * 없을 때만 대표 카테고리를 본다 — 불변식(대표는 진열에도 있다)이 지켜진 데이터면 첫 질의에서 끝난다. {@code product.category_id} 에는 인덱스가 없어
     * 두 번째 질의는 표를 훑는다. 어드민 카테고리 삭제에서만 부르므로 인덱스를 더하지 않는다. 둘 다 한 행만 읽는다({@code limit 1}).
     */
    @Override
    public boolean existsLiveProductInCategory(long categoryId) {
        Integer displayed = queryFactory
            .selectOne()
            .from(productCategoryEntity)
            .innerJoin(productEntity).on(productEntity.id.eq(productCategoryEntity.productId))
            .where(productCategoryEntity.categoryId.eq(categoryId), notDeleted())
            .fetchFirst();
        if (displayed != null) {
            return true;
        }
        return queryFactory
            .selectOne()
            .from(productEntity)
            .where(productEntity.categoryId.eq(categoryId), notDeleted())
            .fetchFirst() != null;
    }

    /** 이 아이디 중 삭제되지 않은 상품이 있는가 — 숨김 · 판매 종료 상품은 센다. */
    @Override
    public boolean existsLiveProductByIds(Collection<Long> productIds) {
        return queryFactory
            .selectOne()
            .from(productEntity)
            .where(productEntity.id.in(productIds), notDeleted())
            .fetchFirst() != null;
    }

    /**
     * 고객에게 보이는 상품 조건 — 노출 중이고 삭제되지 않았다. <b>모든 고객 쿼리가 이것을 쓴다</b> — 노출 조건이 늘면 여기만 고친다.
     * 삭제 상품은 DB check({@code ck_product_deleted_hidden})로 숨김이지만, 고객 경로는 그 check 에 기대지 않고 삭제 조건을 명시한다.
     */
    private static BooleanExpression visibleToCustomer() {
        return productEntity.visible.isTrue().and(notDeleted());
    }

    private static BooleanExpression notDeleted() {
        return productEntity.deletedAt.isNull();
    }

    private static BooleanExpression displayedInAny(Set<Long> categoryIds) {
        if (categoryIds == null) {
            return null;
        }
        return JPAExpressions.selectOne()
            .from(productCategoryEntity)
            .where(productCategoryEntity.productId.eq(productEntity.id), productCategoryEntity.categoryId.in(categoryIds))
            .exists();
    }

    private static OrderSpecifier<?>[] orderOf(ProductSortType sortType) {
        return switch (sortType) {
            case NEWEST -> new OrderSpecifier<?>[] {productEntity.id.desc()};
            case PRICE_ASC -> new OrderSpecifier<?>[] {productEntity.salePriceAmount.asc(), productEntity.id.desc()};
            case PRICE_DESC -> new OrderSpecifier<?>[] {productEntity.salePriceAmount.desc(), productEntity.id.desc()};
        };
    }

    /**
     * 상품명 부분 일치(대소문자 무시). QueryDSL 이 {@code %} · {@code _} · 이스케이프 문자를 이스케이프해 {@code like ... escape '!'} 로 보낸다 —
     * 검색어의 {@code %} 는 와일드카드가 아니라 글자다.
     */
    private static BooleanExpression nameContains(String keyword) {
        return keyword == null ? null : productEntity.name.containsIgnoreCase(keyword);
    }

    /**
     * 고객 목록 검색어 — 국문명 또는 영문명 부분 일치(대소문자 무시). 영문명이 null 인 행은 그쪽 비교가 SQL NULL 이라 국문명으로만 맞는다.
     * 검색어의 {@code %} · {@code _} 는 QueryDSL 이 escape 해 글자로 찾는다(어드민 {@link #nameContains} 와 같다).
     */
    private static BooleanExpression nameOrNameEnContains(String keyword) {
        return keyword == null ? null : productEntity.name.containsIgnoreCase(keyword).or(productEntity.nameEn.containsIgnoreCase(keyword));
    }

    /**
     * 재고를 반영한 판매 가능 상태 조건 — {@code SaleAvailability#ofProduct} 를 SQL 로 옮긴 것이다. 목록 항목의 상태는 같은 규칙을 SKU 집계
     * ({@code SkuCustomRepositoryImpl#aggregateByProductIds})로 계산하므로, 판매중 · 재고 있음 판정은 그쪽 식({@code onSale} · {@code inStock})을 함께 쓴다.
     *
     * <ul>
     *   <li>판매 종료 = 상품이 판매 종료이거나 판매중 SKU 가 없다(SKU 0건 포함)</li>
     *   <li>판매중 = 상품이 판매중이고 구매 가능한 SKU(판매중 + 재고 있음)가 있다</li>
     *   <li>품절 = 상품이 판매중이고 판매중 SKU 는 있지만 구매 가능한 SKU 는 없다 — 재고 행이 없는 SKU 는 품절이다</li>
     * </ul>
     */
    private static BooleanExpression availabilityIs(SaleAvailability availability) {
        if (availability == null) {
            return null;
        }
        return switch (availability) {
            case ON_SALE -> productEntity.saleStatus.eq(SaleStatus.ON_SALE).and(hasPurchasableSku());
            case SOLD_OUT -> productEntity.saleStatus.eq(SaleStatus.ON_SALE).and(hasOnSaleSku()).and(hasPurchasableSku().not());
            case STOP_SELLING -> productEntity.saleStatus.eq(SaleStatus.STOP_SELLING).or(hasOnSaleSku().not());
        };
    }

    private static BooleanExpression hasOnSaleSku() {
        QSkuEntity sku = new QSkuEntity("onSaleSku");
        return JPAExpressions.selectOne()
            .from(sku)
            .where(sku.productId.eq(productEntity.id), SkuCustomRepositoryImpl.onSale(sku))
            .exists();
    }

    /** stock 은 PK 가 sku_id 라 SKU 마다 많아야 한 행이다. 재고 행이 없는 SKU 는 inner join 에서 빠져 품절로 센다. */
    private static BooleanExpression hasPurchasableSku() {
        QSkuEntity sku = new QSkuEntity("purchasableSku");
        QStockEntity stock = new QStockEntity("purchasableStock");
        return JPAExpressions.selectOne()
            .from(sku)
            .innerJoin(stock).on(stock.skuId.eq(sku.id))
            .where(sku.productId.eq(productEntity.id), SkuCustomRepositoryImpl.onSale(sku), SkuCustomRepositoryImpl.inStock(stock))
            .exists();
    }

    private static OrderSpecifier<?>[] adminOrderOf(ProductAdminSortType sortType) {
        return switch (sortType) {
            case NEWEST -> new OrderSpecifier<?>[] {productEntity.id.desc()};
            case NAME_ASC -> new OrderSpecifier<?>[] {productEntity.name.asc(), productEntity.id.desc()};
        };
    }
}
