package com.commercefoundry.domainlayer.product.application.info;

import com.commercefoundry.domainlayer.product.domain.model.SaleAvailability;
import com.commercefoundry.shared.commerce.Money;
import java.util.List;

/**
 * 상세 화면의 SKU 한 건.
 *
 * @param optionValueIds 옵션 값 아이디 — 값이 속한 옵션 그룹의 (노출 순서, 아이디) 순. 옵션이 없으면 빈 목록
 * @param additionalPrice 옵션 추가금. 명시 통화 요청(#20 C1)에서 그 통화로 팔지 않는 SKU 만 null 이다 — 실제 0 과 구분한다
 * @param salePrice 기본 판매가 + 추가금. null 조건은 {@code additionalPrice} 와 같다
 * @param saleStatus 실제 판매 상태 — 통화 미지원을 품절 · 판매 종료로 바꾸지 않는다
 * @param soldInCurrency 명시 통화 요청에서만 값이 있다 — 그 통화 가격이 있으면 true. 통화를 안 보낸 요청은 null 이라 응답에 필드가 없다
 */
public record ProductSkuInfo(
    long skuId, List<Long> optionValueIds, Money additionalPrice, Money salePrice, SaleAvailability saleStatus, Boolean soldInCurrency
) {

    public ProductSkuInfo {
        optionValueIds = List.copyOf(optionValueIds);
    }

    /** 통화를 안 보낸 요청의 SKU — 가격이 늘 있고 {@code soldInCurrency} 가 없다. */
    public ProductSkuInfo(long skuId, List<Long> optionValueIds, Money additionalPrice, Money salePrice, SaleAvailability saleStatus) {
        this(skuId, optionValueIds, additionalPrice, salePrice, saleStatus, null);
    }
}
