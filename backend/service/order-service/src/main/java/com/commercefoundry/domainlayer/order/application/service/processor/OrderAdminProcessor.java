package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.command.OrderAdminSearchCommand;
import com.commercefoundry.domainlayer.order.application.command.OrderStatusChangeCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.model.OrderAdminDetail;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.info.OrderAdminSummaryInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderStatusHistoryInfo;
import com.commercefoundry.domainlayer.order.domain.model.AdminStatusChangePolicy;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 어드민 주문 — 목록 · 상세 · 상태 변경 (#17). 어떤 전이를 해도 되는지는 {@link AdminStatusChangePolicy} 가 정하고, 표 검사는 도메인 {@code changeStatus} 가 다시 한다.
 *
 * <p>상태 변경은 주문마다 새 트랜잭션({@code REQUIRES_NEW}, 5초)이다 — 일괄 변경의 한 건 실패가 다른 건을 되돌리지 않는다. 읽은 뒤 다른 곳(고객 취소 · 결제 · 다른 운영자)이
 * 먼저 커밋했으면 merge 의 버전 비교가 {@code OptimisticLockingFailureException} 으로 이 트랜잭션을 되돌린다 — 둘 중 하나만 성공한다.
 */
@Component
@RequiredArgsConstructor
public class OrderAdminProcessor {

    /** 출고 쪽으로 나아가는 어드민 목표 — 출고를 막는 취소가 있으면 거부한다(#695 PR-1). 배송 완료는 이미 나간 물건이라 넣지 않는다. */
    private static final Set<OrderStatus> FULFILLMENT_PROGRESS_TARGETS = Collections.unmodifiableSet(EnumSet.of(OrderStatus.MAKING, OrderStatus.PREPARING));

    private final OrderRepositoryPort orderRepositoryPort;
    private final ClaimRepositoryPort claimRepositoryPort;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final Clock clock;

    @Transactional(readOnly = true, timeout = 5)
    public Page<OrderAdminSummaryInfo> search(OrderAdminSearchCommand command) {
        return orderRepositoryPort.findAdminSummaryPage(command.status() == null ? null : command.status().toOrderStatus(), command.fromOrOpen(), command.toOrOpen(),
            command.page(), command.size()).map(OrderAdminSummaryInfo::from);
    }

    /**
     * 없는 주문이면 {@code NOT_FOUND_ORDER}(404). 항목별 취소 수량(#684 PR-3)은 주문 하나의 수량 합 질의 한 번이다 — 처리 중 · 환불 실패 취소도 넣는다
     * ({@link ClaimRepositoryPort#sumCanceledQuantities}, 부분 취소 접수와 같은 규칙). 포트의 {@code long} 수량은 주문 수량({@code int}) 이하라 여기서 한 번 바꾼다.
     */
    @Transactional(readOnly = true, timeout = 5)
    public OrderAdminDetail getDetail(long orderId) {
        Order order = orderRepositoryPort.findById(orderId).orElseThrow(() -> new OrderException(OrderErrorCode.NOT_FOUND_ORDER));
        Map<Long, Integer> canceled = new HashMap<>();
        claimRepositoryPort.sumCanceledQuantities(orderId).forEach((orderItemId, quantity) -> canceled.put(orderItemId, Math.toIntExact(quantity)));
        return new OrderAdminDetail(order, orderRepositoryPort.findHistories(orderId).stream().map(OrderStatusHistoryInfo::from).toList(),
            AdminStatusChangePolicy.manualTargets(order), canceled);
    }

    /**
     * 주문 하나의 상태를 바꾼다. 단건 PATCH · 일괄 변경이 모두 이 메서드를 주문마다 부른다.
     *
     * <p>목표가 제작 중 · 상품 준비중이면 출고를 막는 취소({@link Claim#holdsFulfillment()} — 열린 취소 · 정리 불가로 닫힌 취소)가 없어야 한다(#695 PR-1). 환불된
     * 수량을 제작 · 포장으로 넘기지 않게 하고, 출고 반영의 같은 판정과 짝을 맞춘다. 배송 중 → 배송 완료는 이미 나간 물건이라 막지 않는다. 이미 목표 상태(false)면 보지 않는다.
     *
     * @return 바꿨으면 true, 이미 그 상태라 바꾸지 않았으면 false(성공으로 본다 — 재시도 · 일괄 재실행이 안전하다)
     * @throws OrderException 없는 주문 {@code NOT_FOUND_ORDER} · 표 밖 · 출고 보류 취소가 있음 {@code ORDER_STATUS_TRANSITION_INVALID} · 다른 흐름의 전이
     *     {@code ADMIN_STATUS_CHANGE_NOT_ALLOWED} · 맞춤 제작 항목 없이 제작 중 {@code MAKING_REQUIRES_CUSTOM_ORDER_ITEM}
     * @throws org.springframework.dao.OptimisticLockingFailureException 읽은 뒤 다른 곳이 먼저 바꿨을 때 (이 트랜잭션은 롤백)
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public boolean changeStatus(long orderId, OrderStatusChangeCommand command, long adminId) {
        Order order = orderRepositoryPort.findById(orderId).orElseThrow(() -> new OrderException(OrderErrorCode.NOT_FOUND_ORDER));
        return switch (AdminStatusChangePolicy.decide(order, command.status())) {
            case ALREADY -> false;
            case NOT_IN_TABLE -> throw new OrderException(OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID, order.status().getDisplayName());
            case NOT_MANUAL -> throw new OrderException(OrderErrorCode.ADMIN_STATUS_CHANGE_NOT_ALLOWED, command.status().getDisplayName());
            case MAKING_WITHOUT_CUSTOM_ITEM -> throw new OrderException(OrderErrorCode.MAKING_REQUIRES_CUSTOM_ORDER_ITEM);
            case ALLOWED -> {
                if (command.status() == OrderStatus.DELIVERED && command.reason() == null) {
                    throw new OrderException(OrderErrorCode.DELIVERED_REASON_REQUIRED);
                }
                if (FULFILLMENT_PROGRESS_TARGETS.contains(command.status()) && claimRepositoryPort.existsFulfillmentHoldingCancellation(orderId)) {
                    throw new OrderException(OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID, OrderFulfillmentProcessor.FULFILLMENT_HOLD_STATUS_NAME);
                }
                // 배송 완료는 시각(자동 구매 확정 기준)을 함께 남기는 전용 메서드로 바꾼다 — 수동 완료도 delivery-service 의 완료와 같은 칸을 채운다 (#18)
                Order changed = command.status() == OrderStatus.DELIVERED ? order.deliver(clock.instant()) : order.changeStatus(command.status());
                orderRepositoryPort.saveStatusChange(changed,
                    OrderStatusHistory.changedByAdmin(snowflakeIdGenerator.generateId(), order, changed, adminId, command.reason()));
                yield true;
            }
        };
    }
}
