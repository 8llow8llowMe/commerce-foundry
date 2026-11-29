package com.commercefoundry.domainlayer.product.adapter.in.scheduler;

import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderSnapshotUseCase;
import com.commercefoundry.global.properties.StockReorderProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 재주문 추천 스냅숏을 정기 재계산한다(#229 ②, {@code stock-alert-guide.md} 재주문 추천 절). 게이트 {@code stock.reorder.enabled} 가 꺼져 있으면 빈이 없다.
 *
 * <p>분산 락(ShedLock)을 두지 않는다. 인스턴스 여럿이 같은 시각에 돌아도 상태 행 NOWAIT 잠금과 계산 시각 엄격 증가로 한 인스턴스만 스냅숏을 바꾸고
 * 나머지는 BUSY · STALE 로 아무것도 쓰지 않는다(R2). 재고 · 주문 상태는 바꾸지 않는다. 로그는 건수 · 고정 사유 · 예외 종류만 남긴다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(StockReorderProperties.ENABLED)
public class StockReorderSnapshotScheduler {

    private final StockReorderSnapshotUseCase useCase;
    private final StockReorderProperties properties;

    @Scheduled(scheduler = "stockReorderTaskScheduler", initialDelayString = "${stock.reorder.initial-delay}",
        fixedDelayString = "${stock.reorder.fixed-delay}")
    public void recalculate() {
        try {
            StockReorderInfo.Recalculation result = useCase.recalculate(properties.settings());
            if (result.replaced()) {
                log.info("reorder suggestions recalculated. skuCount={}", result.skuCount());
            } else {
                log.info("reorder suggestions recalculation skipped. reason={}", result.skipReason());
            }
        } catch (RuntimeException exception) {
            log.warn("reorder suggestions recalculation failed. error={}", exception.getClass().getSimpleName());
        }
    }
}
