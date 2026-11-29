package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import java.time.Instant;
import java.util.List;

public interface StockReorderSourcePort {

    /**
     * 재주문 추천 대상 SKU의 계산 입력을 읽는다. 대상은 삭제 안 된 상품의 재고 관리 SKU 중 기간 안 순판매가 있거나 재주문 설정이 있는 것이다.
     * 판매 구간: 기간 [now − salesWindowDays, now), 최근 [now − 7일, now), 직전 [now − 14일, now − 7일). 한 읽기 트랜잭션 안에서 호출한다.
     */
    List<StockReorderPolicy.Source> loadSources(Instant now, int salesWindowDays);
}
