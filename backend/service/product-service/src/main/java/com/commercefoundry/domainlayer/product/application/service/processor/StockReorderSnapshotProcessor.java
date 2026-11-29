package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.port.out.ReorderSnapshotPort;
import com.commercefoundry.domainlayer.product.application.port.out.StockReorderSourcePort;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 재주문 추천 스냅숏 재계산. 읽기(한 스냅숏 · REPEATABLE_READ)와 쓰기(짧은 쓰기 트랜잭션)를 나눈다 — 집계 동안 상태 행을 잠그지 않는다.
 * 재고 · 선점 · 주문 상태를 바꾸지 않고 다른 서비스를 부르지 않는다.
 */
@Component
@RequiredArgsConstructor
public class StockReorderSnapshotProcessor {

    private final StockReorderSourcePort sourcePort;
    private final ReorderSnapshotPort snapshotPort;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 60)
    public List<StockReorderPolicy.Suggestion> calculate(Instant now, StockReorderPolicy.Settings settings) {
        return sourcePort.loadSources(now, settings.salesWindowDays()).stream()
            .map(source -> StockReorderPolicy.suggest(source, settings, now))
            .toList();
    }

    /** 상태 행 NOWAIT 잠금 → 계산 시각이 마지막 값보다 클 때만 전체 교체. 아니면 아무것도 쓰지 않고 false. */
    @Transactional(timeout = 30)
    public boolean replaceIfNewer(Instant now, StockReorderPolicy.Settings settings, List<StockReorderPolicy.Suggestion> suggestions) {
        Optional<Instant> last = snapshotPort.lockLastCalculatedAt();
        if (last.isPresent() && !now.isAfter(last.get())) {
            return false;
        }
        snapshotPort.replace(now, settings, suggestions, last.isPresent());
        return true;
    }
}
