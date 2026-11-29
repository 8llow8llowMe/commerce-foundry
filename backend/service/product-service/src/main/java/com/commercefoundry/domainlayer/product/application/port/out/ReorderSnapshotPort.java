package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ReorderSnapshotPort {

    /** 상태 행을 NOWAIT 로 잠그고 마지막 계산 시각을 돌려준다. 행이 없으면 빈 값. 다른 트랜잭션이 잠갔으면 잠금 예외가 난다. */
    Optional<Instant> lockLastCalculatedAt();

    /** 잠금(또는 첫 생성) 트랜잭션 안에서 스냅숏 전체를 교체하고 상태 행을 기록한다. 첫 실행 경합은 상태 행 PK 충돌로 한쪽만 커밋된다. */
    void replace(Instant calculatedAt, StockReorderPolicy.Settings settings, List<StockReorderPolicy.Suggestion> suggestions, boolean stateExists);
}
