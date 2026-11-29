package com.commercefoundry.domainlayer.product.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * SKU별 재주문 추천 입력. 납기(일)와 입고 예정 수량 중 하나 이상을 담는다 — 둘 다 없으면 행을 두지 않는다(삭제).
 * 재고 수량과 독립이며, 입고 예정 수량은 입고 처리와 자동으로 연동하지 않는다.
 *
 * @param incomingUpdatedAt 입고 예정 수량을 마지막으로 바꾼 시각. 수량이 없으면 null
 */
public record SkuReorderSetting(long skuId, Integer leadTimeDays, Long incomingQuantity, Instant incomingUpdatedAt, Instant updatedAt) {

    public static final int MIN_LEAD_TIME_DAYS = 1;
    public static final int MAX_LEAD_TIME_DAYS = 365;

    public SkuReorderSetting {
        if (skuId <= 0) {
            throw new IllegalArgumentException("SKU 아이디는 양수여야 합니다.");
        }
        if (leadTimeDays != null && (leadTimeDays < MIN_LEAD_TIME_DAYS || leadTimeDays > MAX_LEAD_TIME_DAYS)) {
            throw new IllegalArgumentException("납기는 1~365일이어야 합니다.");
        }
        if (incomingQuantity != null && incomingQuantity < 0) {
            throw new IllegalArgumentException("입고 예정 수량은 0 이상이어야 합니다.");
        }
        if (leadTimeDays == null && incomingQuantity == null) {
            throw new IllegalArgumentException("납기 또는 입고 예정 수량 중 하나는 있어야 합니다.");
        }
        if ((incomingQuantity == null) != (incomingUpdatedAt == null)) {
            throw new IllegalArgumentException("입고 예정 수량과 변경 시각은 함께 있거나 함께 없어야 합니다.");
        }
    }

    public static boolean isEmpty(Integer leadTimeDays, Long incomingQuantity) {
        return leadTimeDays == null && incomingQuantity == null;
    }

    /**
     * 새 입력으로 설정을 만든다. 입고 예정 수량이 이전과 같으면 변경 시각을 보존해, 납기만 고쳐도
     * "입력 뒤 입고 조정이 있었는지" 판정 기준이 밀리지 않게 한다.
     */
    public static SkuReorderSetting configure(long skuId, Integer leadTimeDays, Long incomingQuantity, SkuReorderSetting previous, Instant now) {
        Instant incomingUpdatedAt = null;
        if (incomingQuantity != null) {
            boolean unchanged = previous != null && Objects.equals(previous.incomingQuantity(), incomingQuantity);
            incomingUpdatedAt = unchanged ? previous.incomingUpdatedAt() : Objects.requireNonNull(now, "now");
        }
        return new SkuReorderSetting(skuId, leadTimeDays, incomingQuantity, incomingUpdatedAt, null);
    }
}
