package com.commercefoundry.domainlayer.order.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.ClaimEntity;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberClaimStatusCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderItemClaimQuantityQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderItemQuantityQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ClaimRepository extends JpaRepository<ClaimEntity, Long> {
    Optional<ClaimEntity> findByOrderIdAndRequestKey(long orderId, UUID requestKey);

    /** 한 주문의 클레임 — {@code uk_claim_order_id_request_key} 의 앞 열(order_id)을 탄다 (#609). */
    List<ClaimEntity> findAllByOrderIdOrderByIdDesc(long orderId);

    /**
     * 여러 주문 · 여러 요청 키 · 한 유형 · 한 상태의 클레임 (#17 A4 PR-3) — 주문 상세 · 내역의 거절된 전체 취소 조회다. 요청 키는 부르는 쪽이 주문마다 계산한 결정적 전체 취소 키다.
     * {@code uk_claim_order_id_request_key}(order_id, request_key) 의 두 열을 Index Cond 로 탄다(PostgreSQL 17 의 배열 SAOP 기준 — 16 이하는 배열 곱만큼
     * 내려갈 수 있다). 주문 아이디 × 요청 키 교차로 남의 키가 걸릴 수 있어 짝 대조는 부르는 쪽이 한다.
     */
    List<ClaimEntity> findAllByOrderIdInAndRequestKeyInAndTypeAndStatus(Collection<Long> orderIds, Collection<UUID> requestKeys, Claim.Type type,
        Claim.Status status);

    /**
     * 한 주문 · 한 유형에서 {@code statuses} 상태인 클레임의 항목별 수량 합 — 상태 집합은 도메인이 준다(반품은 {@link Claim#returnQuantityReservingStatuses()}, #17 B1,
     * 취소는 {@link Claim#cancellationQuantityReservingStatuses()}, #684).
     */
    @Query("""
        select new com.commercefoundry.domainlayer.order.application.port.out.query.OrderItemQuantityQueryResult(i.orderItemId, sum(i.quantity))
          from ClaimEntity c, ClaimItemEntity i
         where c.id = i.claimId and c.orderId = :orderId and c.type = :type and c.status in :statuses
         group by i.orderItemId
        """)
    List<OrderItemQuantityQueryResult> sumQuantities(long orderId, Claim.Type type, Collection<Claim.Status> statuses);

    /**
     * 여러 주문 · 한 유형에서 {@code statuses} 상태인 클레임의 주문별 · 항목별 수량 합 (#684) — {@link #sumQuantities} 를 주문 아이디 IN 묶음으로 한 번에 읽는다(N+1 방지).
     * {@code uk_claim_order_id_request_key}(order_id, …) 와 {@code uk_claim_item_claim_id_order_item_id}(claim_id, …) 의 앞 열을 탄다. 묶음 크기는 부르는 쪽이 정한다.
     */
    @Query("""
        select new com.commercefoundry.domainlayer.order.application.port.out.query.OrderItemClaimQuantityQueryResult(c.orderId, i.orderItemId, sum(i.quantity))
          from ClaimEntity c, ClaimItemEntity i
         where c.id = i.claimId and c.orderId in :orderIds and c.type = :type and c.status in :statuses
         group by c.orderId, i.orderItemId
        """)
    List<OrderItemClaimQuantityQueryResult> sumQuantitiesByOrderIds(Collection<Long> orderIds, Claim.Type type, Collection<Claim.Status> statuses);

    /**
     * 한 주문 · 한 유형에서 {@code openStatuses} 상태이거나 {@code failedStatus} + {@code failureCode} 인 클레임이 있는가 (#695 PR-1, 출고 보류) — 상태 · 코드는
     * 도메인이 준다({@link Claim#openCancellationStatuses()} · {@link Claim#ORDER_STATUS_UNEXPECTED}). {@code uk_claim_order_id_request_key}(order_id, …) 의 앞 열로
     * 그 주문의 클레임만 읽는다.
     */
    @Query("""
        select case when count(c) > 0 then true else false end
          from ClaimEntity c
         where c.orderId = :orderId and c.type = :type
           and (c.status in :openStatuses or (c.status = :failedStatus and c.failureCode = :failureCode))
        """)
    boolean existsHolding(long orderId, Claim.Type type, Collection<Claim.Status> openStatuses, Claim.Status failedStatus, String failureCode);

    /**
     * 한 유형의 재시도 대상 (#16 PR-2, 유형 인자화 #17 B2a) — 유형이 하나라 {@code idx_claim_type_next_attempt_at_id}(type, next_attempt_at, id) 를
     * 정렬된 범위 스캔으로 읽고 {@code limit} 건에서 멈춘다. 유형을 OR 로 섞으면 BitmapOr 뒤 전체 정렬이 되어 조기 종료를 잃으므로 유형마다 따로 부르고
     * 어댑터가 병합한다. 종결 클레임은 {@code next_attempt_at} 이 null 이라 걸리지 않는다(상태 조건은 이중 안전장치). 상태 집합은 도메인이 준다({@link Claim.Type#awaitingAttemptStatuses()}).
     */
    @Query("""
        select c from ClaimEntity c
         where c.type = :type and c.status in :statuses and c.nextAttemptAt <= :now
         order by c.nextAttemptAt asc, c.id asc
        """)
    List<ClaimEntity> findRetryTargets(Claim.Type type, Collection<Claim.Status> statuses, Instant now, Limit limit);

    /**
     * 회원 범위 클레임 상태 관측 (#884 BE-2) — 이 회원 주문들의 클레임을 (유형, 상태, REFUND_FAILED 일 때만 실패 코드)로 센다. 같은 주문의 여러 클레임은 각각 센다.
     * 주문은 {@code idx_orders_member_id_id}, 클레임은 {@code uk_claim_order_id_request_key} 의 앞 열(order_id)로 찾는다. 실패 코드 칸은 REFUND_FAILED 만 남겨
     * 다른 종결 실패(RESTORATION_FAILED)의 코드로 행이 갈라지지 않게 한다. case 식은 enum 리터럴이라 SELECT · GROUP BY 가 같은 SQL 식이 된다
     * (파라미터로 두면 PostgreSQL 이 두 식을 다른 식으로 본다). 분류(UNCONFIRMED · WAITING · OTHER)와 정렬은 부르는 쪽이 한다.
     */
    @Query("""
        select new com.commercefoundry.domainlayer.order.application.port.out.query.MemberClaimStatusCountQueryResult(c.type, c.status,
               case when c.status = com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REFUND_FAILED then c.failureCode else null end,
               count(c))
          from ClaimEntity c
         where c.orderId in (select o.id from OrderEntity o where o.memberId = :memberId)
         group by c.type, c.status,
               case when c.status = com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REFUND_FAILED then c.failureCode else null end
        """)
    List<MemberClaimStatusCountQueryResult> countByStatusOfMember(long memberId);
}
