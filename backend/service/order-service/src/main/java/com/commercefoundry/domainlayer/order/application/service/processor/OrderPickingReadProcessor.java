package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderPickingInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPickingReadPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderPickingQueryResult;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 출고 묶음(delivery)이 읽는 피킹 스냅숏 — 항목 수량은 <b>취소 뒤 남은 수량</b>이다(#684 PR-3, {@code order-flow-guide.md} §4 "피킹 스냅숏").
 * 남은 수량 = 주문 수량 − 거절 밖 취소에 잡힌 수량({@link ClaimRepositoryPort#sumCanceledQuantitiesByOrderIds} — 정산된 취소 + 열린 취소)이고, 0 인 줄은 내지 않는다.
 * 주문은 줄이 다 빠져도 빼지 않는다 — 주문마다 스냅숏 하나라는 계약(응답에 없는 주문 = 찾을 수 없는 주문)은 그대로이고, 대상 판정은 delivery 가 한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderPickingReadProcessor {
    /** 한 번에 읽는 주문 수 상한 — delivery 출고 묶음 상한과 같고, 스냅숏 · 취소 수량 합 질의의 IN 절 길이 상한이다(#684 db L1). */
    static final int MAX_ORDERS = 20;

    private final OrderPickingReadPort readPort;
    private final ClaimRepositoryPort claimRepositoryPort;

    /**
     * 스냅숏을 먼저, 취소 수량을 나중에 읽는다(같은 읽기 트랜잭션, 두 문장). 상품 준비중으로 읽은 주문에 그 사이 생길 수 있는 취소 변경은 새 전체 취소(주문이
     * 취소 요청으로 바뀐다)뿐이다 — 부분 취소는 결제 완료에서만 받고, 정산된 취소는 되돌아가지 않으며, 취소 거절(#17 A4)은 주문이 취소 요청일 때 거절과 상태 복귀를
     * 한 커밋에 한다. 그래서 두 문장 사이의 변경은 남은 수량을 덜 내는 쪽(덜 꺼냄 · 주문이 빠짐)으로만 갈라지고 더 꺼내는 쪽으로는 갈라지지 않는다.
     */
    @Transactional(readOnly = true, timeout = 3)
    public OrderPickingInfo findAll(List<Long> orderIds) {
        if (orderIds == null || orderIds.isEmpty() || orderIds.size() > MAX_ORDERS
            || orderIds.stream().anyMatch(id -> id == null || id <= 0) || new HashSet<>(orderIds).size() != orderIds.size()) {
            throw new OrderException(OrderErrorCode.INVALID_REQUEST);
        }
        List<OrderPickingQueryResult> orders = readPort.findAll(List.copyOf(orderIds));
        // 찾은 주문만 한 질의로 묶는다(N+1 방지) — 길이는 위 상한 이하다
        Map<Long, Map<Long, Long>> canceled = claimRepositoryPort.sumCanceledQuantitiesByOrderIds(orders.stream().map(OrderPickingQueryResult::orderId).toList());
        return new OrderPickingInfo(orders.stream().map(order -> remaining(order, canceled.getOrDefault(order.orderId(), Map.of()))).toList());
    }

    /**
     * 줄마다 남은 수량을 내고 0 인 줄은 뺀다. 취소에 잡힌 수량이 주문 수량을 넘는 줄이 있으면(데이터 이상) 그 주문은 줄을 하나도 내지 않는다 — delivery 가
     * "상품이 없는 주문"으로 빼므로 잘못된 수량으로 꺼내지 않는다(fail-closed). 운영자가 찾을 수 있게 아이디만 error 로 남긴다.
     */
    private static OrderPickingInfo.Snapshot remaining(OrderPickingQueryResult order, Map<Long, Long> canceled) {
        List<OrderPickingInfo.Line> lines = new ArrayList<>();
        for (OrderPickingQueryResult.Line line : order.lines()) {
            long left = line.quantity() - canceled.getOrDefault(line.orderItemId(), 0L);
            if (left < 0) {
                log.error("picking snapshot canceled quantity exceeds ordered quantity, order lines withheld. orderId={}, orderItemId={}", order.orderId(),
                    line.orderItemId());
                return new OrderPickingInfo.Snapshot(order.orderId(), order.status(), order.countryCode(), List.of());
            }
            if (left > 0) {
                lines.add(new OrderPickingInfo.Line(line.productId(), line.skuId(), left, line.customOrder()));
            }
        }
        return new OrderPickingInfo.Snapshot(order.orderId(), order.status(), order.countryCode(), lines);
    }
}
