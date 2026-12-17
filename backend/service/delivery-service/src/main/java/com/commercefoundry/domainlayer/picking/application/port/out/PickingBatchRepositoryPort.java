package com.commercefoundry.domainlayer.picking.application.port.out;

import com.commercefoundry.domainlayer.picking.domain.model.PickingBatch;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;

/**
 * 출고 묶음 저장소. 묶음 행(버전) · 담은 주문 · 제외 주문 · 상품 옵션별 수량 · 검수 기록을 한 단위로 읽고 쓴다.
 *
 * <p>새 묶음은 대상 주문을 점유한다 — 주문당 점유 1개(#742). 점유를 정하는 것은 {@link #insert} 의 원자적 저장이고, {@link #findHoldingBatchIds} 의
 * 사전 조회는 제외 사유를 붙이는 안내와 담긴 묶음 조회(holdings)에만 쓴다. 점유는 {@link #close} 로 풀린다.
 */
public interface PickingBatchRepositoryPort {

    /** 묶음과 그 자식(주문 · 제외 · 수량 · 검수)을 묶음 아이디 조건 벌크 조회로 읽는다 — 주문 수와 무관하게 조회 수가 일정하다. */
    Optional<PickingBatch> findById(long batchId);

    /**
     * 주문마다 그 주문을 점유한 열린 묶음 아이디를 한 번에 읽는다. 점유되지 않은 주문은 맵에 없다. 빈 입력은 질의하지 않고 빈 맵이다.
     *
     * @param orderIds 주문 아이디 — 묶음 하나의 대상 또는 담긴 묶음 조회 요청(20건 이하)
     * @return 주문 아이디 → 점유한 열린 묶음 아이디
     */
    Map<Long, Long> findHoldingBatchIds(Collection<Long> orderIds);

    /**
     * 새 묶음을 저장한다(persist). 검수 기록이 없고 버전이 null 이어야 한다. 대상 주문 점유는 원자적이다 — 모두 점유하거나 하나도 점유하지 않는다.
     *
     * @return 저장된 버전을 단 묶음
     * @throws org.springframework.dao.OptimisticLockingFailureException 다른 열린 묶음이 대상 주문을 먼저 점유했다(점유 유일 키 충돌).
     *                                                                   트랜잭션은 이미 실패했다 — 호출자가 롤백하고 새 트랜잭션에서 다시 판정한다
     */
    PickingBatch insert(PickingBatch batch);

    /**
     * 검수 기록 한 건을 더한다 — 묶음 행을 버전 비교로 먼저 갱신(검수 수 +1)하고, 그다음 마지막 기록을 순번과 함께 넣는다.
     * {@code batch} 는 읽은 묶음에 {@code check} 한 결과여야 한다(기록이 정확히 한 건 늘었다).
     *
     * @return 올라간 버전을 단 묶음
     * @throws org.springframework.dao.OptimisticLockingFailureException 읽은 뒤 다른 검수가 먼저 저장됐다(버전 충돌 · 순번 유일 키 충돌)
     */
    PickingBatch addCheck(PickingBatch batch);

    /**
     * 닫은 묶음을 저장한다 — 묶음 행을 버전 비교로 먼저 갱신(닫은 시각)하고, 같은 트랜잭션에서 이 묶음이 점유하던 주문을 푼다.
     * {@code closed} 는 읽은 묶음에 {@code close} 한 결과여야 한다(버전이 있고 닫혔고 점유가 비었다). 커밋되면 풀린 주문을 새 묶음에 다시 담을 수 있다.
     *
     * @return 올라간 버전을 단 묶음
     * @throws IllegalArgumentException                                  읽어 온 묶음이 아니거나 닫히지 않았거나 점유가 남았다
     * @throws org.springframework.dao.OptimisticLockingFailureException 읽은 뒤 다른 검수 · 닫기가 먼저 저장됐다(버전 충돌) — 점유를 풀지 않았다
     */
    PickingBatch close(PickingBatch closed);
}
