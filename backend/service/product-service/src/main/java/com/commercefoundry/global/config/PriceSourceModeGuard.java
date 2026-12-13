package com.commercefoundry.global.config;

import com.commercefoundry.global.properties.PriceBackfillProperties;
import com.commercefoundry.global.properties.PriceSourceProperties;

/**
 * 가격행 정본 모드와 전환 전 backfill 의 동시 실행을 ApplicationRunner 전에 거절한다(#20 B7).
 */
public class PriceSourceModeGuard {
    private static final String REJECTED = "price-source.mode=PRICE_BOOK 는 price-backfill.mode=OFF 에서만 허용합니다";

    public PriceSourceModeGuard(PriceSourceProperties source, PriceBackfillProperties backfill) {
        if (source.mode() == PriceSourceProperties.Mode.PRICE_BOOK && backfill.mode() != PriceBackfillProperties.Mode.OFF) {
            throw new IllegalArgumentException(REJECTED);
        }
    }
}
