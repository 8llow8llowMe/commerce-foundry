package com.commercefoundry.domainlayer.product.application.port.out.query;

import java.time.Instant;

/** 재주문 추천 집계 조회 결과. 수량 합은 구간별로 이미 더한 값이다. */
public final class StockReorderQueryResult {

    /** SKU별 기간 합계와 최근 7일 · 직전 7일 합계. */
    public record Sales(long skuId, long windowQuantity, long recentQuantity, long previousQuantity) {
    }

    /** 계산 대상 SKU — 삭제 안 된 상품이고 재고 관리(또는 재고 행 없음 = 수량 0) SKU 만. */
    public record Candidate(long skuId, Instant skuCreatedAt, long availableQuantity) {
    }

    private StockReorderQueryResult() {
    }
}
