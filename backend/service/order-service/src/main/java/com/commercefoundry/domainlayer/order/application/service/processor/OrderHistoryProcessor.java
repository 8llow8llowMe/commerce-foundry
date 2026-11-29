package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderMemberSummaryInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderEventPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderMemberSummaryQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderCancelReason;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.global.properties.OrderCancellationProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객 주문 내역 · 상세 · 결제 전 취소 (#16 PR-1). 주문은 늘 회원 아이디와 함께 읽는다 — 남의 주문은 없는 주문({@code NOT_FOUND_ORDER})이다.
 *
 * <p>결제 전 취소는 주문 상태 · {@code CUSTOMER} 이력 · {@code order-canceled} outbox 가 한 트랜잭션(5초)이다 — 함께 커밋되거나 함께 롤백된다
 * ({@code order-flow-guide.md} §3-5). 읽은 뒤 결제 완료 · 만료가 먼저 커밋했으면 merge 의 버전 비교가 {@code OptimisticLockingFailureException} 으로 되돌린다.
 */
@Component
@RequiredArgsConstructor
public class OrderHistoryProcessor {

    private final OrderRepositoryPort orderRepositoryPort;
    private final OrderEventPort orderEventPort;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final OrderCancellationProperties orderCancellationProperties;
    private final ClaimRepositoryPort claimRepositoryPort;

    /**
     * 고객 주문 내역 한 쪽 — 줄마다 {@link #cancelable(Order)} 와 같은 규칙으로 {@code cancelable} 을 채운다. 거절된 취소는 상태 판정이 true 인 결제 후 주문만 모아
     * 한 번에 묻는다(N+1 방지, 없으면 묻지 않는다).
     */
    @Transactional(readOnly = true, timeout = 5)
    public Slice<OrderMemberSummaryInfo> findSlice(long memberId, int page, int size) {
        Slice<OrderMemberSummaryQueryResult> slice = orderRepositoryPort.findMemberSummarySlice(memberId, page, size);
        Set<Long> candidates = slice.getContent().stream()
            .filter(result -> needsRejectionCheck(result.status()))
            .map(OrderMemberSummaryQueryResult::orderId)
            .collect(Collectors.toSet());
        Set<Long> rejected = candidates.isEmpty() ? Set.of() : claimRepositoryPort.findOrderIdsBlockingCustomerCancellation(candidates);
        return slice.map(result -> OrderMemberSummaryInfo.from(result, cancelableByStatus(result.status()) && !rejected.contains(result.orderId())));
    }

    /**
     * 고객 응답의 {@code cancelable} (주문 상세 · 취소 · 구매 확정 응답) — 상태 판정이 true 이고, 결제 후 주문이면 고객 전체 취소를 막는 클레임이 없을 때만 true 다.
     * 상태 판정은 결제 대기는 늘, 결제 후 상태는 결제 후 취소가 열려 있을 때({@code order.cancellation.retry.enabled})만이고 제작 중은 {@code allow-while-making} 을
     * 따른다 (#16 PR-2, 정본 {@link OrderStatus#isCancelableByCustomer(boolean, boolean)}). 클레임 판정은 재취소의 {@code ORDER_055} 와 같은
     * {@link Claim#blocksCustomerCancellation()}(결정적 전체 취소 키의 거절된 취소, #17 A4 PR-3)이다. 상태 판정이 false 거나 결제 대기면 클레임을 읽지 않는다.
     * 클레임은 내역과 같은 묶음 질의를 주문 하나로 부른다(항목은 읽지 않는다). 트랜잭션을 따로 열지 않는다 — 주문은 앞선 {@link #get} 에서 읽은 값이라 사이에 바뀐 거절을
     * 한 번 늦게 볼 수 있지만, 표시용 값이고 실제 재취소는 주문 잠금 안의 {@code ORDER_055} 가 막는다.
     */
    public boolean cancelable(Order order) {
        if (!cancelableByStatus(order.status())) {
            return false;
        }
        if (!needsRejectionCheck(order.status())) {
            return true;
        }
        return claimRepositoryPort.findOrderIdsBlockingCustomerCancellation(Set.of(order.id())).isEmpty();
    }

    private boolean cancelableByStatus(OrderStatus status) {
        return status.isCancelableByCustomer(orderCancellationProperties.allowWhileMaking(), orderCancellationProperties.paidCancellationOpen());
    }

    /** 거절된 취소를 볼 주문인가 — 상태 판정이 true 인 결제 후 주문이다. 결제 대기는 결제 후 취소 클레임이 생길 수 없어 묻지 않는다. */
    private boolean needsRejectionCheck(OrderStatus status) {
        return status != OrderStatus.PENDING_PAYMENT && cancelableByStatus(status);
    }

    /** 없거나 남의 주문이면 {@code NOT_FOUND_ORDER}(404). */
    @Transactional(readOnly = true, timeout = 5)
    public Order get(long memberId, long orderId) {
        return orderRepositoryPort.findByIdAndMemberId(orderId, memberId).orElseThrow(() -> new OrderException(OrderErrorCode.NOT_FOUND_ORDER));
    }

    /**
     * 결제 전 취소.
     *
     * @return 취소된 주문 — 이미 취소돼 있었으면 읽은 그대로(아무것도 쓰지 않는다)
     * @throws OrderException 없거나 남의 주문 {@code NOT_FOUND_ORDER} · 결제 대기가 아닌 상태 {@code ORDER_STATUS_TRANSITION_INVALID}
     * @throws org.springframework.dao.OptimisticLockingFailureException 읽은 뒤 다른 곳이 먼저 바꿨을 때 (이 트랜잭션은 롤백)
     */
    @Transactional(timeout = 5)
    public Order cancel(long memberId, long orderId, OrderCancelReason reason) {
        Order order = get(memberId, orderId);
        if (order.status() == OrderStatus.CANCELED) {
            return order;
        }
        if (!order.isCancelableBeforePayment()) {
            throw new OrderException(OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID, order.status().getDisplayName());
        }
        Order canceled = order.cancelBeforePayment();
        orderRepositoryPort.saveCustomerCancel(canceled, OrderStatusHistory.canceledByCustomer(snowflakeIdGenerator.generateId(), order, reason));
        orderEventPort.canceled(order.id(), order.stockReservationId(), reason);
        return canceled;
    }

    /** 배송 완료 주문의 고객 구매 확정. 반복 요청은 이력을 더하지 않는다. */
    @Transactional(timeout = 5)
    public Order confirmPurchase(long memberId, long orderId) {
        Order order = get(memberId, orderId);
        if (order.status() == OrderStatus.PURCHASE_CONFIRMED) {
            return order;
        }
        if (order.status() != OrderStatus.DELIVERED) {
            throw new OrderException(OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID, order.status().getDisplayName());
        }
        Order confirmed = order.changeStatus(OrderStatus.PURCHASE_CONFIRMED);
        orderRepositoryPort.saveStatusChange(confirmed,
            OrderStatusHistory.confirmedByCustomer(snowflakeIdGenerator.generateId(), order));
        return confirmed;
    }
}
