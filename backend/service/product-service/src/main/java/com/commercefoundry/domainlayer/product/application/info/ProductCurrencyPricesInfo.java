package com.commercefoundry.domainlayer.product.application.info;

import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.List;

/**
 * 어드민 추가 통화 가격 (#20 B2). 기준통화 금액은 싣지 않는다 — 정본은 어드민 상세의 판매가 · SKU 추가금이다.
 *
 * @param version 상품 버전 — 다음 편집이 보낼 값
 * @param editableCurrencies 이 API 로 편집할 수 있는 통화(기준통화 밖 전부, enum 순서)
 * @param currencyPrices 상품 가격행이 있는 추가 통화(enum 순서)
 */
public record ProductCurrencyPricesInfo(long productId, long version, CurrencyCode baseCurrency, List<CurrencyCode> editableCurrencies,
                                        List<CurrencyPrice> currencyPrices) {

    public ProductCurrencyPricesInfo {
        editableCurrencies = List.copyOf(editableCurrencies);
        currencyPrices = List.copyOf(currencyPrices);
    }

    /**
     * @param listPrice 정가. 없으면 null
     * @param skus 판매 중지 · 은퇴를 포함한 전체 SKU(아이디 오름차순)
     */
    public record CurrencyPrice(CurrencyCode currency, Money salePrice, Money listPrice, List<SkuPrice> skus) {
        public CurrencyPrice {
            skus = List.copyOf(skus);
        }
    }

    /** @param additionalPrice 그 통화 추가금. 행이 없으면(미지원) null — 실제 0 과 구분한다 */
    public record SkuPrice(long skuId, Money additionalPrice) {
    }
}
