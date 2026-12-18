package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 추가 통화(기준통화 밖) 가격 설정 (#20 B2). 규칙의 정본은 {@code usd-pricing-guide.md} §7-2 다.
 * 가격 정본 모드({@link PriceSourceProperties})와 따로 켠다. legacy 컬럼은 기준통화만 담아 추가 통화 행이 drift 를 만들지는 않지만,
 * 추가 통화 행의 불변식 위반은 {@code PRICE_BOOK} reader 에서 {@code INVALID_PRICE_BOOK} 사유가 된다.
 * 켜는 것과 별개로, 추가 통화 행이 있는 상품은 그 통화의 판매중 · 추가금 0 조건 때문에 기존 SKU 판매 중지 · 옵션 은퇴가 400 이 될 수 있다 —
 * 행이 남은 동안 끄면 정리할 길이 없으니 켜 둔다(§4-1).
 *
 * @param adminEditEnabled 어드민 추가 통화 가격 조회 · 편집 API 를 연다. null 은 false(꺼짐 — GET · PATCH 모두 409 {@code PRODUCT_PRICE_001})
 */
@ConfigurationProperties(prefix = "additional-currency-pricing")
public record AdditionalCurrencyPricingProperties(Boolean adminEditEnabled) {
    public AdditionalCurrencyPricingProperties {
        adminEditEnabled = adminEditEnabled != null && adminEditEnabled;
    }

    public boolean isAdminEditEnabled() {
        return adminEditEnabled;
    }
}
