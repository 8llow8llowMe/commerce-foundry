package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.domain.model.ProductCurrencyPrice;
import com.commercefoundry.domainlayer.product.domain.model.SkuCurrencyPrice;
import java.util.Collection;
import java.util.List;

/**
 * 통화별 가격 벌크 저장·조회. LegacyPriceWriteProcessor가 다섯 legacy writer의 가격행을 동기화하고,
 * ProductCurrencyPriceUpdateProcessor 가 추가 통화 행을 병합 편집한다(#20 B2).
 * 쓰기는 호출자의 DB 트랜잭션과 선행 부모 상품 CAS/@Version 보호가 필요하다.
 */
public interface PriceBookRepositoryPort {
    List<ProductCurrencyPrice> findProductPrices(Collection<Long> productIds);

    List<SkuCurrencyPrice> findSkuPrices(Collection<Long> skuIds);

    /** 신규 행만 persist한다. 기존 행 upsert나 추가 통화 삭제를 수행하지 않는다. */
    void insertAll(Collection<ProductCurrencyPrice> products, Collection<SkuCurrencyPrice> skus);

    /** 지정된 기존 행의 금액만 바꾸며 ID·소속·통화·createdAt과 요청 밖 행을 보존한다. */
    void updateAll(Collection<ProductCurrencyPrice> products, Collection<SkuCurrencyPrice> skus);

    /**
     * 지정된 기존 행을 PK 로 지우고 flush 한다 (#20 B2 추가 통화 편집 전용). 행이 하나라도 없거나 아이디 · 소속 · 통화가 다르면 아무것도 지우지 않고
     * {@link IllegalStateException} 이다. 기준통화 행을 지우지 않는 것은 호출자 계획({@code AdditionalCurrencyPricePlan})이 지킨다.
     * 같은 TX 의 INSERT 보다 먼저 flush 해 삭제 → 추가 순서를 DB 에 고정한다.
     */
    void deleteAll(Collection<ProductCurrencyPrice> products, Collection<SkuCurrencyPrice> skus);
}
