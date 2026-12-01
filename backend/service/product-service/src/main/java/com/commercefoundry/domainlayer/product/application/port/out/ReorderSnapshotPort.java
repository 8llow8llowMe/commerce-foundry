package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;

public interface ReorderSnapshotPort {

    /** 상태 행을 NOWAIT 로 잠그고 마지막 계산 시각을 돌려준다. 행이 없으면 빈 값. 다른 트랜잭션이 잠갔으면 잠금 예외가 난다. */
    Optional<Instant> lockLastCalculatedAt();

    /** 잠금(또는 첫 생성) 트랜잭션 안에서 스냅숏 전체를 교체하고 상태 행을 기록한다. 첫 실행 경합은 상태 행 PK 충돌로 한쪽만 커밋된다. */
    void replace(Instant calculatedAt, StockReorderPolicy.Settings settings, List<StockReorderPolicy.Suggestion> suggestions, boolean stateExists);

    /** 잠그지 않고 상태 행을 읽는다. 아직 계산 전이면 빈 값. */
    Optional<StockReorderQueryResult.SnapshotState> findState();

    /** 스냅숏 목록 한 페이지. 같은 읽기 트랜잭션에서 {@link #findState()} 와 함께 부른다. */
    Page<StockReorderQueryResult.SuggestionRow> findSuggestions(StockReorderPolicy.Status status, int page, int size);

    /** 같은 읽기 트랜잭션에서 상태 행을 확인한 뒤 SKU 하나의 저장 수치와 조회 시점 상품명을 읽는다. */
    Optional<StockReorderQueryResult.ExplanationRow> findExplanationInput(long skuId);
}
