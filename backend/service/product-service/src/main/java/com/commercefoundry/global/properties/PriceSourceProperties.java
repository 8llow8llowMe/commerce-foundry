package com.commercefoundry.global.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 가격 정본 전환 설정. 실제 전환 조건은 usd-pricing-guide.md §4 다.
 * {@link com.commercefoundry.global.config.PriceSourceModeGuard} 는 PRICE_BOOK 과 활성 backfill 의 동시 기동을 거절한다.
 *
 * @param mode 가격 정본. null 은 LEGACY
 */
@ConfigurationProperties(prefix = "price-source")
public record PriceSourceProperties(Mode mode) {
    public enum Mode { LEGACY, PRICE_BOOK }

    public PriceSourceProperties {
        mode = mode == null ? Mode.LEGACY : mode;
    }
}
