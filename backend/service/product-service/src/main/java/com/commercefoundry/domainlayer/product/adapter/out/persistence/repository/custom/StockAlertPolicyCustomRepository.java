package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.custom;

import com.commercefoundry.domainlayer.product.application.port.out.query.StockAlertQueryResult;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface StockAlertPolicyCustomRepository {

    /** velocityThreshold 가 true 일 때만 재주문 추천 스냅숏을 조인해 opt-in SKU 에 판매 속도 기준을 적용한다. */
    Page<StockAlertQueryResult> findLowStocks(Pageable pageable, boolean velocityThreshold);

    /** 아이디 오름차순으로 limit개까지 읽는다. count 쿼리는 실행하지 않는다. */
    List<StockAlertQueryResult> findLowStocksAfter(long afterSkuId, int limit, boolean velocityThreshold);
}
