package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.application.port.out.query.SkuAggregateQueryResult;
import com.commercefoundry.domainlayer.product.application.port.out.query.SkuBarcodeQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * SKU. 컬렉션 인자 조회는 빈 컬렉션이면 쿼리 없이 빈 목록이다.
 */
public interface SkuRepositoryPort {

    /** 아이디 오름차순. */
    List<Sku> findAllByProductId(long productId);

    List<Sku> findAllByIds(Collection<Long> skuIds);

    List<SkuBarcodeQueryResult> findSkuIdsByBarcodes(Collection<String> barcodes);

    boolean existsById(long skuId);

    /** 아이디 목록 중 있는 SKU 의 아이디. 순서는 정하지 않는다. */
    List<Long> findExistingIds(Collection<Long> skuIds);

    /**
     * SKU 행을 잠그고 읽는다 — 같은 SKU 를 기준으로 판정하는 쓰기(원가 이력 추가)가 줄을 선다. 잠금 대기 상한을 넘기면
     * {@code PessimisticLockingFailureException} · {@code QueryTimeoutException} 이 그대로 올라가고, 호출한 Facade 가 재시도 가능한 409 로 바꾼다.
     */
    Optional<Sku> findByIdForUpdate(long skuId);

    /** 상품별 SKU 집계. SKU 가 없는 상품은 결과에 행이 없다. */
    List<SkuAggregateQueryResult> aggregateByProductIds(Collection<Long> productIds);

    /**
     * 고객이 고른 통화 {@code currency} 의 상품별 SKU 집계(#20 C2) — 집계 대상은 그 통화로 파는 SKU(기준통화가 그 통화면 전체, 아니면 그 통화 SKU 가격행이 있는 SKU)이고
     * 추가금은 그 통화 값이다. 판매중 · 구매 가능 판정과 결과 모양은 {@link #aggregateByProductIds} 와 같다. 은퇴 옵션 SKU 를 따로 거르지 않는다(은퇴 SKU 는 판매 종료다).
     * SKU 가 없는 상품은 결과에 행이 없다. {@code skuCount} 는 통화와 무관한 SKU 수다.
     *
     * @param currency 고른 통화 — null 이 아니다. 통화 미지정은 {@link #aggregateByProductIds} 다
     */
    List<SkuAggregateQueryResult> aggregateByProductIdsSoldIn(Collection<Long> productIds, CurrencyCode currency);

    /** 새 SKU INSERT (#9 E1). 아이디는 호출한 쪽이 발급했다. 같은 상품 안 조합 중복은 호출한 쪽이 막았다(유니크 키가 2차 방어). */
    void insertAll(List<Sku> skus);
}
