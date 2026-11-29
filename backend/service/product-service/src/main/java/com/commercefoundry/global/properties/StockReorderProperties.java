package com.commercefoundry.global.properties;

import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 재주문 추천 스냅숏 정기 재계산(#229 ②). 기본값은 {@code application.yml} 에 두고 값이 범위를 벗어나면 기동하지 않는다 — 꺼져 있어도 검증한다.
 * 판매 기간 · 안전 일수 · 보충 주기 · 기본 납기는 업무 결정 값이라 코드에 고정하지 않는다.
 *
 * @param enabled 정기 재계산 게이트 (기본 false). 운영 DDL(R1 · R2) 적용 뒤 켠다
 * @param staleAfter 마지막 계산이 이 시간보다 오래되면 목록 응답에 stale=true 를 싣는다
 * @param defaultLeadTimeDays 상품별 납기가 없을 때 쓰는 기본 납기(일). 비우면 납기 없는 SKU 는 수량을 내지 않는다
 * @param lowSampleQuantity 판매 기간 순판매가 이보다 적으면 "판매 적음"으로 표시한다
 */
@ConfigurationProperties(prefix = "stock.reorder")
public record StockReorderProperties(
    boolean enabled, Duration initialDelay, Duration fixedDelay, Duration staleAfter, int salesWindowDays, Integer defaultLeadTimeDays, int safetyDays,
    int coverDays, long lowSampleQuantity
) {

    public static final String ENABLED = "stock.reorder.enabled";

    public StockReorderProperties {
        requirePositive(initialDelay, "stock.reorder.initial-delay");
        requirePositive(fixedDelay, "stock.reorder.fixed-delay");
        requirePositive(staleAfter, "stock.reorder.stale-after");
        new StockReorderPolicy.Settings(salesWindowDays, defaultLeadTimeDays, safetyDays, coverDays, lowSampleQuantity);
    }

    public StockReorderPolicy.Settings settings() {
        return new StockReorderPolicy.Settings(salesWindowDays, defaultLeadTimeDays, safetyDays, coverDays, lowSampleQuantity);
    }

    private static void requirePositive(Duration duration, String key) {
        Objects.requireNonNull(duration, key + " 설정이 없습니다.");
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(key + " 는 0 보다 커야 합니다: " + duration);
        }
    }
}
