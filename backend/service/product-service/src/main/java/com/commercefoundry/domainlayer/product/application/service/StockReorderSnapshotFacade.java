package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderSnapshotUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.StockReorderSnapshotProcessor;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;

/**
 * 계산 기준 시각을 한 번 정하고 읽기 트랜잭션(집계 · 산식) → 쓰기 트랜잭션(교체)을 차례로 부른다. 이 메서드 자체는 트랜잭션을 열지 않는다.
 * 다른 인스턴스가 상태 행을 잡고 있거나(NOWAIT) 첫 실행이 겹쳐 상태 행 PK 가 충돌하면 BUSY 로 건너뛰고 다음 주기에 다시 계산한다.
 */
@Service
@RequiredArgsConstructor
public class StockReorderSnapshotFacade implements StockReorderSnapshotUseCase {

    private final StockReorderSnapshotProcessor processor;
    private final Clock clock;

    @Override
    public StockReorderInfo.Recalculation recalculate(StockReorderPolicy.Settings settings) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<StockReorderPolicy.Suggestion> suggestions = processor.calculate(now, settings);
        try {
            boolean replaced = processor.replaceIfNewer(now, settings, suggestions);
            return new StockReorderInfo.Recalculation(now, replaced, suggestions.size(),
                replaced ? StockReorderInfo.SkipReason.NONE : StockReorderInfo.SkipReason.STALE);
        } catch (PessimisticLockingFailureException | DataIntegrityViolationException busy) {
            return new StockReorderInfo.Recalculation(now, false, suggestions.size(), StockReorderInfo.SkipReason.BUSY);
        }
    }
}
