package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.domain.model.Claim;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface ClaimRepositoryPort {
    Optional<Claim> findByOrderIdAndRequestKey(long orderId, UUID requestKey);

    /** 클레임 하나(항목 · 버전 포함). 쓰기 쪽 Processor 가 버전을 대조한 뒤 {@link #update} 로 저장한다 — 잠그지 않는다. */
    Optional<Claim> findById(long claimId);

    /** 한 주문의 클레임(반품 · 취소)을 아이디 내림차순으로, 항목과 함께 읽는다 — 항목은 한 번의 IN 조회다 (#609). 없으면 빈 목록. */
    List<Claim> findAllByOrderId(long orderId);

    /** 호출자의 짧은 쓰기 트랜잭션에서 최신 행을 NOWAIT 잠근다. 잠금 중 외부 I/O를 하지 않는다. */
    Optional<Claim> findByIdForUpdate(long claimId);

    /**
     * 이미 반품에 잡힌 항목별 수량을 한 번에 읽는다 — {@link Claim#reservesReturnQuantity()} 인 반품(거절만 뺀 전부)을 더한다 (#17 B1). 이름은 B1 이전(REQUESTED 만 있던 때) 그대로다.
     * 환불 실패(REFUND_FAILED)는 수동 확정으로 환불될 수 있고, 복원 실패(RESTORATION_FAILED)는 환불이 이미 나갔다 — 빼면 같은 수량을 다시 반품 접수해
     * 이중 환불이 될 수 있다. 취소 클레임은 넣지 않는다.
     */
    Map<Long, Long> sumRequestedReturnQuantities(long orderId);

    /**
     * 한 주문에서 이미 취소에 잡힌 항목별 수량 (#684) — {@link Claim#reservesCancellationQuantity()} 인 취소 클레임(거절만 뺀 전부)의 항목 수량 합이다.
     * 열린 취소(환불 대기 · 환불 실패)도 넣는다 — 환불이 나갈 수 있는 수량을 빼면 같은 수량을 다시 취소 접수해 이중 환불이 된다. 반품 클레임은 넣지 않는다.
     * 부분 취소 접수는 주문 잠금 안에서 읽는다. 없으면 빈 맵.
     *
     * @return 주문 항목 아이디 → 수량
     */
    Map<Long, Long> sumCanceledQuantities(long orderId);

    /**
     * 여러 주문의 취소 수량을 한 질의로 읽는다 (#684, 피킹 잔여 수량 · 어드민 상세용) — 규칙은 {@link #sumCanceledQuantities(long)} 과 같다. 취소가 없는 주문은
     * 결과에 없다. 묶음 크기(IN 절 길이)는 부르는 쪽이 페이지 크기로 제한한다.
     *
     * @return 주문 아이디 → (주문 항목 아이디 → 수량). 빈 입력이면 질의 없이 빈 맵
     */
    Map<Long, Map<Long, Long>> sumCanceledQuantitiesByOrderIds(Collection<Long> orderIds);

    /**
     * 여러 주문 가운데 고객의 전체 취소를 막는 클레임이 있는 주문 (#17 A4 PR-3, 고객 주문 상세 · 내역의 {@code cancelable}) — 규칙은
     * {@link Claim#blocksCustomerCancellation()}(결정적 전체 취소 키의 거절된 취소)이고, 재취소 {@code ORDER_055} 와 같다. 상세는 주문 하나로 부른다 —
     * 상세와 내역이 같은 질의를 타서 값이 갈리지 않는다. 한 질의로 읽고(N+1 방지, 항목은 읽지 않는다), 묶음 크기(IN 절 길이)는 부르는 쪽이 페이지 크기로 제한한다.
     *
     * @return 막힌 주문 아이디. 빈 입력이면 질의 없이 빈 집합
     */
    Set<Long> findOrderIdsBlockingCustomerCancellation(Collection<Long> orderIds);

    /**
     * 주문의 출고 · 진행을 막는 취소가 있는가 (#695 PR-1) — 규칙은 {@link Claim#holdsFulfillment()}(열린 취소 · 정리 불가로 닫힌 취소)다. 주문 상태와 무관하다.
     * 항목을 읽지 않는 한 질의이고 {@code uk_claim_order_id_request_key} 의 앞 열(order_id)로 그 주문의 클레임만 읽는다. 호출자 트랜잭션에 참여하고 잠그지 않는다 —
     * 판정 뒤 주문 저장의 버전 비교가 경합을 가른다(취소 접수 · 정리는 주문 버전을 올린다).
     */
    boolean existsFulfillmentHoldingCancellation(long orderId);

    /**
     * 호출자의 주문 잠금 트랜잭션에 참여한다.
     *
     * @throws com.commercefoundry.domainlayer.order.application.exception.ClaimRequestKeyConflictException 같은 주문 · 같은 요청 키의 클레임이 이미 있을 때(PostgreSQL).
     *     그 밖의 제약 위반은 {@code DataIntegrityViolationException} 그대로다
     */
    Claim insert(Claim claim);

    /**
     * 저장된 클레임의 상태 · 재시도 칸을 바꾼다 (#16 PR-2). 호출자 트랜잭션에 참여하고, 버전이 다르면 낙관적 락 예외다 — 재시도 스케줄러 · 고객 요청이 같은 클레임을
     * 함께 집어도 한 쪽만 커밋한다. 항목은 바꾸지 않는다.
     *
     * @return 올라간 버전을 실은 클레임
     */
    Claim update(Claim claim);

    /**
     * 다시 보낼 클레임 (#16 PR-2, 반품 포함 #17 B2a — 이름은 그대로) — 유형별 대기 상태({@link Claim.Type#awaitingAttemptStatuses()}: 취소
     * {@code REQUESTED · REFUNDED}, 반품 {@code APPROVED · REFUNDED})이고 {@code next_attempt_at <= now} 인 클레임을 두 유형 섞어 한 질의로
     * 다음 시각 · 아이디 순으로 {@code limit} 건까지, 항목과 함께 읽는다(항목은 한 번의 IN 조회).
     */
    List<Claim> findCancellationRetryTargets(Instant now, int limit);
}
