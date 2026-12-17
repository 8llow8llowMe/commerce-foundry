package com.commercefoundry.domainlayer.picking.application.service.processor;

import com.commercefoundry.domainlayer.picking.application.exception.PickingErrorCode;
import com.commercefoundry.domainlayer.picking.application.exception.PickingException;
import com.commercefoundry.domainlayer.picking.application.info.PickingHoldingsInfo;
import com.commercefoundry.domainlayer.picking.application.port.out.PickingBatchRepositoryPort;
import com.commercefoundry.domainlayer.picking.domain.model.PickingBatch;
import com.commercefoundry.domainlayer.picking.domain.model.PickingCheckBlockedException;
import com.commercefoundry.domainlayer.picking.domain.model.PickingCheckSubmission;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSelection;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 출고 묶음 저장 · 조회 · 포장 검수 · 닫기. 원격 호출이 없다 — 트랜잭션은 여기만 건다.
 *
 * <p>주문 상태 · 송장 · 재고를 바꾸지 않는다. 검수에 성공해도 출고가 아니다 — 출고는 송장 등록이 한다.
 */
@Service
@RequiredArgsConstructor
public class PickingBatchProcessor {

    private final PickingBatchRepositoryPort pickingBatchRepositoryPort;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    /**
     * 판정 결과(대상 1건 이상)에서 다른 열린 묶음이 점유한 주문을 "다른 출고 묶음에 있음" 으로 빼고 새 묶음으로 저장한다 — 제외 주문과 사유도 함께.
     * 점유 조회는 안내용이고 점유는 저장의 유일 키가 정한다. 조회와 저장 사이에 다른 생성이 먼저 점유하면 이 트랜잭션은 롤백된다.
     *
     * @throws PickingException {@code NO_ELIGIBLE_ORDER}(상태로 대상 0 — 점유를 조회하지 않는다) · {@code ALL_IN_ANOTHER_BATCH}(대상이 모두 점유됨) ·
     *                          {@code CONCURRENTLY_CREATED}(저장 중 점유 충돌 — 아무것도 저장하지 않았다. 새 트랜잭션에서 다시 부를 수 있다)
     */
    @Transactional(timeout = 5)
    public PickingBatch create(PickingSelection selection) {
        if (!selection.hasTarget()) {
            throw new PickingException(PickingErrorCode.NO_ELIGIBLE_ORDER);
        }
        PickingSelection available = selection.excludingHeld(pickingBatchRepositoryPort.findHoldingBatchIds(selection.targetOrderIds()).keySet());
        if (!available.hasTarget()) {
            throw new PickingException(PickingErrorCode.ALL_IN_ANOTHER_BATCH);
        }
        try {
            return pickingBatchRepositoryPort.insert(PickingBatch.create(snowflakeIdGenerator.generateId(), available));
        } catch (OptimisticLockingFailureException exception) {
            // 점유 유일 키 충돌만 이 신호로 온다. 그 밖의 제약 위반 · 타임아웃은 중복 사유로 바꾸지 않는다
            throw new PickingException(PickingErrorCode.CONCURRENTLY_CREATED, exception);
        }
    }

    @Transactional(readOnly = true, timeout = 5)
    public PickingBatch detail(long batchId) {
        return load(batchId);
    }

    /**
     * 주문마다 그 주문을 담은 열린 묶음을 한 번의 벌크 조회로 읽는다(#742). 같은 주문은 처음 나온 자리에 한 번만 남기고, 점유가 없는 주문도 빼지 않고
     * 묶음 아이디 null 로 답한다 — 주문이 있는지는 보지 않는다(원격 조회 없음). 읽는 동안 다른 생성 · 닫기가 커밋되면 응답은 그 앞이나 뒤 어느 한쪽이다.
     *
     * @param orderIds 주문 아이디 1~20건(컨트롤러가 개수 · 형식을 검증했다)
     */
    @Transactional(readOnly = true, timeout = 5)
    public PickingHoldingsInfo holdings(List<Long> orderIds) {
        List<Long> distinct = orderIds.stream().distinct().toList();
        Map<Long, Long> holding = pickingBatchRepositoryPort.findHoldingBatchIds(distinct);
        return new PickingHoldingsInfo(distinct.stream().map(orderId -> new PickingHoldingsInfo.Holding(orderId, holding.get(orderId))).toList());
    }

    /**
     * 주문 하나를 검수한다. 같은 주문 · 같은 수량의 재요청은 저장하지 않고 지금 묶음을 돌려준다.
     *
     * @throws PickingException {@code BATCH_NOT_FOUND} · {@code INVALID_CHECK} · {@code BATCH_CLOSED}(닫힌 묶음) · {@code ORDER_NOT_HELD}(점유하지 않는 대상) ·
     *                          {@code CONCURRENTLY_CHANGED}(같은 묶음의 다른 검수 · 닫기가 먼저 저장됐다) — 모두 아무것도 저장하지 않았다
     */
    @Transactional(timeout = 5)
    public PickingBatch check(long batchId, long orderId, Map<Long, Long> quantities) {
        return checkSubmission(batchId, orderId, new PickingCheckSubmission(quantities, Map.of()));
    }

    @Transactional(timeout = 5)
    public PickingBatch checkSubmission(long batchId, long orderId, PickingCheckSubmission submission) {
        PickingBatch batch = load(batchId);
        PickingBatch next;
        try {
            next = batch.checkSubmission(orderId, submission);
        } catch (PickingCheckBlockedException exception) {
            throw new PickingException(switch (exception.reason()) {
                case BATCH_CLOSED -> PickingErrorCode.BATCH_CLOSED;
                case ORDER_NOT_HELD -> PickingErrorCode.ORDER_NOT_HELD;
            }, exception);
        } catch (IllegalArgumentException exception) {
            throw new PickingException(PickingErrorCode.INVALID_CHECK, exception);
        }
        if (next == batch) {
            return batch;
        }
        try {
            return pickingBatchRepositoryPort.addCheck(next);
        } catch (OptimisticLockingFailureException exception) {
            throw new PickingException(PickingErrorCode.CONCURRENTLY_CHANGED, exception);
        }
    }

    /**
     * 묶음을 닫는다 — 닫은 시각을 남기고 이 묶음이 점유하던 주문을 같은 트랜잭션에서 푼다. 이미 닫힌 묶음은 저장하지 않고 그대로 돌려준다(처음 닫은 시각 · 버전).
     * 버전 충돌은 다시 시도하지 않는다 — 진 닫기는 아무것도 저장하지 않았고 점유도 그대로다.
     *
     * @param now 닫은 시각(도메인이 DB 정밀도인 마이크로초로 자른다)
     * @throws PickingException {@code BATCH_NOT_FOUND} · {@code CONCURRENTLY_CHANGED}(같은 묶음의 검수 · 닫기가 먼저 저장됐다)
     */
    @Transactional(timeout = 5)
    public PickingBatch close(long batchId, Instant now) {
        PickingBatch batch = load(batchId);
        PickingBatch closed = batch.close(now);
        if (closed == batch) {
            return batch;
        }
        try {
            return pickingBatchRepositoryPort.close(closed);
        } catch (OptimisticLockingFailureException exception) {
            throw new PickingException(PickingErrorCode.CONCURRENTLY_CHANGED, exception);
        }
    }

    private PickingBatch load(long batchId) {
        return pickingBatchRepositoryPort.findById(batchId).orElseThrow(() -> new PickingException(PickingErrorCode.BATCH_NOT_FOUND));
    }
}
