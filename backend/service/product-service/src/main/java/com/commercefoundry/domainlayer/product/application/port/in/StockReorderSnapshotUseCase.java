package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;

/** 재주문 추천 스냅숏 재계산 진입점. 주기 실행 · 기능 플래그는 후속(R3) 스케줄러가 붙는다. */
public interface StockReorderSnapshotUseCase {

    StockReorderInfo.Recalculation recalculate(StockReorderPolicy.Settings settings);
}
