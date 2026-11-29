package com.commercefoundry.domainlayer.product.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.category.application.port.out.CategoryRepositoryPort;
import com.commercefoundry.domainlayer.category.application.service.processor.CategoryProcessor;
import com.commercefoundry.domainlayer.category.domain.model.Category;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item.ProductCategoryInternalItem;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductCategoryInternalResponse;
import com.commercefoundry.domainlayer.product.adapter.in.internal.presenter.ProductCategoryInternalPresenter;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductCategoryIdQueryResult;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductCategoryInternalProcessor;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * 리포트용 상품 대표 카테고리 벌크 조회(#220 PR2) — 실제 {@link ProductCategoryInternalProcessor} · {@link CategoryProcessor} · Presenter 를 끼우고
 * 저장소 포트만 mock 한다. 중복 합침 · 없는 아이디 제외 · 최상위 판정 · 데이터 이상 제외와 쿼리 수(깊이에 비례, 상품 수와 무관)를 본다.
 * 숨김 · 삭제 상품을 거르지 않는 질의는 {@code ProductPersistenceAdapterTest} 가 실제 DB 로 본다.
 */
@ExtendWith(MockitoExtension.class)
class ProductCategoryInternalFacadeTest {

    //  상의(1) ─ 저고리(11) ─ 소매(111)
    //  하의(2, 숨김)
    //  4층(4) ─ 42 ─ 43 ─ 44            ← 깊이 상한(3) 초과
    //  순환 8 ↔ 9 · 상위 행 없는 77(상위 76 없음)
    private static final List<Category> CATEGORIES = List.of(
        new Category(1, null, "상의", 0, true),
        new Category(11, 1L, "저고리", 0, true),
        new Category(111, 11L, "소매", 0, true),
        new Category(2, null, "하의", 1, false),
        new Category(4, null, "4층", 2, true),
        new Category(42, 4L, "4층-2", 0, true),
        new Category(43, 42L, "4층-3", 0, true),
        new Category(44, 43L, "4층-4", 0, true),
        new Category(8, 9L, "순환-8", 0, true),
        new Category(9, 8L, "순환-9", 0, true),
        new Category(77, 76L, "고아", 0, true)
    );

    // 상품 → 대표 카테고리. 7006 의 카테고리 500 은 행이 없다
    private static final List<ProductCategoryIdQueryResult> PRODUCTS = List.of(
        new ProductCategoryIdQueryResult(7001L, 1L),
        new ProductCategoryIdQueryResult(7002L, 11L),
        new ProductCategoryIdQueryResult(7003L, 111L),
        new ProductCategoryIdQueryResult(7004L, 2L),
        new ProductCategoryIdQueryResult(7005L, 9L),
        new ProductCategoryIdQueryResult(7006L, 500L),
        new ProductCategoryIdQueryResult(7007L, 44L),
        new ProductCategoryIdQueryResult(7008L, 77L)
    );

    @Mock
    private ProductRepositoryPort productRepositoryPort;

    @Mock
    private CategoryRepositoryPort categoryRepositoryPort;

    @Mock
    private SnowflakeIdGenerator snowflakeIdGenerator;

    @Captor
    private ArgumentCaptor<Collection<Long>> idsCaptor;

    private ProductCategoryInternalFacade facade;

    @BeforeEach
    void setUp() {
        facade = new ProductCategoryInternalFacade(
            new ProductCategoryInternalProcessor(productRepositoryPort),
            new CategoryProcessor(categoryRepositoryPort, snowflakeIdGenerator),
            new ProductCategoryInternalPresenter()
        );
    }

    @Test
    @DisplayName("중복은 첫 등장 순서로 합쳐 상품 in 절 한 번에 묻고, 없는 아이디는 빠진다 — 응답은 요청 순서(중복 제거 후)다")
    void mergesDuplicatesAndDropsMissing() {
        stubProducts(PRODUCTS);
        stubCategories();

        ProductCategoryInternalResponse response = facade.getCategories(List.of(7003L, 7001L, 9999L, 7003L, 7002L));

        assertThat(response.products()).extracting(ProductCategoryInternalItem::productId).containsExactly("7003", "7001", "7002");
        verify(productRepositoryPort).findCategoryIdsByIds(List.of(7003L, 7001L, 9999L, 7002L));
    }

    @Test
    @DisplayName("대표 카테고리가 최상위면 root 는 자기 자신이고, 2 · 3단계면 맨 위 조상이다 — 식별자는 String 이다")
    void resolvesRootAncestor() {
        stubProducts(PRODUCTS);
        stubCategories();

        ProductCategoryInternalResponse response = facade.getCategories(List.of(7001L, 7002L, 7003L));

        assertThat(response.products())
            .extracting(
                ProductCategoryInternalItem::productId, ProductCategoryInternalItem::categoryId, ProductCategoryInternalItem::categoryName,
                ProductCategoryInternalItem::rootCategoryId, ProductCategoryInternalItem::rootCategoryName
            )
            .containsExactly(
                tuple("7001", "1", "상의", "1", "상의"),
                tuple("7002", "11", "저고리", "1", "상의"),
                tuple("7003", "111", "소매", "1", "상의")
            );
    }

    @Test
    @DisplayName("숨긴 카테고리도 그대로 낸다 — 숨김은 스토어프론트 메뉴만의 규칙이다")
    void includesHiddenCategory() {
        stubProducts(PRODUCTS);
        stubCategories();

        assertThat(facade.getCategories(List.of(7004L)).products())
            .extracting(ProductCategoryInternalItem::categoryId, ProductCategoryInternalItem::rootCategoryId, ProductCategoryInternalItem::rootCategoryName)
            .containsExactly(tuple("2", "2", "하의"));
    }

    @Test
    @DisplayName("데이터 이상(순환 · 카테고리 행 없음 · 깊이 초과 · 상위 행 없음)인 상품은 500 대신 응답에서 빠지고 나머지는 그대로 나온다")
    void excludesUnresolvableProducts() {
        stubProducts(PRODUCTS);
        stubCategories();

        ProductCategoryInternalResponse response = facade.getCategories(List.of(7005L, 7006L, 7007L, 7008L, 7001L));

        assertThat(response.products()).extracting(ProductCategoryInternalItem::productId).containsExactly("7001");
        // 순환 · 깊이 초과도 반복 상한(깊이 3) 안에서 멈춘다
        verify(categoryRepositoryPort, atMost(3)).findAllByIds(any());
    }

    @Test
    @DisplayName("카테고리 쿼리 수는 깊이에 비례한다 — 3단계 카테고리 상품 60개여도 층마다 in 절 한 번씩 3번이다(상품마다가 아니다)")
    void categoryQueriesScaleWithDepthNotRows() {
        List<ProductCategoryIdQueryResult> rows = LongStream.rangeClosed(1, 60)
            .mapToObj(index -> new ProductCategoryIdQueryResult(8000L + index, 111L))
            .toList();
        stubProducts(rows);
        stubCategories();

        ProductCategoryInternalResponse response = facade.getCategories(rows.stream().map(ProductCategoryIdQueryResult::productId).toList());

        assertThat(response.products()).hasSize(60).allSatisfy(item -> assertThat(item.rootCategoryId()).isEqualTo("1"));
        verify(productRepositoryPort, times(1)).findCategoryIdsByIds(any());
        verify(categoryRepositoryPort, times(3)).findAllByIds(idsCaptor.capture());
        assertThat(idsCaptor.getAllValues()).containsExactly(Set.of(111L), Set.of(11L), Set.of(1L));
    }

    @Test
    @DisplayName("이미 물어본 조상은 다시 묻지 않는다 — 소매(3단계)와 저고리(2단계) 상품이 섞이면 저고리는 첫 층에서 읽혀 두 번째 층은 상의만 묻는다")
    void doesNotAskAncestorTwice() {
        stubProducts(PRODUCTS);
        stubCategories();

        assertThat(facade.getCategories(List.of(7003L, 7002L)).products()).hasSize(2);
        verify(categoryRepositoryPort, times(2)).findAllByIds(idsCaptor.capture());
        assertThat(idsCaptor.getAllValues()).containsExactly(Set.of(111L, 11L), Set.of(1L));
    }

    @Test
    @DisplayName("요청에 조상이 이미 섞여 있으면 그만큼 층이 줄어든다 — 소매 · 저고리 · 상의를 한 번에 물으면 카테고리 쿼리는 1번이다")
    void ancestorsInRequestShortenWalk() {
        stubProducts(PRODUCTS);
        stubCategories();

        assertThat(facade.getCategories(List.of(7001L, 7002L, 7003L)).products()).hasSize(3);
        verify(categoryRepositoryPort, times(1)).findAllByIds(any());
    }

    @Test
    @DisplayName("상품 조회가 0건이면 카테고리 조회를 보내지 않고 빈 목록이다")
    void skipsCategoryLookupWhenNoProduct() {
        given(productRepositoryPort.findCategoryIdsByIds(any())).willReturn(List.of());

        assertThat(facade.getCategories(List.of(9999L)).products()).isEmpty();
        verifyNoInteractions(categoryRepositoryPort);
    }

    /** 저장소처럼 받은 아이디에 해당하는 행만 돌려준다. */
    private void stubProducts(List<ProductCategoryIdQueryResult> rows) {
        willAnswer(invocation -> {
            Collection<Long> askedProductIds = invocation.getArgument(0);
            return rows.stream().filter(row -> askedProductIds.contains(row.productId())).toList();
        }).given(productRepositoryPort).findCategoryIdsByIds(any());
    }

    private void stubCategories() {
        willAnswer(invocation -> {
            Collection<Long> askedCategoryIds = invocation.getArgument(0);
            return CATEGORIES.stream().filter(category -> askedCategoryIds.contains(category.id())).toList();
        }).given(categoryRepositoryPort).findAllByIds(any());
    }
}
