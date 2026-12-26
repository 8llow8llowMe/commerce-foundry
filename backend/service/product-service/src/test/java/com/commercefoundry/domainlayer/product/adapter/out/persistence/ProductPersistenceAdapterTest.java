package com.commercefoundry.domainlayer.product.adapter.out.persistence;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductCategoryEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductCustomOrderFieldEntity;
import com.commercefoundry.domainlayer.category.adapter.out.persistence.CategoryRepositoryAdapter;
import com.commercefoundry.domainlayer.category.adapter.out.persistence.repository.CategoryRepository;
import com.commercefoundry.domainlayer.category.application.mapper.CategoryMapperImpl;
import com.commercefoundry.domainlayer.category.application.service.processor.CategoryProcessor;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.CategoryAvailabilityResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.presenter.CategoryAvailabilityPresenter;
import com.commercefoundry.domainlayer.product.application.service.CategoryAvailabilityFacade;
import com.commercefoundry.domainlayer.product.application.service.processor.CategoryAvailabilityProcessor;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductImageEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductOptionGroupEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductOptionValueEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.StockEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.application.mapper.ProductCustomOrderFieldMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.ProductImageMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.ProductMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.ProductOptionMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.SkuMapperImpl;
import com.commercefoundry.domainlayer.product.application.mapper.StockMapperImpl;
import com.commercefoundry.domainlayer.product.application.model.ProductAdminSearchCriteria;
import com.commercefoundry.domainlayer.product.application.model.ProductAdminSortType;
import com.commercefoundry.domainlayer.product.application.model.ProductSearchCriteria;
import com.commercefoundry.domainlayer.product.application.model.ProductSortType;
import com.commercefoundry.domainlayer.product.application.port.out.ProductCategoryRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductCustomOrderFieldRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductImageRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductOptionRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.StockRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductAdminListQueryResult;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductCategoryIdQueryResult;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductListQueryResult;
import com.commercefoundry.domainlayer.product.application.port.out.query.SkuAggregateQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.CustomOrderField;
import com.commercefoundry.domainlayer.product.domain.model.CustomOrderInputType;
import com.commercefoundry.domainlayer.product.domain.model.HsCode;
import com.commercefoundry.domainlayer.product.domain.model.ImageType;
import com.commercefoundry.domainlayer.product.domain.model.OptionGroup;
import com.commercefoundry.domainlayer.product.domain.model.OptionValue;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.ProductImage;
import com.commercefoundry.domainlayer.product.domain.model.SaleAvailability;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.SkuOptionKey;
import com.commercefoundry.domainlayer.product.domain.model.Stock;
import com.commercefoundry.global.config.ProductServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Slice;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 상품 영속성 어댑터를 실제 PostgreSQL 에 질의해 본다 — QueryDSL · 파생 쿼리는 컴파일로 검증되지 않는다 ({@code coding-conventions.md} §9-5).
 *
 * <p>스키마는 DDL 스냅숏을 init script 로 적용하고 {@code ddl-auto=validate} 로 엔티티와 대조한다. 컨텍스트가 뜨면 스냅숏과 매핑이 맞는 것이다.
 * Docker 없는 로컬은 건너뛰고, CI 에서는 Docker 가 없으면 실패한다 ({@link EnabledWithDockerOrOnCi}).
 */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=product",
    "spring.cloud.discovery.enabled=false",
    "eureka.client.enabled=false"
})
@Import({
    QuerydslConfigurer.class, ProductServiceFeaturesConfig.class,
    ProductRepositoryAdapter.class, ProductCategoryRepositoryAdapter.class, ProductOptionRepositoryAdapter.class, SkuRepositoryAdapter.class, StockRepositoryAdapter.class,
    ProductImageRepositoryAdapter.class, ProductCustomOrderFieldRepositoryAdapter.class,
    ProductMapperImpl.class, ProductOptionMapperImpl.class, SkuMapperImpl.class, StockMapperImpl.class,
    ProductImageMapperImpl.class, ProductCustomOrderFieldMapperImpl.class
})
class ProductPersistenceAdapterTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/product-schema.sql");

    // 고객에게 보이는 상품은 101 · 102 · 103 · 105 다. 104 는 숨김이다. 108 은 삭제(soft delete)라 고객 · 어드민 목록 어디에도 없다.
    //   상품  판매가   노출  판매 상태      진열 카테고리
    //   101  10,000   O    ON_SALE       10
    //   102  20,000   O    STOP_SELLING  10, 11   ← 두 카테고리에 진열
    //   103  10,000   O    ON_SALE       11       ← 101 과 같은 가격 (동률은 아이디 내림차순)
    //   104   5,000   X    ON_SALE       10
    //   105  30,000   O    ON_SALE       12
    //   108   1,000   X    STOP_SELLING  10       ← 삭제. 이름 "상품 108" 이 키워드 "상품 10" 에도 걸리지만 빠진다
    @Test
    void versionedDeleteMergePreservesHeaderAndRejectsStaleSnapshot() {
        Product original = productRepositoryPort.findAllByIdsIncludingHidden(List.of(101L)).getFirst();
        Instant createdAt = entityManager.find(ProductEntity.class, 101L).getCreatedAt();
        productRepositoryPort.update(original.softDelete(DELETED_AT));
        entityManager.clear();
        Product deleted = productRepositoryPort.findAllByIdsIncludingHidden(List.of(101L)).getFirst();
        assertThat(deleted).usingRecursiveComparison().ignoringFields("visible", "saleStatus", "deletedAt", "version").isEqualTo(original);
        assertThat(deleted.version()).isEqualTo(original.version() + 1);
        assertThat(entityManager.find(ProductEntity.class, 101L).getCreatedAt()).isEqualTo(createdAt);
        assertThat(entityManager.find(SkuEntity.class, 1001L)).isNotNull();
        assertThat(entityManager.find(StockEntity.class, 1001L).getAvailableQuantity()).isEqualTo(3);
        assertThat(entityManager.find(ProductImageEntity.class, 4001L)).isNotNull();
        assertThat(entityManager.find(ProductOptionGroupEntity.class, 3001L)).isNotNull();
        assertThat(entityManager.find(ProductCategoryEntity.class, 9001L)).isNotNull();
        assertThat(productRepositoryPort.findVisibleById(101L)).isEmpty();
        assertThatThrownBy(() -> productRepositoryPort.update(original.softDelete(DELETED_AT)))
            .isInstanceOfSatisfying(com.commercefoundry.domainlayer.product.application.exception.ProductException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT));
    }


    private static final String LONG_DESCRIPTION = "<p>" + "가".repeat(5_000) + "</p>";
    private static final Instant DELETED_AT = Instant.parse("2026-10-20T00:00:00Z");

    @Autowired
    private TestEntityManager entityManager;

    @Autowired
    private ProductRepository factRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Test
    @DisplayName("온보딩 사실: 구매 가능한 노출 상품만 storeReady, 본인 최초 시각은 미삭제 등록 상품만 계산")
    void productRegistrationFactQueries() {
        persistAll(product(110L, 1_000L, false, SaleStatus.ON_SALE).createdByMemberId(7L).build());
        persistAll(product(111L, 1_000L, true, SaleStatus.STOP_SELLING).createdByMemberId(7L).build());
        persistAll(product(112L, 1_000L, true, SaleStatus.ON_SALE).createdByMemberId(8L).build());
        persistAll(product(113L, 1_000L, false, SaleStatus.STOP_SELLING).deletedAt(DELETED_AT).createdByMemberId(9L).build());
        entityManager.flush();

        // 등록 순서와 무관하게 해당 운영자의 가장 이른 미삭제 상품 등록 시각을 낸다.
        entityManager.getEntityManager().createNativeQuery("update product.product set created_at = '2026-10-02 00:00:00+00' where id = 110")
            .executeUpdate();
        entityManager.getEntityManager().createNativeQuery("update product.product set created_at = '2026-10-01 00:00:00+00' where id = 111")
            .executeUpdate();
        entityManager.clear();

        assertThat(factRepository.existsPurchasableProduct()).isTrue(); // 101만 구매 가능; 103 품절, 104 숨김
        assertThat(factRepository.findFirstRegisteredAt(7L)).contains(Instant.parse("2026-10-01T00:00:00Z"));
        assertThat(factRepository.findFirstRegisteredAt(9L)).isEmpty(); // 삭제 상품 제외
        assertThat(factRepository.findFirstRegisteredAt(10L)).isEmpty(); // 다른 운영자 · null 등록자 제외

        entityManager.getEntityManager().createNativeQuery("update product.product set visible = false where id = 101").executeUpdate();
        entityManager.clear();
        assertThat(factRepository.existsPurchasableProduct()).isFalse();
    }

    @Autowired
    private ProductRepositoryPort productRepositoryPort;

    @Autowired
    private ProductOptionRepositoryPort productOptionRepositoryPort;

    @Autowired
    private SkuRepositoryPort skuRepositoryPort;

    @Autowired
    private StockRepositoryPort stockRepositoryPort;

    @Autowired
    private ProductImageRepositoryPort productImageRepositoryPort;

    @Autowired
    private ProductCustomOrderFieldRepositoryPort productCustomOrderFieldRepositoryPort;

    @Autowired
    private ProductCategoryRepositoryPort productCategoryRepositoryPort;

    @BeforeEach
    void setUp() {
        persistAll(
            product(101L, 10_000L, true, SaleStatus.ON_SALE).build(),
            product(102L, 20_000L, true, SaleStatus.STOP_SELLING)
                .listPriceAmount(25_000L).listPriceCurrency(KRW)
                .descriptionHtml(LONG_DESCRIPTION)
                .customOrder(true).customOrderNotice("치수를 입력하면 맞춰 제작합니다.").customOrderLeadTimeDays(14)
                .build(),
            product(103L, 10_000L, true, SaleStatus.ON_SALE).build(),
            product(104L, 5_000L, false, SaleStatus.ON_SALE).build(),
            product(105L, 30_000L, true, SaleStatus.ON_SALE).build(),
            deletedProduct(108L).build(),

            displayedIn(9001L, 101L, 10L),
            displayedIn(9002L, 102L, 10L),
            displayedIn(9003L, 102L, 11L),
            displayedIn(9004L, 103L, 11L),
            displayedIn(9005L, 104L, 10L),
            displayedIn(9006L, 105L, 12L),
            displayedIn(9090L, 108L, 10L),

            // 101: 판매중 SKU 추가금 0 하나 + 판매 종료 SKU 추가금 5,000 (집계에서 빠진다)
            // 102: 판매 종료 SKU 하나뿐   103: 판매중 SKU 추가금 0 · 1,000   104: 판매중 SKU 하나   105: SKU 없음
            sku(1001L, 101L, "2001", 0L, SaleStatus.ON_SALE),
            sku(1002L, 101L, "2002", 5_000L, SaleStatus.STOP_SELLING),
            sku(1003L, 102L, "", 3_000L, SaleStatus.STOP_SELLING),
            sku(1004L, 103L, "2003", 0L, SaleStatus.ON_SALE),
            sku(1005L, 103L, "2004", 1_000L, SaleStatus.ON_SALE),
            sku(1006L, 104L, "", 0L, SaleStatus.ON_SALE),

            // 재고 — 1001 수량 3 · 1002 수량 10(판매 종료라 구매 가능에 들지 않는다) · 1003 행 없음
            //        1004 수량 0 · 1005 행 없음 (103 은 판매중 SKU 가 모두 품절) · 1006 무제한(수량 0)
            stock(1001L, true, 3L),
            stock(1002L, true, 10L),
            stock(1004L, true, 0L),
            stock(1006L, false, 0L),

            optionGroup(3001L, 101L, "색상", 1),
            optionGroup(3002L, 101L, "사이즈", 0),
            optionGroup(3003L, 103L, "사이즈", 0),
            optionValue(2001L, 3001L, 101L, "빨강", 1),
            optionValue(2002L, 3001L, 101L, "파랑", 0),
            optionValue(2005L, 3002L, 101L, "M", 0),
            optionValue(2003L, 3003L, 103L, "S", 0),
            optionValue(2004L, 3003L, 103L, "M", 1),

            image(4001L, 101L, ImageType.THUMBNAIL, 0),
            image(4002L, 101L, ImageType.GALLERY, 1),
            image(4003L, 101L, ImageType.GALLERY, 0),
            image(4004L, 103L, ImageType.THUMBNAIL, 0),

            customOrderField(5001L, 102L, "chest", CustomOrderInputType.NUMBER, true,
                new BigDecimal("50.00"), new BigDecimal("150.00"), new BigDecimal("0.50"), 1),
            customOrderField(5002L, 102L, "memo", CustomOrderInputType.TEXT, false, null, new BigDecimal("200"), null, 0)
        );
    }

    @Test
    @DisplayName("시장별 진열 판정은 품절·빠진 재고·판매 종료·삭제·숨김을 빼고 크기와 무관하게 한 번에 조회한다")
    void directCategoryAvailability() {
        sql("insert into product.category (id, parent_id, name, display_order, visible, created_at, updated_at)"
            + " values (10, null, '부모', 0, true, now(), now()),"
            + " (11, 10, '자손', 1, false, now(), now()), (12, null, '빈 카테고리', 2, true, now(), now())");
        entityManager.flush();

        assertThat(productRepositoryPort.findDirectCategoryAvailability(List.of(10L, 11L, 12L), KRW))
            .extracting("categoryId").containsExactly(10L);

        // 재고는 두 번째 SKU에 있지만 가격 통화는 첫 번째 SKU만 맞는다.
        sql("update product.sku set additional_price_currency = 'USD' where id = 1005");
        persistAll(stock(1005L, false, 0L));
        entityManager.flush();
        assertThat(productRepositoryPort.findDirectCategoryAvailability(List.of(11L), KRW))
            .singleElement().extracting("hasInvalidPrice").isEqualTo(true);

        // 정상 SKU가 하나 생겨도 같은 범위 안의 가격 무결성 오류는 전달한다.
        sql("update product.stock set available_quantity = 1 where sku_id = 1004");
        assertThat(productRepositoryPort.findDirectCategoryAvailability(List.of(11L), KRW))
            .singleElement().extracting("hasInvalidPrice").isEqualTo(true);

        sql("update product.sku set additional_price_currency = 'KRW' where id = 1005");
        sql("update product.product set sale_price_amount = 9223372036854775807 where id = 103");
        assertThat(productRepositoryPort.findDirectCategoryAvailability(List.of(11L), KRW))
            .singleElement().extracting("hasInvalidPrice").isEqualTo(true);

        sql("update product.product set sale_price_amount = 0 where id = 103");
        sql("update product.stock set available_quantity = 0 where sku_id = 1004");
        persistAll(displayedIn(9091L, 103L, 10L));
        entityManager.flush();
        assertThat(productRepositoryPort.findDirectCategoryAvailability(List.of(10L, 11L, 12L), KRW))
            .extracting("categoryId").containsExactlyInAnyOrder(10L, 11L);
        assertThat(productRepositoryPort.findDirectCategoryAvailability(List.of(11L), KRW))
            .singleElement().extracting("hasInvalidPrice").isEqualTo(false);

        // 공개 부모의 적격 상품은 숨김 자손 진열에서만 온다.
        sql("delete from product.product_category where category_id = 10 and product_id in (101, 103)");
        sql("insert into product.category (id, parent_id, name, display_order, visible, created_at, updated_at)"
            + " values (13, 11, '숨김 아래 공개', 0, true, now(), now()), (14, null, '숨김 루트', 0, false, now(), now())");
        persistAll(displayedIn(9092L, 103L, 13L), displayedIn(9093L, 101L, 14L));
        entityManager.flush();
        CategoryAvailabilityFacade facade = new CategoryAvailabilityFacade(
            new CategoryProcessor(new CategoryRepositoryAdapter(categoryRepository, new CategoryMapperImpl()), null),
            new CategoryAvailabilityProcessor(productRepositoryPort), new CategoryAvailabilityPresenter()
        );
        assertThat(facade.getAvailability("KR")).containsExactly(new CategoryAvailabilityResponse("10", true), new CategoryAvailabilityResponse("12", false));
        sql("update product.sku set additional_price_currency = 'USD' where id = 1005");
        assertThatThrownBy(() -> facade.getAvailability("KR")).isInstanceOfSatisfying(ProductException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(ProductErrorCode.CATEGORY_AVAILABILITY_PRICE_INVALID));
        sql("update product.sku set additional_price_currency = 'KRW' where id = 1005");

        sql("update product.product set sale_price_currency = 'USD' where id = 103");
        sql("update product.sku set additional_price_currency = 'USD' where product_id = 103");
        assertThat(productRepositoryPort.findDirectCategoryAvailability(List.of(11L), KRW)).isEmpty();
        assertThat(facade.getAvailability("KR")).containsExactly(new CategoryAvailabilityResponse("10", false), new CategoryAvailabilityResponse("12", false));
        persistAll(displayedIn(9094L, 101L, 10L));
        entityManager.flush();

        sql("insert into product.category (id, name, display_order, visible, created_at, updated_at)"
            + " select id, '합성 카테고리 ' || id, 0, true, now(), now() from generate_series(1000, 1199) id");
        var statistics = entityManager.getEntityManager().getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        boolean wasEnabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            long before = statistics.getPrepareStatementCount();
            assertThat(productRepositoryPort.findDirectCategoryAvailability(List.of(10L), KRW)).hasSize(1);
            assertThat(statistics.getPrepareStatementCount() - before).isEqualTo(1);

            List<Long> expanded = new ArrayList<>(LongStream.range(1000, 1200).boxed().toList());
            expanded.add(10L);
            before = statistics.getPrepareStatementCount();
            assertThat(productRepositoryPort.findDirectCategoryAvailability(expanded, KRW)).hasSize(1);
            assertThat(statistics.getPrepareStatementCount() - before).isEqualTo(1);

            before = statistics.getPrepareStatementCount();
            assertThat(facade.getAvailability("KR")).hasSize(202).contains(new CategoryAvailabilityResponse("10", true));
            assertThat(statistics.getPrepareStatementCount() - before).isEqualTo(2);
        } finally {
            statistics.setStatisticsEnabled(wasEnabled);
        }
    }

    private void sql(String statement) {
        entityManager.getEntityManager().createNativeQuery(statement).executeUpdate();
    }

    @Test
    @DisplayName("스키마: 스냅숏 DDL 위에서 validate 로 컨텍스트가 뜨고, 감사 시각과 긴 상세 설명(text)이 저장되며 새 행의 버전은 0 이다")
    void schema() {
        ProductEntity saved = entityManager.find(ProductEntity.class, 102L);

        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getUpdatedAt()).isNotNull();
        assertThat(saved.getDescriptionHtml()).isEqualTo(LONG_DESCRIPTION);
        assertThat(saved.getVersion()).as("버전이 null 인 새 행은 persist 되고 0 으로 저장된다").isZero();
        assertThat(saved.getDeletedAt()).isNull();
        assertThat(saved.getCreatedByMemberId()).as("등록자 칸은 null 을 허용한다 — 이관 · 시드 상품").isNull();
    }

    @Test
    @DisplayName("삭제 상품: 고객 상세 · 목록과 어드민 목록(목록 · count)에서 빠지고, internal · 어드민 아이디 조회에는 남는다")
    void deletedProductVisibility() {
        assertThat(productRepositoryPort.findVisibleById(108L)).isEmpty();
        assertThat(productRepositoryPort.searchVisible(criteria(null, ProductSortType.NEWEST, 0, 20)).getContent())
            .extracting(ProductListQueryResult::productId)
            .doesNotContain(108L);

        Page<ProductAdminListQueryResult> admin = productRepositoryPort.searchForAdmin(adminCriteria().build());
        assertThat(admin.getContent()).extracting(ProductAdminListQueryResult::productId).doesNotContain(108L);
        assertThat(admin.getTotalElements()).as("삭제 상품은 전체 건수에도 들지 않는다 (6 → 5)").isEqualTo(5);
        assertThat(productRepositoryPort.searchForAdmin(adminCriteria().page(0).size(1).build()).getTotalElements())
            .as("첫 페이지가 다 차서 따로 보내는 count 질의도 같은 조건이다")
            .isEqualTo(5);
        assertThat(adminIds(adminCriteria().visible(false))).as("삭제 상품은 숨김이지만 숨김 필터에도 나오지 않는다").containsExactly(104L);
        assertThat(adminIds(adminCriteria().saleStatus(SaleStatus.STOP_SELLING))).containsExactly(102L);

        assertThat(productRepositoryPort.findAllByIdsIncludingHidden(List.of(101L, 108L)))
            .as("서비스 간 SKU 조회 · 재고 선점이 쓰는 조회는 삭제 상품을 거르지 않는다 — 판정은 isOpenForSale")
            .extracting(Product::id, Product::isDeleted, Product::deletedAt)
            .containsExactlyInAnyOrder(tuple(101L, false, null), tuple(108L, true, DELETED_AT));
    }

    @Test
    @DisplayName("삭제되지 않은 상품 확인: 숨김 · 판매 종료는 세고 삭제 상품 · 없는 아이디는 세지 않으며, 많은 아이디는 나눠 끝까지 본다 (#1909)")
    void existsLiveByIdsCountsHiddenButNotDeleted() {
        assertThat(productRepositoryPort.existsLiveByIds(List.of(108L, 104L))).as("104 는 숨김").isTrue();
        assertThat(productRepositoryPort.existsLiveByIds(List.of(102L))).as("102 는 판매 종료").isTrue();
        assertThat(productRepositoryPort.existsLiveByIds(List.of(108L, 999_999L))).as("108 은 삭제").isFalse();
        assertThat(productRepositoryPort.existsLiveByIds(List.of())).isFalse();

        List<Long> manyMissing = LongStream.range(1_000_000L, 1_000_000L + 2L * ProductRepositoryAdapter.EXISTS_CHUNK).boxed().toList();
        assertThat(productRepositoryPort.existsLiveByIds(manyMissing)).isFalse();
        assertThat(productRepositoryPort.existsLiveByIds(Stream.concat(manyMissing.stream(), Stream.of(101L)).toList())).as("마지막 묶음").isTrue();
    }

    @Test
    @DisplayName("제약: 숨김 · 판매 종료인 삭제 상품은 저장된다 (ck_product_deleted_hidden)")
    void deletedHiddenStopSellingIsAccepted() {
        persistAll(deletedProduct(109L).build());

        ProductEntity saved = entityManager.find(ProductEntity.class, 109L);
        assertThat(saved.getDeletedAt()).isEqualTo(DELETED_AT);
        assertThat(saved.isVisible()).isFalse();
        assertThat(saved.getSaleStatus()).isEqualTo(SaleStatus.STOP_SELLING);
    }

    @Test
    @DisplayName("등록자: created_by_member_id 가 저장되고 도메인 Product 로 그대로 읽힌다 (#357 요청, 값 채우기는 등록 API)")
    void createdByMemberIdRoundTrip() {
        persistAll(product(110L, 1_000L, true, SaleStatus.ON_SALE).createdByMemberId(7L).build());

        assertThat(productRepositoryPort.findAllByIdsIncludingHidden(List.of(110L, 101L)))
            .extracting(Product::id, Product::createdByMemberId)
            .containsExactlyInAnyOrder(tuple(110L, 7L), tuple(101L, null));
    }

    @Test
    @DisplayName("제약: 노출 중인 삭제 상품은 저장되지 않는다 (ck_product_deleted_hidden)")
    void deletedVisibleIsRejected() {
        assertThatThrownBy(() -> persistAll(product(109L, 1_000L, true, SaleStatus.STOP_SELLING).deletedAt(DELETED_AT).build()))
            .rootCause()
            .hasMessageContaining("ck_product_deleted_hidden");
    }

    @Test
    @DisplayName("제약: 판매중인 삭제 상품은 숨김이어도 저장되지 않는다 (ck_product_deleted_hidden)")
    void deletedOnSaleIsRejected() {
        assertThatThrownBy(() -> persistAll(product(109L, 1_000L, false, SaleStatus.ON_SALE).deletedAt(DELETED_AT).build()))
            .rootCause()
            .hasMessageContaining("ck_product_deleted_hidden");
    }

    @Test
    @DisplayName("목록: 숨김 상품은 빠지고 판매 종료 상품은 남는다 — 최신순은 아이디 내림차순이다")
    void searchNewest() {
        Slice<ProductListQueryResult> slice = productRepositoryPort.searchVisible(criteria(null, ProductSortType.NEWEST, 0, 20));

        assertThat(slice.getContent()).extracting(ProductListQueryResult::productId).containsExactly(105L, 103L, 102L, 101L);
        assertThat(slice.hasNext()).isFalse();
    }

    @Test
    @DisplayName("아이디 묶음 목록 행(전시 · 룩 · 미리보기): 숨김(104) · 삭제(108) · 없는 아이디는 빠지고 아이디 오름차순이며, 목록과 같은 칸을 읽는다")
    void findVisibleListRowsByIds() {
        List<ProductListQueryResult> rows = productRepositoryPort.findVisibleListRowsByIds(List.of(105L, 104L, 108L, 102L, 999L));

        assertThat(rows).extracting(ProductListQueryResult::productId).containsExactly(102L, 105L);
        ProductListQueryResult discounted = rows.getFirst();
        assertThat(discounted.saleStatus()).isEqualTo(SaleStatus.STOP_SELLING);
        assertThat(discounted.listPriceAmount()).isEqualTo(25_000L);
        assertThat(discounted.customOrder()).isTrue();
        assertThat(productRepositoryPort.findVisibleListRowsByIds(List.of())).isEmpty();
    }

    @Test
    @DisplayName("목록: 가격순은 같은 가격을 아이디 내림차순으로 끊는다")
    void searchByPrice() {
        assertThat(productRepositoryPort.searchVisible(criteria(null, ProductSortType.PRICE_ASC, 0, 20)).getContent())
            .extracting(ProductListQueryResult::productId)
            .containsExactly(103L, 101L, 102L, 105L);
        assertThat(productRepositoryPort.searchVisible(criteria(null, ProductSortType.PRICE_DESC, 0, 20)).getContent())
            .extracting(ProductListQueryResult::productId)
            .containsExactly(105L, 102L, 103L, 101L);
    }

    @Test
    @DisplayName("목록: 카테고리 필터는 고른 카테고리 중 한 곳에라도 진열된 상품이고, 여러 곳에 진열돼도 한 번만 나온다")
    void searchByCategories() {
        assertThat(productRepositoryPort.searchVisible(criteria(Set.of(10L, 11L), ProductSortType.NEWEST, 0, 20)).getContent())
            .extracting(ProductListQueryResult::productId)
            .containsExactly(103L, 102L, 101L);
        assertThat(productRepositoryPort.searchVisible(criteria(Set.of(10L), ProductSortType.PRICE_ASC, 0, 20)).getContent())
            .extracting(ProductListQueryResult::productId)
            .containsExactly(101L, 102L);
        assertThat(productRepositoryPort.searchVisible(criteria(Set.of(12L), ProductSortType.NEWEST, 0, 20)).getContent())
            .extracting(ProductListQueryResult::productId)
            .containsExactly(105L);
        assertThat(productRepositoryPort.searchVisible(criteria(Set.of(99L), ProductSortType.NEWEST, 0, 20)).getContent()).isEmpty();
    }

    @Test
    @DisplayName("목록: 빈 카테고리 집합이면 빈 Slice 다")
    void searchWithEmptyCategories() {
        Slice<ProductListQueryResult> slice = productRepositoryPort.searchVisible(criteria(Set.of(), ProductSortType.NEWEST, 0, 20));

        assertThat(slice.getContent()).isEmpty();
        assertThat(slice.hasNext()).isFalse();
    }

    @Test
    @DisplayName("목록: size + 1 건을 읽어 다음 페이지 유무를 정한다")
    void slicing() {
        Slice<ProductListQueryResult> first = productRepositoryPort.searchVisible(criteria(null, ProductSortType.NEWEST, 0, 2));
        Slice<ProductListQueryResult> second = productRepositoryPort.searchVisible(criteria(null, ProductSortType.NEWEST, 1, 2));
        Slice<ProductListQueryResult> beyond = productRepositoryPort.searchVisible(criteria(null, ProductSortType.NEWEST, 2, 2));

        assertThat(first.getContent()).extracting(ProductListQueryResult::productId).containsExactly(105L, 103L);
        assertThat(first.hasNext()).isTrue();
        assertThat(second.getContent()).extracting(ProductListQueryResult::productId).containsExactly(102L, 101L);
        assertThat(second.hasNext()).isFalse();
        assertThat(beyond.getContent()).isEmpty();
        assertThat(beyond.hasNext()).isFalse();
        assertThat(productRepositoryPort.searchVisible(criteria(null, ProductSortType.NEWEST, 0, 3)).hasNext()).isTrue();
        assertThat(productRepositoryPort.searchVisible(criteria(null, ProductSortType.NEWEST, 0, 4)).hasNext()).isFalse();
    }

    @Test
    @DisplayName("목록: 행에 가격 · 정가 · 판매 상태 · 맞춤 제작 · 프리오더 여부를 담는다")
    void listRow() {
        List<ProductListQueryResult> rows = productRepositoryPort.searchVisible(criteria(Set.of(11L), ProductSortType.NEWEST, 0, 20)).getContent();

        assertThat(rows).containsExactly(
            new ProductListQueryResult(103L, "상품 103", 10_000L, KRW, null, null, SaleStatus.ON_SALE, false, false),
            new ProductListQueryResult(102L, "상품 102", 20_000L, KRW, 25_000L, KRW, SaleStatus.STOP_SELLING, true, false)
        );
    }

    @Test
    @DisplayName("목록 QueryDSL 프로젝션이 저장된 영문 상품명을 읽는다")
    void listRowIncludesEnglishName() {
        entityManager.getEntityManager().createQuery("update ProductEntity p set p.nameEn = :name where p.id = :id")
            .setParameter("name", "Linen jacket")
            .setParameter("id", 103L)
            .executeUpdate();
        entityManager.clear();

        assertThat(productRepositoryPort.searchVisible(criteria(Set.of(11L), ProductSortType.NEWEST, 0, 20)).getContent())
            .filteredOn(row -> row.productId() == 103L)
            .extracting(ProductListQueryResult::nameEn)
            .containsExactly("Linen jacket");
    }

    @Test
    @DisplayName("목록 검색어: 국문명 또는 영문명 부분 일치 · 대소문자 무시, % · _ 는 글자이고, 숨김 상품은 빠지며 카테고리와 함께 걸린다")
    void searchByKeyword() {
        persistAll(
            product(106L, 1_000L, true, SaleStatus.ON_SALE).name("MOKO 저고리 100%").nameEn("Linen Jacket").build(),
            product(107L, 1_000L, true, SaleStatus.ON_SALE).name("모코 바지").nameEn("mokoyuri pants").build(),
            product(109L, 1_000L, false, SaleStatus.ON_SALE).name("숨긴 저고리").nameEn("Hidden linen jacket").build(),
            displayedIn(9007L, 106L, 12L),
            displayedIn(9008L, 107L, 11L),
            displayedIn(9009L, 109L, 12L)
        );

        assertThat(keywordIds(null, null)).as("검색어가 없으면 보이는 상품 전체").containsExactly(107L, 106L, 105L, 103L, 102L, 101L);
        // 국문명 — 영문명이 null 인 행(101~105)도 국문명으로 맞는다. 숨김 104 · 삭제 108 은 빠진다
        assertThat(keywordIds("상품 10", null)).containsExactly(105L, 103L, 102L, 101L);
        assertThat(keywordIds("저고리", null)).as("숨김 109 는 검색어가 맞아도 빠진다").containsExactly(106L);
        assertThat(keywordIds("숨긴", null)).isEmpty();
        // 영문명 — 국문명에 없는 글자로 영문명만 맞는다. 대소문자를 무시한다
        assertThat(keywordIds("linen", null)).containsExactly(106L);
        assertThat(keywordIds("JACKET", null)).containsExactly(106L);
        // 국문명(MOKO) · 영문명(mokoyuri) 어느 쪽이 맞아도 나온다
        assertThat(keywordIds("moko", null)).containsExactly(107L, 106L);
        // 검색어의 % · _ 는 와일드카드가 아니라 글자다
        assertThat(keywordIds("100%", null)).containsExactly(106L);
        assertThat(keywordIds("%", null)).containsExactly(106L);
        assertThat(keywordIds("_", null)).isEmpty();
        // 카테고리 조건과 AND
        assertThat(keywordIds("moko", Set.of(11L))).containsExactly(107L);
        assertThat(keywordIds("상품 10", Set.of(10L))).containsExactly(102L, 101L);
        assertThat(keywordIds("linen", Set.of(11L))).isEmpty();
    }

    @Test
    @DisplayName("상세: 보이는 상품만 찾는다 — 숨김 · 없는 상품은 비어 있다")
    void findVisibleById() {
        assertThat(productRepositoryPort.findVisibleById(102L)).hasValueSatisfying(product -> {
            assertThat(product.salePrice()).isEqualTo(Money.of(20_000, KRW));
            assertThat(product.listPrice()).isEqualTo(Money.of(25_000, KRW));
            assertThat(product.saleStatus()).isEqualTo(SaleStatus.STOP_SELLING);
            assertThat(product.customOrder()).isTrue();
            assertThat(product.customOrderLeadTimeDays()).isEqualTo(14);
            assertThat(product.descriptionHtml()).isEqualTo(LONG_DESCRIPTION);
        });
        assertThat(productRepositoryPort.findVisibleById(104L)).isEmpty();
        assertThat(productRepositoryPort.findVisibleById(999L)).isEmpty();
    }

    @Test
    @DisplayName("internal · 어드민: 아이디 목록 조회는 숨김 · 삭제 상품까지 읽는다")
    void findAllByIdsIncludingHidden() {
        assertThat(productRepositoryPort.findAllByIdsIncludingHidden(List.of(101L, 104L, 108L, 999L)))
            .extracting(Product::id)
            .containsExactlyInAnyOrder(101L, 104L, 108L);
    }

    @Test
    @DisplayName("internal 리포트(#220 PR2): 대표 카테고리 쌍은 숨김(104) · 삭제(108 · 120) 상품까지 in 절 한 번에 읽고, 없는 아이디는 빠지며, 빈 목록이면 빈 결과다")
    void findCategoryIdsByIds() {
        persistAll(deletedProduct(120L).categoryId(30L).build());

        assertThat(productRepositoryPort.findCategoryIdsByIds(List.of(101L, 104L, 108L, 120L, 999L))).containsExactlyInAnyOrder(
            new ProductCategoryIdQueryResult(101L, 10L),
            new ProductCategoryIdQueryResult(104L, 10L),
            new ProductCategoryIdQueryResult(108L, 10L),
            new ProductCategoryIdQueryResult(120L, 30L)
        );
        assertThat(productRepositoryPort.findCategoryIdsByIds(List.of())).isEmpty();
    }

    @Test
    @DisplayName("SKU 집계: 상품별 판매중 · 구매 가능 SKU 유무와 판매중 SKU 추가금 최소 · 최대를 한 번에 내고, 판매 종료 SKU 추가금 · 재고는 무시한다 — SKU 수는 판매 상태와 무관하게 센다")
    void aggregateSkus() {
        List<SkuAggregateQueryResult> aggregates = skuRepositoryPort.aggregateByProductIds(List.of(101L, 102L, 103L, 104L, 105L));

        assertThat(aggregates).containsExactlyInAnyOrder(
            // 최소 = 최대 — 판매 종료 SKU(1002)의 추가금 5,000 은 섞이지 않는다. 1001 은 수량 3 이라 구매 가능하다
            new SkuAggregateQueryResult(101L, true, true, 0L, 0L, 2),
            // 판매중 SKU 가 없으면 최소 · 최대가 null 이고 구매 가능 SKU 도 없다
            new SkuAggregateQueryResult(102L, false, false, null, null, 1),
            // 최소 ≠ 최대 — 옵션에 따라 가격이 다르다. 수량 0(1004) · 재고 행 없음(1005)은 품절이라 구매 가능 SKU 가 없다
            new SkuAggregateQueryResult(103L, true, false, 0L, 1_000L, 2),
            // 무제한 SKU 는 수량 0 이어도 구매 가능하다
            new SkuAggregateQueryResult(104L, true, true, 0L, 0L, 1)
        );
        assertThat(aggregates).extracting(SkuAggregateQueryResult::productId).as("SKU 없는 상품은 행이 없다").doesNotContain(105L);
    }

    @Test
    @DisplayName("SKU 집계: 판매중 SKU 하나라도 수량이 있으면 구매 가능하고, 재고 left join 이 SKU 행을 늘리지 않는다")
    void aggregateWithPartialStock() {
        persistAll(stock(1005L, true, 2L));

        assertThat(skuRepositoryPort.aggregateByProductIds(List.of(103L)))
            .containsExactly(new SkuAggregateQueryResult(103L, true, true, 0L, 1_000L, 2));
    }

    // #20 C2 명시 통화 — USD 가격행을 더한다. KRW 순서(103 · 101 · 102 · 105)와 USD 가격 순서가 다르다.
    //   상품  USD 상품 가격행        USD SKU 가격행                 USD 로 파는가
    //   101   800 (정가 1,000)    1001 0 · 1002(판매 종료) 50    O
    //   102   500                1003 0                      O (판매 종료 상품도 목록에 있다)
    //   103   800                1005 300 (1004 없음)         O
    //   104   700 (숨김)           1006 0                      X 숨김
    //   105 2,000                SKU 없음                      X 지원 SKU 없음
    //   107   USD 기준 1,200        1007 legacy                 O (기준통화)
    private void seedUsdRows() {
        persistAll(product(107L, 1_200L, true, SaleStatus.ON_SALE).salePriceCurrency(CurrencyCode.USD).build(), displayedIn(9007L, 107L, 12L),
            skuBuilder(1007L, 107L, "", 0L, SaleStatus.ON_SALE).additionalPriceCurrency(CurrencyCode.USD).build(), stock(1007L, true, 1L));
        sql("insert into product.product_price (id, product_id, sale_price_amount, sale_price_currency, list_price_amount, list_price_currency, created_at, updated_at)"
            + " values (7101, 101, 800, 'USD', 1000, 'USD', now(), now()), (7102, 102, 500, 'USD', null, null, now(), now()),"
            + " (7103, 103, 800, 'USD', null, null, now(), now()), (7104, 104, 700, 'USD', null, null, now(), now()),"
            + " (7105, 105, 2000, 'USD', null, null, now(), now())");
        sql("insert into product.sku_price (id, sku_id, additional_price_amount, additional_price_currency, created_at, updated_at)"
            + " values (8001, 1001, 0, 'USD', now(), now()), (8002, 1002, 50, 'USD', now(), now()), (8003, 1003, 0, 'USD', now(), now()),"
            + " (8005, 1005, 300, 'USD', now(), now()), (8006, 1006, 0, 'USD', now(), now())");
        entityManager.clear();
    }

    private List<Long> soldInIds(Set<Long> categoryIds, ProductSortType sortType, int page, int size, CurrencyCode currency) {
        return productRepositoryPort.searchVisibleSoldIn(criteria(categoryIds, sortType, page, size), currency).getContent().stream()
            .map(ProductListQueryResult::productId).toList();
    }

    @Test
    @DisplayName("명시 통화 목록(#20 C2): 그 통화로 파는 상품만 그 통화 금액으로 읽고, 가격순은 그 통화 기본 판매가 · 동률은 최신순이며 거른 뒤 페이지를 자른다")
    void searchVisibleSoldIn() {
        seedUsdRows();

        assertThat(soldInIds(null, ProductSortType.NEWEST, 0, 20, CurrencyCode.USD)).containsExactly(107L, 103L, 102L, 101L);
        assertThat(soldInIds(null, ProductSortType.PRICE_ASC, 0, 20, CurrencyCode.USD)).as("USD 500 · 800(동률 103 > 101) · 1,200")
            .containsExactly(102L, 103L, 101L, 107L);
        assertThat(soldInIds(null, ProductSortType.PRICE_DESC, 0, 20, CurrencyCode.USD)).containsExactly(107L, 103L, 101L, 102L);
        assertThat(soldInIds(Set.of(10L, 11L), ProductSortType.PRICE_ASC, 0, 20, CurrencyCode.USD)).containsExactly(102L, 103L, 101L);
        assertThat(soldInIds(Set.of(12L), ProductSortType.NEWEST, 0, 20, CurrencyCode.USD)).as("105 는 SKU 가 없어 USD 로 팔지 않는다").containsExactly(107L);
        assertThat(productRepositoryPort.searchVisibleSoldIn(new ProductSearchCriteria("상품 10", null, ProductSortType.NEWEST, 0, 20), CurrencyCode.USD)
            .getContent()).extracting(ProductListQueryResult::productId).containsExactly(107L, 103L, 102L, 101L);

        Slice<ProductListQueryResult> first = productRepositoryPort.searchVisibleSoldIn(criteria(null, ProductSortType.PRICE_ASC, 0, 3), CurrencyCode.USD);
        Slice<ProductListQueryResult> second = productRepositoryPort.searchVisibleSoldIn(criteria(null, ProductSortType.PRICE_ASC, 1, 3), CurrencyCode.USD);
        assertThat(first.getContent()).extracting(ProductListQueryResult::productId).containsExactly(102L, 103L, 101L);
        assertThat(first.hasNext()).as("USD 로 파는 상품은 4개 — 숨김 · 지원 SKU 없음은 offset 전에 빠진다").isTrue();
        assertThat(second.getContent()).extracting(ProductListQueryResult::productId).containsExactly(107L);
        assertThat(second.hasNext()).isFalse();

        List<ProductListQueryResult> rows = productRepositoryPort.searchVisibleSoldIn(criteria(null, ProductSortType.NEWEST, 0, 20), CurrencyCode.USD).getContent();
        assertThat(rows).extracting(ProductListQueryResult::productId, ProductListQueryResult::salePrice, ProductListQueryResult::listPrice).containsExactly(
            tuple(107L, Money.of(1_200, CurrencyCode.USD), null),
            tuple(103L, Money.of(800, CurrencyCode.USD), null),
            tuple(102L, Money.of(500, CurrencyCode.USD), null),
            tuple(101L, Money.of(800, CurrencyCode.USD), Money.of(1_000, CurrencyCode.USD)));
        assertThat(rows.get(2).saleStatus()).isEqualTo(SaleStatus.STOP_SELLING);

        // KRW 명시: KRW 기준 상품은 legacy 그대로(기준 목록과 같다), USD 기준 상품(107)은 KRW 가격행이 없어 빠진다
        for (ProductSortType sortType : ProductSortType.values()) {
            List<ProductListQueryResult> krw = productRepositoryPort.searchVisibleSoldIn(criteria(null, sortType, 0, 20), KRW).getContent();
            assertThat(krw).as(sortType.name()).isEqualTo(productRepositoryPort.searchVisible(criteria(null, sortType, 0, 20)).getContent().stream()
                .filter(row -> row.productId() != 107L).toList());
        }
    }

    @Test
    @DisplayName("명시 통화 목록: 은퇴 값 · 은퇴 그룹의 값을 쓰는 SKU 만 그 통화로 팔면 빠진다 — 키는 쉼표 토큰으로 대조해 값 1 과 키 11 이 맞지 않는다")
    void searchVisibleSoldInExcludesRetiredOptionSkus() {
        seedUsdRows();
        assertThat(soldInIds(null, ProductSortType.NEWEST, 0, 20, CurrencyCode.USD)).contains(103L, 101L);

        // 103 의 USD SKU 1005(키 2004)는 값 2004 를 쓴다. 값 아이디는 전역 PK 다 — 같은 상품(103)의 은퇴 값 200 은 키 2004,20041 의 어느 토큰과도 같지 않다(앞자리 부분 일치 오탐 없음)
        persistAll(ProductOptionValueEntity.builder().id(200L).optionGroupId(3003L).productId(103L).name("가짜").displayOrder(9).retiredAt(DELETED_AT).build());
        sql("update product.sku set option_value_key = '2004,20041' where id = 1005");
        assertThat(soldInIds(null, ProductSortType.NEWEST, 0, 20, CurrencyCode.USD)).as("값 200 은퇴가 키 2004,20041 에 맞지 않는다").contains(103L);

        sql("update product.product_option_value set retired_at = now() where id = 2004");
        assertThat(soldInIds(null, ProductSortType.NEWEST, 0, 20, CurrencyCode.USD)).as("은퇴 값 2004").doesNotContain(103L).contains(101L);
        assertThat(productRepositoryPort.findVisibleListRowsByIdsSoldIn(List.of(103L, 101L), CurrencyCode.USD))
            .extracting(ProductListQueryResult::productId).containsExactly(101L);

        sql("update product.product_option_value set retired_at = null where id = 2004");
        sql("update product.product_option_group set retired_at = now() where id = 3003");
        assertThat(soldInIds(null, ProductSortType.NEWEST, 0, 20, CurrencyCode.USD)).as("은퇴 그룹 3003 의 값 2004").doesNotContain(103L);
        assertThat(soldInIds(null, ProductSortType.NEWEST, 0, 20, KRW)).as("기준통화 명시는 은퇴와 무관하다(상세도 200)").contains(103L);
    }

    @Test
    @DisplayName("명시 통화 목록: 키는 값 아이디 오름차순이라 은퇴 토큰이 끝 · 가운데에 있어도 은퇴 SKU 이고, 다른 상품의 은퇴 값 아이디를 가리키는 키는 은퇴가 아니다")
    void searchVisibleSoldInMatchesRetiredTokensAnywhereInTheKey() {
        seedUsdRows();
        persistAll(optionValue(2006L, 3003L, 103L, "L", 2));
        sql("update product.product_option_value set retired_at = now() where id = 2004");

        sql("update product.sku set option_value_key = '2003,2004' where id = 1005");
        assertThat(soldInIds(null, ProductSortType.NEWEST, 0, 20, CurrencyCode.USD)).as("끝 토큰 2004 은퇴").doesNotContain(103L).contains(101L);

        sql("update product.sku set option_value_key = '2003,2004,2006' where id = 1005");
        assertThat(soldInIds(null, ProductSortType.NEWEST, 0, 20, CurrencyCode.USD)).as("가운데 토큰 2004 은퇴").doesNotContain(103L);
        assertThat(productRepositoryPort.findVisibleListRowsByIdsSoldIn(List.of(103L), CurrencyCode.USD)).isEmpty();

        sql("update product.product_option_value set retired_at = null where id = 2004");
        assertThat(soldInIds(null, ProductSortType.NEWEST, 0, 20, CurrencyCode.USD)).as("은퇴를 풀면 다시 보인다").contains(103L);

        // 값 2005 는 101 의 값이다. 103 의 키가 그 아이디를 가리키는 데이터 오류여도 103 의 은퇴 값이 아니다 — 상세도 그 SKU 를 남긴다(경고만 남긴다)
        sql("update product.product_option_value set retired_at = now() where id = 2005");
        sql("update product.sku set option_value_key = '2004,2005' where id = 1005");
        assertThat(soldInIds(null, ProductSortType.NEWEST, 0, 20, CurrencyCode.USD)).as("다른 상품(101)의 은퇴 값 2005").contains(103L, 101L);
        assertThat(productRepositoryPort.findVisibleListRowsByIdsSoldIn(List.of(103L), CurrencyCode.USD)).extracting(ProductListQueryResult::productId)
            .containsExactly(103L);
    }

    @Test
    @DisplayName("명시 통화 아이디 묶음 행: 숨김 · 삭제 · 없는 아이디 · 그 통화로 팔지 않는 상품이 빠지고 아이디 오름차순이며 그 통화 금액이다")
    void findVisibleListRowsByIdsSoldIn() {
        seedUsdRows();

        assertThat(productRepositoryPort.findVisibleListRowsByIdsSoldIn(List.of(107L, 105L, 104L, 108L, 102L, 999L, 101L), CurrencyCode.USD))
            .extracting(ProductListQueryResult::productId, ProductListQueryResult::salePrice)
            .containsExactly(tuple(101L, Money.of(800, CurrencyCode.USD)), tuple(102L, Money.of(500, CurrencyCode.USD)),
                tuple(107L, Money.of(1_200, CurrencyCode.USD)));
        assertThat(productRepositoryPort.findVisibleListRowsByIdsSoldIn(List.of(107L, 102L), KRW))
            .isEqualTo(productRepositoryPort.findVisibleListRowsByIds(List.of(102L)));
    }

    @Test
    @DisplayName("명시 통화 SKU 집계: 그 통화로 파는 SKU 만 그 통화 추가금으로 세고, 기준통화가 그 통화면 legacy 전체다 — 판매 종료 · 재고 규칙은 기준 집계와 같다")
    void aggregateSkusSoldIn() {
        seedUsdRows();

        assertThat(skuRepositoryPort.aggregateByProductIdsSoldIn(List.of(101L, 102L, 103L, 105L, 107L), CurrencyCode.USD)).containsExactlyInAnyOrder(
            // 판매 종료 1002 의 USD 50 은 섞이지 않는다
            new SkuAggregateQueryResult(101L, true, true, 0L, 0L, 2),
            new SkuAggregateQueryResult(102L, false, false, null, null, 1),
            // USD 로 파는 SKU 는 1005(재고 행 없음)뿐 — 1004 의 KRW 0 은 최소에 들지 않는다
            new SkuAggregateQueryResult(103L, true, false, 300L, 300L, 2),
            new SkuAggregateQueryResult(107L, true, true, 0L, 0L, 1));
        assertThat(skuRepositoryPort.aggregateByProductIdsSoldIn(List.of(101L, 102L, 103L, 104L), KRW))
            .as("기준통화 명시는 기준 집계와 같다")
            .containsExactlyInAnyOrderElementsOf(skuRepositoryPort.aggregateByProductIds(List.of(101L, 102L, 103L, 104L)));
        assertThat(skuRepositoryPort.aggregateByProductIdsSoldIn(List.of(107L), KRW))
            .as("KRW 행이 없는 USD 기준 상품은 판매중 SKU 가 없다")
            .containsExactly(new SkuAggregateQueryResult(107L, false, false, null, null, 1));
    }

    @Test
    @DisplayName("명시 통화가 기준통화면 그 통화 가격행이 legacy 와 어긋나도(drift) legacy 금액이다 — 상품 행 · SKU 집계 모두 CASE 의 기준통화 분기를 탄다")
    void explicitBaseCurrencyReadsLegacyEvenWhenPriceRowsDrift() {
        seedUsdRows();
        // 103 legacy: 판매가 10,000 · SKU 1004 추가금 0 · 1005 추가금 1,000. KRW 가격행은 일부러 다른 값이다
        sql("insert into product.product_price (id, product_id, sale_price_amount, sale_price_currency, list_price_amount, list_price_currency, created_at, updated_at)"
            + " values (7203, 103, 12345, 'KRW', null, null, now(), now())");
        sql("insert into product.sku_price (id, sku_id, additional_price_amount, additional_price_currency, created_at, updated_at)"
            + " values (8104, 1004, 7777, 'KRW', now(), now()), (8105, 1005, 9999, 'KRW', now(), now())");

        assertThat(productRepositoryPort.findVisibleListRowsByIdsSoldIn(List.of(103L), KRW)).extracting(ProductListQueryResult::salePrice)
            .containsExactly(Money.of(10_000, KRW));
        assertThat(skuRepositoryPort.aggregateByProductIdsSoldIn(List.of(103L), KRW))
            .containsExactly(new SkuAggregateQueryResult(103L, true, false, 0L, 1_000L, 2))
            .isEqualTo(skuRepositoryPort.aggregateByProductIds(List.of(103L)));
    }

    // 어드민 목록 — 판매 가능 상태: 101 판매중 · 102 판매 종료(상품) · 103 품절(수량 0 · 재고 행 없음) · 104 판매중(숨김, 무제한) · 105 판매 종료(SKU 없음)

    @Test
    @DisplayName("어드민 목록: 조건이 없으면 숨김 상품까지 전체이고 최신순이며, 행에 저장된 가격 · 판매 상태 · 노출 · 수정 시각을 담는다")
    void adminSearchAll() {
        Page<ProductAdminListQueryResult> page = productRepositoryPort.searchForAdmin(adminCriteria().build());

        assertThat(page.getContent()).extracting(ProductAdminListQueryResult::productId).containsExactly(105L, 104L, 103L, 102L, 101L);
        assertThat(page.getTotalElements()).isEqualTo(5);
        ProductAdminListQueryResult row = page.getContent().get(3);
        assertThat(row.name()).isEqualTo("상품 102");
        assertThat(row.salePrice()).isEqualTo(Money.of(20_000, KRW));
        assertThat(row.listPrice()).isEqualTo(Money.of(25_000, KRW));
        assertThat(row.saleStatus()).isEqualTo(SaleStatus.STOP_SELLING);
        assertThat(row.visible()).isTrue();
        assertThat(row.updatedAt()).isNotNull();
        assertThat(page.getContent().get(1).visible()).isFalse();
    }

    @Test
    @DisplayName("어드민 목록: 노출 여부 · 저장된 판매 상태로 거른다")
    void adminSearchByVisibleAndSaleStatus() {
        assertThat(adminIds(adminCriteria().visible(false))).containsExactly(104L);
        assertThat(adminIds(adminCriteria().visible(true))).containsExactly(105L, 103L, 102L, 101L);
        assertThat(adminIds(adminCriteria().saleStatus(SaleStatus.STOP_SELLING))).containsExactly(102L);
        assertThat(adminIds(adminCriteria().saleStatus(SaleStatus.ON_SALE))).containsExactly(105L, 104L, 103L, 101L);
    }

    @Test
    @DisplayName("어드민 목록: 판매 가능 상태는 고객 뱃지와 같은 규칙이다 — 재고 행 없음 · 수량 0 은 품절, 무제한은 판매중, 상품 판매 종료 · SKU 없음은 판매 종료")
    void adminSearchByAvailability() {
        assertThat(adminIds(adminCriteria().availability(SaleAvailability.ON_SALE))).containsExactly(104L, 101L);
        assertThat(adminIds(adminCriteria().availability(SaleAvailability.SOLD_OUT))).containsExactly(103L);
        assertThat(adminIds(adminCriteria().availability(SaleAvailability.STOP_SELLING))).containsExactly(105L, 102L);
    }

    @Test
    @DisplayName("어드민 목록: 판매중 SKU 하나에 재고가 생기면 품절에서 판매중으로 옮겨 가고, 판매 종료 SKU 의 재고는 판매 가능 상태에 들지 않는다")
    void adminAvailabilityFollowsStock() {
        persistAll(
            stock(1005L, true, 2L),
            product(106L, 1_000L, true, SaleStatus.ON_SALE).build(),
            sku(1007L, 106L, "", 0L, SaleStatus.STOP_SELLING),
            sku(1008L, 106L, "9001", 0L, SaleStatus.ON_SALE),
            stock(1007L, true, 5L)
        );

        assertThat(adminIds(adminCriteria().availability(SaleAvailability.ON_SALE))).containsExactly(104L, 103L, 101L);
        assertThat(adminIds(adminCriteria().availability(SaleAvailability.SOLD_OUT))).containsExactly(106L);
    }

    @Test
    @DisplayName("어드민 목록: 상품명 부분 일치는 대소문자를 무시하고, 검색어의 % · _ · ! 는 와일드카드가 아니라 글자다")
    void adminSearchByKeyword() {
        persistAll(
            product(106L, 1_000L, true, SaleStatus.ON_SALE).name("MOKO 저고리 100%").build(),
            product(107L, 1_000L, true, SaleStatus.ON_SALE).name("mokoyuri 바지").build()
        );

        assertThat(adminIds(adminCriteria().keyword("103"))).containsExactly(103L);
        assertThat(adminIds(adminCriteria().keyword("상품 10"))).containsExactly(105L, 104L, 103L, 102L, 101L);
        // 양방향 — 소문자 검색어로 대문자 이름을, 대문자 검색어로 소문자 이름을 찾는다
        assertThat(adminIds(adminCriteria().keyword("moko"))).containsExactly(107L, 106L);
        assertThat(adminIds(adminCriteria().keyword("MOKO"))).containsExactly(107L, 106L);
        assertThat(adminIds(adminCriteria().keyword("100%"))).containsExactly(106L);
        assertThat(adminIds(adminCriteria().keyword("%"))).containsExactly(106L);
        assertThat(adminIds(adminCriteria().keyword("_"))).isEmpty();
        assertThat(adminIds(adminCriteria().keyword("!"))).isEmpty();
    }

    @Test
    @DisplayName("어드민 목록: 카테고리는 고른 집합 중 한 곳에라도 진열된 상품이고 여러 곳에 진열돼도 한 번만 세며, 조건을 함께 걸면 모두 만족해야 한다")
    void adminSearchByCategoriesAndCombination() {
        Page<ProductAdminListQueryResult> page = productRepositoryPort.searchForAdmin(adminCriteria().categoryIds(Set.of(11L, 12L)).build());

        assertThat(page.getContent()).extracting(ProductAdminListQueryResult::productId).containsExactly(105L, 103L, 102L);
        assertThat(page.getTotalElements()).isEqualTo(3);
        assertThat(adminIds(adminCriteria().categoryIds(Set.of(10L)))).containsExactly(104L, 102L, 101L);
        assertThat(adminIds(adminCriteria().categoryIds(Set.of(10L)).visible(true).availability(SaleAvailability.ON_SALE))).containsExactly(101L);
        assertThat(adminIds(adminCriteria().categoryIds(Set.of(10L)).keyword("104").saleStatus(SaleStatus.ON_SALE).visible(false))).containsExactly(104L);
        assertThat(adminIds(adminCriteria().categoryIds(Set.of(12L)).availability(SaleAvailability.ON_SALE))).isEmpty();
        assertThat(adminIds(adminCriteria().categoryIds(Set.of(10L)).availability(SaleAvailability.STOP_SELLING))).as("판매 종료 조건의 or 가 다른 조건 밖으로 새지 않는다")
            .containsExactly(102L);
    }

    @Test
    @DisplayName("어드민 목록: 이름순은 같은 이름을 아이디 내림차순으로 끊는다")
    void adminSortByName() {
        persistAll(
            product(106L, 1_000L, true, SaleStatus.ON_SALE).name("가방").build(),
            product(107L, 1_000L, false, SaleStatus.ON_SALE).name("가방").build()
        );

        assertThat(adminIds(adminCriteria().sortType(ProductAdminSortType.NAME_ASC))).containsExactly(107L, 106L, 101L, 102L, 103L, 104L, 105L);
    }

    @Test
    @DisplayName("어드민 목록: 페이지를 자르고 전체 건수는 자르기 전 개수다 — 마지막 페이지를 넘기면 빈 목록이고 전체 건수는 그대로다")
    void adminPaging() {
        Page<ProductAdminListQueryResult> second = productRepositoryPort.searchForAdmin(adminCriteria().page(1).size(2).build());

        assertThat(second.getContent()).extracting(ProductAdminListQueryResult::productId).containsExactly(103L, 102L);
        assertThat(second.getTotalElements()).isEqualTo(5);
        assertThat(second.getTotalPages()).isEqualTo(3);

        Page<ProductAdminListQueryResult> beyond = productRepositoryPort.searchForAdmin(adminCriteria().page(5).size(2).build());
        assertThat(beyond.getContent()).isEmpty();
        assertThat(beyond.getTotalElements()).isEqualTo(5);

        Page<ProductAdminListQueryResult> filtered = productRepositoryPort.searchForAdmin(adminCriteria().visible(true).size(3).build());
        assertThat(filtered.getContent()).extracting(ProductAdminListQueryResult::productId).containsExactly(105L, 103L, 102L);
        assertThat(filtered.getTotalElements()).as("count 도 같은 조건이다").isEqualTo(4);
    }

    @Test
    @DisplayName("재고: SKU 아이디 목록으로 읽고, 재고 행이 없는 SKU 는 결과에 없다")
    void findStocks() {
        assertThat(stockRepositoryPort.findAllBySkuIds(List.of(1001L, 1004L, 1005L, 1006L)))
            .containsExactlyInAnyOrder(new Stock(1001L, true, 3L), new Stock(1004L, true, 0L), new Stock(1006L, false, 0L));
        assertThat(stockRepositoryPort.findAllBySkuIds(List.of(1003L, 9999L))).isEmpty();
    }

    @Test
    @DisplayName("재고: 감사 시각이 저장된다")
    void stockAudit() {
        StockEntity saved = entityManager.find(StockEntity.class, 1001L);

        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getUpdatedAt()).isNotNull();
    }

    @Test
    @DisplayName("제약: 음수 재고 수량은 저장되지 않는다 (ck_stock_available_quantity_non_negative)")
    void negativeStockIsRejected() {
        assertThatThrownBy(() -> persistAll(stock(1005L, true, -1L)))
            .rootCause()
            .hasMessageContaining("ck_stock_available_quantity_non_negative");
    }

    @Test
    @DisplayName("제약: 같은 상품에 같은 옵션 조합 키의 SKU 는 저장되지 않는다 (uk_sku_product_id_option_value_key)")
    void duplicateOptionKeyIsRejected() {
        assertThatThrownBy(() -> persistAll(sku(1009L, 101L, "2001", 0L, SaleStatus.ON_SALE)))
            .rootCause()
            .hasMessageContaining("uk_sku_product_id_option_value_key");
    }

    @Test
    @DisplayName("제약: 음수 추가금은 저장되지 않는다 (ck_sku_additional_price_non_negative)")
    void negativeAdditionalPriceIsRejected() {
        assertThatThrownBy(() -> persistAll(sku(1009L, 101L, "2005", -1L, SaleStatus.ON_SALE)))
            .rootCause()
            .hasMessageContaining("ck_sku_additional_price_non_negative");
    }

    @Test
    @DisplayName("제약: 무게 0g 은 저장되지 않는다 (ck_sku_weight_grams_positive)")
    void nonPositiveWeightIsRejected() {
        assertThatThrownBy(() -> persistAll(skuBuilder(1009L, 101L, "2005", 0L, SaleStatus.ON_SALE).weightGrams(0).build()))
            .rootCause()
            .hasMessageContaining("ck_sku_weight_grams_positive");
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"62114", "6211.42.00", "6211-42", "621142 ", " 621142", "62114A", "６２１１４２"})
    @DisplayName("제약: 숫자 6~10자리가 아닌 HS 코드(5자리 · 점 · 하이픈 · 앞뒤 공백 · 문자 · 전각 숫자)는 저장되지 않는다 (ck_sku_hs_code_format)")
    void malformedHsCodeIsRejected(String hsCode) {
        assertThatThrownBy(() -> persistAll(skuBuilder(1009L, 101L, "2005", 0L, SaleStatus.ON_SALE).hsCode(hsCode).build()))
            .rootCause()
            .hasMessageContaining("ck_sku_hs_code_format");
    }

    @Test
    @DisplayName("제약: 10자리 초과 HS 코드는 저장되지 않는다 (varchar(10))")
    void longHsCodeIsRejected() {
        assertThatThrownBy(() -> persistAll(skuBuilder(1009L, 101L, "2005", 0L, SaleStatus.ON_SALE).hsCode("62114200001").build()))
            .rootCause()
            .hasMessageContaining("character varying(10)");
    }

    @Test
    @DisplayName("SKU: 무게 · HS 코드를 저장하고 읽는다 — 미입력은 null 그대로다")
    void skuWeightAndHsCode() {
        persistAll(skuBuilder(1009L, 101L, "2005", 0L, SaleStatus.ON_SALE).weightGrams(450).hsCode("0621142000").build());

        assertThat(skuRepositoryPort.findAllByIds(List.of(1009L, 1001L)))
            .extracting(Sku::id, Sku::weightGrams, sku -> sku.hsCode() == null ? null : sku.hsCode().value())
            .containsExactlyInAnyOrder(tuple(1009L, 450, "0621142000"), tuple(1001L, null, null));
    }

    @Test
    @DisplayName("제약: 경계값(무게 1g · HS 코드 6자리)은 저장된다")
    void boundaryWeightAndHsCodeAreAccepted() {
        persistAll(skuBuilder(1009L, 101L, "2005", 0L, SaleStatus.ON_SALE).weightGrams(1).hsCode("621142").build());

        assertThat(skuRepositoryPort.findAllByIds(List.of(1009L)))
            .extracting(Sku::weightGrams, sku -> sku.hsCode().value())
            .containsExactly(tuple(1, "621142"));
    }

    @Test
    @DisplayName("제약: 정가 금액만 있고 통화가 없으면 저장되지 않는다 (ck_product_list_price_pair)")
    void halfListPriceIsRejected() {
        assertThatThrownBy(() -> persistAll(product(106L, 10_000L, true, SaleStatus.ON_SALE).listPriceAmount(12_000L).build()))
            .rootCause()
            .hasMessageContaining("ck_product_list_price_pair");
    }

    @Test
    @DisplayName("SKU: 상품의 SKU 는 아이디 오름차순이고, 아이디 목록 조회는 해당 SKU 만 읽는다")
    void findSkus() {
        assertThat(skuRepositoryPort.findAllByProductId(101L))
            .extracting(Sku::id, sku -> sku.optionKey().value(), Sku::saleStatus)
            .containsExactly(tuple(1001L, "2001", SaleStatus.ON_SALE), tuple(1002L, "2002", SaleStatus.STOP_SELLING));
        assertThat(skuRepositoryPort.findAllByProductId(102L)).singleElement()
            .satisfies(sku -> assertThat(sku.optionKey().isEmpty()).isTrue());
        assertThat(skuRepositoryPort.findAllByIds(List.of(1001L, 1005L, 9999L)))
            .extracting(Sku::id, Sku::additionalPrice)
            .containsExactlyInAnyOrder(tuple(1001L, Money.zero(KRW)), tuple(1005L, Money.of(1_000, KRW)));
    }

    @Test
    @DisplayName("SKU: 있는 아이디만 돌려준다 — 판매 종료 SKU · 숨긴 상품의 SKU 도 있는 SKU 다")
    void findExistingSkuIds() {
        assertThat(skuRepositoryPort.findExistingIds(List.of(1002L, 1006L, 9999L, 1001L)))
            .containsExactlyInAnyOrder(1001L, 1002L, 1006L);
    }

    @Test
    @DisplayName("옵션: 상품의 그룹 · 값은 노출 순서 → 아이디 오름차순이다")
    void findOptionsByProduct() {
        assertThat(productOptionRepositoryPort.findGroupsByProductId(101L)).extracting(OptionGroup::id).containsExactly(3002L, 3001L);
        assertThat(productOptionRepositoryPort.findValuesByProductId(101L))
            .extracting(OptionValue::id, OptionValue::optionGroupId)
            .containsExactly(tuple(2002L, 3001L), tuple(2005L, 3002L), tuple(2001L, 3001L));
    }

    @Test
    @DisplayName("옵션: 아이디 목록으로 그룹 · 값을 읽는다")
    void findOptionsByIds() {
        assertThat(productOptionRepositoryPort.findGroupsByIds(List.of(3001L, 3003L, 9999L)))
            .extracting(OptionGroup::id, OptionGroup::productId, OptionGroup::name)
            .containsExactlyInAnyOrder(tuple(3001L, 101L, "색상"), tuple(3003L, 103L, "사이즈"));
        assertThat(productOptionRepositoryPort.findValuesByIds(List.of(2001L, 2004L)))
            .extracting(OptionValue::id, OptionValue::optionGroupId, OptionValue::productId, OptionValue::name)
            .containsExactlyInAnyOrder(tuple(2001L, 3001L, 101L, "빨강"), tuple(2004L, 3003L, 103L, "M"));
    }

    @Test
    @DisplayName("옵션: 은퇴 시각을 저장하고 읽는다 — 포트는 은퇴 그룹 · 값을 거르지 않는다(고객 상세가 거르고, 서비스 간 SKU 조회는 이름을 계속 읽는다)")
    void retiredOptions() {
        persistAll(
            ProductOptionGroupEntity.builder().id(3004L).productId(103L).name("소재").displayOrder(1).retiredAt(DELETED_AT).build(),
            ProductOptionValueEntity.builder().id(2006L).optionGroupId(3004L).productId(103L).name("면").displayOrder(0).retiredAt(DELETED_AT).build(),
            ProductOptionValueEntity.builder().id(2007L).optionGroupId(3003L).productId(103L).name("L").displayOrder(2).retiredAt(DELETED_AT).build()
        );

        assertThat(productOptionRepositoryPort.findGroupsByIds(List.of(3003L, 3004L)))
            .extracting(OptionGroup::id, OptionGroup::retiredAt)
            .containsExactlyInAnyOrder(tuple(3003L, null), tuple(3004L, DELETED_AT));
        assertThat(productOptionRepositoryPort.findValuesByIds(List.of(2004L, 2006L, 2007L)))
            .extracting(OptionValue::id, OptionValue::isRetired)
            .containsExactlyInAnyOrder(tuple(2004L, false), tuple(2006L, true), tuple(2007L, true));
        assertThat(productOptionRepositoryPort.findGroupsByProductId(103L)).extracting(OptionGroup::id).containsExactly(3003L, 3004L);
        assertThat(productOptionRepositoryPort.findValuesByProductId(103L)).extracting(OptionValue::id).containsExactly(2003L, 2006L, 2004L, 2007L);
    }

    @Test
    @DisplayName("이미지: 상품의 이미지는 노출 순서 → 아이디 오름차순이고, 대표 이미지는 상품 목록으로 한 번에 읽는다")
    void findImages() {
        assertThat(productImageRepositoryPort.findAllByProductId(101L))
            .extracting(ProductImage::id, ProductImage::imageType)
            .containsExactly(tuple(4001L, ImageType.THUMBNAIL), tuple(4003L, ImageType.GALLERY), tuple(4002L, ImageType.GALLERY));
        assertThat(productImageRepositoryPort.findThumbnailsByProductIds(List.of(101L, 103L, 105L)))
            .extracting(ProductImage::id, ProductImage::productId, ProductImage::width, ProductImage::altText)
            .containsExactlyInAnyOrder(tuple(4001L, 101L, 800, "상품 101 이미지"), tuple(4004L, 103L, 800, "상품 103 이미지"));
        assertThat(productImageRepositoryPort.findStillImagesByProductIds(List.of(101L, 103L, 105L)))
            .extracting(ProductImage::id, ProductImage::productId)
            .containsExactly(tuple(4001L, 101L), tuple(4003L, 101L), tuple(4002L, 101L), tuple(4004L, 103L));
    }

    @Test
    @DisplayName("영상: 갤러리 이미지와 같은 노출 순서여도 저장되고(유니크 키는 유형별), 상품 미디어는 유형을 가리지 않고 노출 순서 → 아이디 오름차순이다")
    void findImagesWithVideo() {
        persistAll(
            video(4006L, 101L, 0, "https://cdn.example.com/products/101/4006.jpg"),
            video(4005L, 101L, 1, "https://cdn.example.com/products/101/4005.jpg")
        );

        assertThat(productImageRepositoryPort.findAllByProductId(101L))
            .extracting(ProductImage::id, ProductImage::imageType, ProductImage::displayOrder)
            .containsExactly(
                tuple(4001L, ImageType.THUMBNAIL, 0), tuple(4003L, ImageType.GALLERY, 0), tuple(4006L, ImageType.VIDEO, 0),
                tuple(4002L, ImageType.GALLERY, 1), tuple(4005L, ImageType.VIDEO, 1)
            );
        assertThat(productImageRepositoryPort.findAllByProductId(101L))
            .filteredOn(image -> image.id() == 4005L)
            .singleElement()
            .satisfies(video -> {
                assertThat(video.url()).isEqualTo("https://cdn.example.com/products/101/4005.mp4");
                assertThat(video.posterUrl()).isEqualTo("https://cdn.example.com/products/101/4005.jpg");
            });
    }

    @Test
    @DisplayName("영상: 대표 이미지 일괄 조회(고객 · 어드민 목록)에 영상은 들지 않는다 — 순서 0 의 영상이 있어도 THUMBNAIL 만이다")
    void thumbnailsExcludeVideo() {
        persistAll(video(4006L, 101L, 0, "https://cdn.example.com/products/101/4006.jpg"), video(4007L, 105L, 0, "https://cdn.example.com/products/105/4007.jpg"));

        assertThat(productImageRepositoryPort.findThumbnailsByProductIds(List.of(101L, 105L)))
            .extracting(ProductImage::id, ProductImage::imageType)
            .containsExactly(tuple(4001L, ImageType.THUMBNAIL));
        assertThat(productImageRepositoryPort.findStillImagesByProductIds(List.of(101L, 105L)))
            .extracting(ProductImage::imageType)
            .doesNotContain(ImageType.VIDEO);
    }

    @Test
    @DisplayName("제약: 포스터 없는 영상은 저장되지 않는다 (ck_product_image_poster_url)")
    void videoWithoutPosterIsRejected() {
        assertThatThrownBy(() -> persistAll(video(4006L, 101L, 0, null)))
            .rootCause()
            .hasMessageContaining("ck_product_image_poster_url");
    }

    @Test
    @DisplayName("제약: 포스터 있는 이미지는 저장되지 않는다 (ck_product_image_poster_url)")
    void imageWithPosterIsRejected() {
        assertThatThrownBy(() -> persistAll(imageBuilder(4007L, 105L, ImageType.GALLERY, 0).posterUrl("https://cdn.example.com/poster.jpg").build()))
            .rootCause()
            .hasMessageContaining("ck_product_image_poster_url");
    }

    @Test
    @DisplayName("프리오더: 목록 행에 프리오더 여부를, 상세 상품에 발송 예정일을 담는다 — 발송 예정일 없는 프리오더도 저장된다")
    void preorder() {
        LocalDate shipDate = LocalDate.of(2026, 11, 20);
        persistAll(
            product(106L, 10_000L, true, SaleStatus.ON_SALE).preorder(true).expectedShipDate(shipDate).build(),
            product(107L, 10_000L, true, SaleStatus.ON_SALE).preorder(true).build(),
            displayedIn(9007L, 106L, 12L),
            displayedIn(9008L, 107L, 12L)
        );

        assertThat(productRepositoryPort.searchVisible(criteria(Set.of(12L), ProductSortType.NEWEST, 0, 20)).getContent())
            .extracting(ProductListQueryResult::productId, ProductListQueryResult::preorder)
            .containsExactly(tuple(107L, true), tuple(106L, true), tuple(105L, false));
        assertThat(productRepositoryPort.findVisibleById(106L)).hasValueSatisfying(product -> {
            assertThat(product.preorder()).isTrue();
            assertThat(product.expectedShipDate()).isEqualTo(shipDate);
        });
        assertThat(productRepositoryPort.findVisibleById(107L)).hasValueSatisfying(product -> {
            assertThat(product.preorder()).isTrue();
            assertThat(product.expectedShipDate()).isNull();
        });
        assertThat(productRepositoryPort.findVisibleById(105L)).hasValueSatisfying(product -> {
            assertThat(product.preorder()).isFalse();
            assertThat(product.expectedShipDate()).isNull();
        });
    }

    @Test
    @DisplayName("제약: 프리오더가 아닌 상품에는 발송 예정일이 저장되지 않는다 (ck_product_expected_ship_date_preorder)")
    void shipDateRequiresPreorder() {
        assertThatThrownBy(() -> persistAll(product(106L, 10_000L, true, SaleStatus.ON_SALE).expectedShipDate(LocalDate.of(2026, 11, 20)).build()))
            .rootCause()
            .hasMessageContaining("ck_product_expected_ship_date_preorder");
    }

    @Test
    @DisplayName("맞춤 제작: 입력 항목은 노출 순서 → 아이디 오름차순이고 numeric(10,2) 범위 값을 그대로 읽는다")
    void findCustomOrderFields() {
        List<CustomOrderField> fields = productCustomOrderFieldRepositoryPort.findAllByProductId(102L);

        assertThat(fields).extracting(CustomOrderField::fieldKey).containsExactly("memo", "chest");
        CustomOrderField chest = fields.get(1);
        assertThat(chest.inputType()).isEqualTo(CustomOrderInputType.NUMBER);
        assertThat(chest.required()).isTrue();
        assertThat(chest.minValue()).isEqualByComparingTo("50");
        assertThat(chest.maxValue()).isEqualByComparingTo("150");
        assertThat(chest.stepValue()).isEqualByComparingTo("0.5");
        assertThat(fields.get(0).minValue()).isNull();
        assertThat(productCustomOrderFieldRepositoryPort.findAllByProductId(101L)).isEmpty();
        assertThat(productCustomOrderFieldRepositoryPort.findAllByProductIds(List.of())).isEmpty();
        assertThat(productCustomOrderFieldRepositoryPort.findAllByProductIds(List.of(101L, 102L)))
            .extracting(CustomOrderField::fieldKey).containsExactly("memo", "chest");
    }

    private void persistAll(Object... entities) {
        for (Object entity : entities) {
            entityManager.persist(entity);
        }
        entityManager.flush();
        entityManager.clear();
    }

    private static ProductSearchCriteria criteria(Set<Long> categoryIds, ProductSortType sortType, int page, int size) {
        return new ProductSearchCriteria(null, categoryIds, sortType, page, size);
    }

    /** 고객 목록 검색어 조건 — 최신순 · 0페이지 · 20건. */
    private List<Long> keywordIds(String keyword, Set<Long> categoryIds) {
        return productRepositoryPort.searchVisible(new ProductSearchCriteria(keyword, categoryIds, ProductSortType.NEWEST, 0, 20)).getContent().stream()
            .map(ProductListQueryResult::productId).toList();
    }

    /** 어드민 목록 조건 — 기본은 조건 없음 · 최신순 · 0페이지 · 20건. */
    private static ProductAdminSearchCriteria.ProductAdminSearchCriteriaBuilder adminCriteria() {
        return ProductAdminSearchCriteria.builder().sortType(ProductAdminSortType.NEWEST).page(0).size(20);
    }

    private List<Long> adminIds(ProductAdminSearchCriteria.ProductAdminSearchCriteriaBuilder criteria) {
        return productRepositoryPort.searchForAdmin(criteria.build()).getContent().stream().map(ProductAdminListQueryResult::productId).toList();
    }

    private static ProductEntity.ProductEntityBuilder product(Long id, long salePriceAmount, boolean visible, SaleStatus saleStatus) {
        return ProductEntity.builder()
            .id(id)
            .categoryId(10L)
            .name("상품 " + id)
            .saleStatus(saleStatus)
            .visible(visible)
            .salePriceAmount(salePriceAmount)
            .salePriceCurrency(KRW);
    }

    @Test
    @DisplayName("등록 쓰기(#9 E1) — 상품 · 진열 카테고리 · 옵션 · SKU 를 새 행으로 INSERT 하고 기존 조회로 그대로 읽힌다. 버전은 0, 등록자가 남는다")
    void insertsNewProduct() {
        Product product = new Product(9_001L, 30L, "새 저고리", "요약", "<p>본문</p>", SaleStatus.ON_SALE, false, Money.of(59_000, KRW), Money.of(69_000, KRW),
            5, false, null, null, true, LocalDate.of(2026, 12, 1), null, null, 100L);
        productRepositoryPort.insert(product);
        productCategoryRepositoryPort.insertLinks(9_001L, List.of(30L, 31L), List.of(9_101L, 9_102L));
        productOptionRepositoryPort.insertAll(
            List.of(new OptionGroup(9_201L, 9_001L, "사이즈", 0, null, "Size")),
            List.of(new OptionValue(9_301L, 9_201L, 9_001L, "S", 0, null, "Small"), new OptionValue(9_302L, 9_201L, 9_001L, "M", 1, null))
        );
        skuRepositoryPort.insertAll(List.of(
            new Sku(9_401L, 9_001L, SkuOptionKey.of(List.of(9_301L)), Money.of(0, KRW), SaleStatus.ON_SALE, 350, new HsCode("6211421000")),
            new Sku(9_402L, 9_001L, SkuOptionKey.of(List.of(9_302L)), Money.of(1_000, KRW), SaleStatus.STOP_SELLING, null, null)
        ));
        entityManager.flush();
        entityManager.clear();

        Product found = productRepositoryPort.findAllByIdsIncludingHidden(List.of(9_001L)).getFirst();
        assertThat(found).usingRecursiveComparison().ignoringFields("version").isEqualTo(product);
        assertThat(found.version()).isZero();
        assertThat(productCategoryRepositoryPort.findCategoryIdsByProductId(9_001L)).containsExactly(30L, 31L);
        assertThat(productOptionRepositoryPort.findValuesByProductId(9_001L)).extracting(OptionValue::name).containsExactly("S", "M");
        assertThat(productOptionRepositoryPort.findGroupsByProductId(9_001L)).extracting(OptionGroup::nameEn).containsExactly("Size");
        assertThat(productOptionRepositoryPort.findValuesByProductId(9_001L)).extracting(OptionValue::nameEn).containsExactly("Small", null);
        assertThat(skuRepositoryPort.findAllByProductId(9_001L)).extracting(Sku::id, sku -> sku.optionKey().valueIds(), Sku::weightGrams)
            .containsExactly(tuple(9_401L, List.of(9_301L), 350), tuple(9_402L, List.of(9_302L), null));
    }

    @Test
    @DisplayName("등록 쓰기 — 같은 상품 안 같은 조합 SKU 는 uk_sku_product_id_option_value_key 가 막는다(Processor 판정의 2차 방어)")
    void insertGuards() {
        assertThatThrownBy(() -> {
            skuRepositoryPort.insertAll(List.of(
                new Sku(9_501L, 101L, SkuOptionKey.of(List.of(77L)), Money.of(0, KRW), SaleStatus.ON_SALE, null, null),
                new Sku(9_502L, 101L, SkuOptionKey.of(List.of(77L)), Money.of(0, KRW), SaleStatus.ON_SALE, null, null)
            ));
            entityManager.flush();
        }).rootCause().hasMessageContaining("uk_sku_product_id_option_value_key");
    }

    /** 삭제(soft delete) 상품 — check 가 허용하는 숨김 · 판매 종료다. */
    private static ProductEntity.ProductEntityBuilder deletedProduct(Long id) {
        return product(id, 1_000L, false, SaleStatus.STOP_SELLING).deletedAt(DELETED_AT);
    }

    private static ProductCategoryEntity displayedIn(Long id, Long productId, Long categoryId) {
        return ProductCategoryEntity.builder().id(id).productId(productId).categoryId(categoryId).displayOrder(0).build();
    }

    private static SkuEntity sku(Long id, Long productId, String optionValueKey, long additionalPriceAmount, SaleStatus saleStatus) {
        return skuBuilder(id, productId, optionValueKey, additionalPriceAmount, saleStatus).build();
    }

    private static SkuEntity.SkuEntityBuilder skuBuilder(
        Long id, Long productId, String optionValueKey, long additionalPriceAmount, SaleStatus saleStatus
    ) {
        return SkuEntity.builder()
            .id(id)
            .productId(productId)
            .optionValueKey(optionValueKey)
            .additionalPriceAmount(additionalPriceAmount)
            .additionalPriceCurrency(KRW)
            .saleStatus(saleStatus);
    }

    private static StockEntity stock(Long skuId, boolean stockManaged, long availableQuantity) {
        return StockEntity.builder().skuId(skuId).stockManaged(stockManaged).availableQuantity(availableQuantity).build();
    }

    private static ProductOptionGroupEntity optionGroup(Long id, Long productId, String name, int displayOrder) {
        return ProductOptionGroupEntity.builder().id(id).productId(productId).name(name).displayOrder(displayOrder).build();
    }

    private static ProductOptionValueEntity optionValue(Long id, Long optionGroupId, Long productId, String name, int displayOrder) {
        return ProductOptionValueEntity.builder()
            .id(id).optionGroupId(optionGroupId).productId(productId).name(name).displayOrder(displayOrder)
            .build();
    }

    private static ProductImageEntity image(Long id, Long productId, ImageType imageType, int displayOrder) {
        return imageBuilder(id, productId, imageType, displayOrder).build();
    }

    private static ProductImageEntity.ProductImageEntityBuilder imageBuilder(Long id, Long productId, ImageType imageType, int displayOrder) {
        return ProductImageEntity.builder()
            .id(id)
            .productId(productId)
            .imageType(imageType)
            .url("https://cdn.example.com/products/%d/%d.jpg".formatted(productId, id))
            .width(800)
            .height(800)
            .altText("상품 %d 이미지".formatted(productId))
            .displayOrder(displayOrder);
    }

    /** 상세 갤러리 영상. @param posterUrl null 이면 제약 위반 데이터다 */
    private static ProductImageEntity video(Long id, Long productId, int displayOrder, String posterUrl) {
        return imageBuilder(id, productId, ImageType.VIDEO, displayOrder)
            .url("https://cdn.example.com/products/%d/%d.mp4".formatted(productId, id))
            .posterUrl(posterUrl)
            .build();
    }

    private static ProductCustomOrderFieldEntity customOrderField(
        Long id, Long productId, String fieldKey, CustomOrderInputType inputType, boolean required,
        BigDecimal minValue, BigDecimal maxValue, BigDecimal stepValue, int displayOrder
    ) {
        return ProductCustomOrderFieldEntity.builder()
            .id(id)
            .productId(productId)
            .fieldKey(fieldKey)
            .label(fieldKey + " 라벨")
            .inputType(inputType)
            .unit(inputType == CustomOrderInputType.NUMBER ? "cm" : null)
            .required(required)
            .minValue(minValue)
            .maxValue(maxValue)
            .stepValue(stepValue)
            .displayOrder(displayOrder)
            .build();
    }
}
