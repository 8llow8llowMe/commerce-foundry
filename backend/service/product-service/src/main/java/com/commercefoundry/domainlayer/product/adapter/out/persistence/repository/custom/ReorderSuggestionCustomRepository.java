package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.custom;

import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderQueryResult;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface ReorderSuggestionCustomRepository {

    /** 결제 확정 시각이 [from, until) 인 선점 항목 수량을 SKU별로 합한다. 결제 전 해제 · 만료(RELEASED)는 확정 시각이 없어 빠진다. */
    List<StockReorderQueryResult.Sales> sumConfirmedSales(Instant from, Instant recentFrom, Instant previousFrom, Instant until);

    /** 같은 기간에 확정된 선점에서 결제 후 취소 · 반품으로 복원된 수량을 SKU별로 합한다(선점 코호트 — 늦은 반품도 원래 판매 기간에서 뺀다). */
    List<StockReorderQueryResult.Sales> sumRestoredSales(Instant from, Instant recentFrom, Instant previousFrom, Instant until);

    /** 받은 SKU 중 삭제 안 된 상품이고 재고 관리(재고 행 없음 포함) 인 것만 생성 시각 · 판매 가능 수량과 함께 읽는다. */
    List<StockReorderQueryResult.Candidate> findCandidates(Collection<Long> skuIds);

    /** 입고 예정 수량을 입력한 뒤 "입고" 재고 조정이 있었던 SKU. */
    List<Long> findSkuIdsRestockedAfterIncoming();
}
