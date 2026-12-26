package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.application.model.ProductAdminSearchCriteria;
import com.commercefoundry.domainlayer.product.application.model.ProductSearchCriteria;
import com.commercefoundry.domainlayer.product.application.port.out.query.DirectCategoryAvailability;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductAdminListQueryResult;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductCategoryIdQueryResult;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductListQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Slice;

public interface ProductRepositoryPort {

    List<DirectCategoryAvailability> findDirectCategoryAvailability(Collection<Long> categoryIds, CurrencyCode currency);

    /** 고객에게 보이는 상품 목록. 판매 종료 상품도 포함한다 — 숨김 · 삭제 상품만 뺀다. 카테고리 조건이 빈 집합이면 쿼리 없이 빈 Slice 다. */
    Slice<ProductListQueryResult> searchVisible(ProductSearchCriteria criteria);

    /**
     * 고객에게 보이는 상품의 목록 행을 아이디 목록으로 읽는다 — 숨김 · 삭제 상품 · 없는 아이디는 빠진다. 순서는 아이디 오름차순이다.
     * 빈 컬렉션이면 쿼리 없이 빈 목록이다. 같은 서비스의 전시 컨텍스트가 상품 카드를 만들 때 쓴다 ({@code ProductListProcessor#summarizeVisible}).
     */
    List<ProductListQueryResult> findVisibleListRowsByIds(Collection<Long> productIds);

    /**
     * 고객이 고른 통화 {@code currency} 로 파는 상품만의 목록(#20 C2) — {@link #searchVisible} 과 같은 조건에 "그 통화로 판다" 를 WHERE 로 더해 offset 전에 거른다.
     * 그 통화로 판다 = 기준통화가 그 통화이거나, 그 통화 상품 가격행이 있고 그 통화 SKU 가격행이 있으면서 은퇴 옵션 값(은퇴 그룹의 값 포함)을 쓰지 않는 SKU 가 하나 이상이다 —
     * 같은 통화 상세가 404 가 아닌 조건과 같다. 행의 금액은 그 통화 값이다(기준통화면 legacy 컬럼, 아니면 그 통화 상품 가격행).
     * 가격 정렬은 그 통화 기본 판매가, 같은 값끼리는 최신순이다. 카테고리 조건이 빈 집합이면 쿼리 없이 빈 Slice 다.
     *
     * @param currency 고른 통화 — null 이 아니다. 통화 미지정은 {@link #searchVisible} 이다(null 위임은 호출한 Processor 가 한다)
     */
    Slice<ProductListQueryResult> searchVisibleSoldIn(ProductSearchCriteria criteria, CurrencyCode currency);

    /**
     * {@link #findVisibleListRowsByIds} 의 명시 통화판(#20 C2) — 그 통화로 팔지 않는 상품은 빠지고, 행의 금액은 그 통화 값이다.
     * 판정 · 금액 규칙은 {@link #searchVisibleSoldIn} 과 같다. 순서는 아이디 오름차순이고 빈 컬렉션이면 쿼리 없이 빈 목록이다.
     *
     * @param currency 고른 통화 — null 이 아니다. 통화 미지정은 {@link #findVisibleListRowsByIds} 다
     */
    List<ProductListQueryResult> findVisibleListRowsByIdsSoldIn(Collection<Long> productIds, CurrencyCode currency);

    /** 고객에게 보이는 상품 한 건. 숨김 · 삭제 상품은 없는 것으로 본다. */
    Optional<Product> findVisibleById(long productId);

    /**
     * 숨김 · 삭제(soft delete) 상품까지 포함해 아이디 목록으로 읽는다. 빈 컬렉션이면 쿼리 없이 빈 목록이다.
     *
     * <p><b>고객 흐름에서 쓰지 않는다 — internal · 어드민 전용이다.</b> 고객 조회는 노출 조건이 붙은 {@link #searchVisible} ·
     * {@link #findVisibleById} 만 쓴다. 판매 가능 판정은 호출한 쪽이 {@code SaleAvailability#isOpenForSale} 로 한다 — 노출 · 판매 상태 · 삭제를 함께 본다.
     *
     * <p><b>삭제 상품을 거르지 않는다.</b> 서비스 간 SKU 조회는 삭제 상품의 SKU 도 행을 내리고 {@code purchasable=false} · 판매 종료로 알린다 —
     * 행을 빼면 order-service 가 장바구니 줄의 이름 · 가격을 잃고 "없는 SKU" 로 다룬다(계약 변경).
     */
    List<Product> findAllByIdsIncludingHidden(Collection<Long> productIds);

    /** 이 아이디 중 삭제되지 않은 상품(숨김 · 판매 종료 포함)이 하나라도 있는가. 빈 컬렉션이면 쿼리 없이 false 다. 아이디가 많으면 나눠 읽는다. */
    boolean existsLiveByIds(Collection<Long> productIds);

    /**
     * 대표 카테고리({@code product.category_id}) 쌍을 아이디 목록으로 읽는다 — 진열 카테고리가 아니다. 숨김 · 삭제 상품까지 읽고, 없는 아이디는 빠진다.
     * 순서는 정하지 않는다. 빈 컬렉션이면 쿼리 없이 빈 목록이다. <b>internal 전용</b> — 리포트용 대표 카테고리 벌크 조회(#220 PR2).
     */
    List<ProductCategoryIdQueryResult> findCategoryIdsByIds(Collection<Long> productIds);

    /**
     * 어드민 상품 목록 — 숨김 상품을 포함하고 삭제 상품은 뺀다. 전체 건수를 센다. <b>고객 흐름에서 쓰지 않는다.</b>
     * 카테고리 조건이 빈 집합이면 쿼리 없이 빈 Page(전체 0건)다.
     */
    Page<ProductAdminListQueryResult> searchForAdmin(ProductAdminSearchCriteria criteria);

    /** 삭제되지 않은 상품의 대표 카테고리와 버전을 CAS로 바꾼다. 불일치는 PRODUCT_010이다. */
    void updateCategory(long productId, long version, long categoryId);

    /** Version CAS only; a mismatch is PRODUCT_010. */
    void bumpVersion(long productId, long version);

    /**
     * 가격 backfill 의 version fence (#20). 삭제 상품을 포함해 버전만 CAS 로 올리고 수정 시각은 바꾸지 않는다.
     * 같은 버전을 읽어 둔 동시 writer 는 이후 CAS 에서 PRODUCT_010 으로 끝난다. 불일치는 PRODUCT_010 이다.
     */
    void fenceVersion(long productId, long version);

    /** 새 상품 INSERT (#9 E1). 아이디는 호출한 쪽이 발급했고 버전은 비어 있다(0 으로 저장된다). */
    void insert(Product product);

    /** Merge and flush the existing header with its loaded version; conflicts are PRODUCT_010 (409). No child rows change. */
    void update(Product product);

    /**
     * 지금까지 미룬 상품 등록 INSERT(상품 · 진열 카테고리 · 옵션 · SKU)를 내보낸다 — 제약 위반을 그 자리에서 업무 오류로 바꾸려고 재고 행보다 먼저 부른다.
     * 같은 상품 안 같은 조합 SKU({@code uk_sku_product_id_option_value_key})는 {@code PRODUCT_014} 이고, 그 밖의 위반은 그대로 올라간다(500 — 판정 누락).
     */
    void flushNewProduct();
}
