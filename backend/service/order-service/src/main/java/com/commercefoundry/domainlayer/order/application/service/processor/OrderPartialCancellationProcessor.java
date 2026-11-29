package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationCommand;
import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationQuoteCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.exception.PaymentQueryException;
import com.commercefoundry.domainlayer.order.application.info.OrderPartialCancellationInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderPartialCancellationQuoteInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPaymentRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.PaymentQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.CancellationRefundPolicy;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.global.properties.OrderCancellationProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.Money;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 결제 후 고객 부분 취소 접수의 단계 (#684 PR-4a, {@code order-flow-guide.md} §1-4 "접수") — 판정(읽기) · 결제수단 확인(원격, 트랜잭션 밖) · 접수(tx1) · 결과 읽기.
 * 접수 뒤 환불 · 재고 복원은 전체 취소와 같은 엔진({@link OrderCancellationPipelineProcessor})이 잇는다 — 이 클래스는 클레임 REQUESTED 와 주문
 * 결제 완료 → 취소 요청 · 고객 이력까지만 쓴다.
 *
 * <p>같은 키 · 같은 본문의 재생은 게이트 · 상태 · 결제수단 판정보다 먼저다 — 접수 뒤 주문이 취소 요청 · 결제 완료(정리) · 취소 완료로 바뀌거나 운영 게이트가
 * 닫혀도 같은 요청의 재시도는 처음 결과(같은 클레임)를 받는다.
 *
 * <p>환불 미리보기(#684 PR-4b — {@link #prepareQuote} · {@link #quote})는 접수와 같은 판정 · 같은 산식을 쓰고 쓰지 않는다. 판정 순서와 환불 계산은 두 경로가
 * 같은 private 메서드({@code requireAcceptable} · {@code requireCheckedPayment} · {@code requireItems} · {@code payableRefund})를 불러 갈라지지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderPartialCancellationProcessor {

    /** 클레임 항목 상한 — {@link Claim} 생성자와 같다. */
    private static final int MAX_ITEMS = 50;

    /** 부분 취소를 보낼 수 있는 결제 상태 — 승인 · 부분 취소. 전액 취소 · 승인 전 · 늦은 승인 등은 결제사로 보내도 거절된다. */
    private static final Set<String> PARTIALLY_CANCELABLE_PAYMENT_STATUSES = Set.of(PaymentQueryResult.DONE, "PARTIAL_CANCELED");

    private final OrderRepositoryPort orderRepositoryPort;
    private final ClaimRepositoryPort claimRepositoryPort;
    private final OrderPaymentRepositoryPort orderPaymentRepositoryPort;
    private final PaymentQueryPort paymentQueryPort;
    private final OrderCancellationProperties properties;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final Clock clock;

    /**
     * 판정(읽기, 잠그지 않는다) — 결제수단 원격 조회 전에 값싼 거절을 끝내고 결제 아이디를 꺼낸다. 순서: 본인 주문(404) → 예약 키 · 다른 본문(409 049) →
     * 같은 키 · 같은 본문이면 재생 → 게이트(503 035) → 결제 완료만(409 020) → 거절된 전체 취소(409 055) → 결제 완료 기록(500 033).
     */
    @Transactional(readOnly = true, timeout = 5)
    public Preparation prepare(OrderPartialCancellationCommand command) {
        Order order = ownedOrder(command.memberId(), command.orderId());
        Optional<Claim> replay = findSameRequest(command);
        if (replay.isPresent()) {
            return Preparation.forReplay(replay.get());
        }
        requireAcceptable(order);
        return Preparation.forIntake(paidPaymentId(order));
    }

    /**
     * 미리보기 판정 (#684 PR-4b, 읽기 — 잠그지 않는다) — {@link #prepare} 에서 재생만 뺀 같은 순서다(미리보기에는 키가 없다): 본인 주문(404) → 게이트(503 035) →
     * 결제 완료만(409 020) → 거절된 전체 취소(409 055) → 결제 완료 기록(500 033).
     *
     * @return 결제수단을 확인할 결제 아이디
     */
    @Transactional(readOnly = true, timeout = 5)
    public long prepareQuote(long memberId, long orderId) {
        Order order = ownedOrder(memberId, orderId);
        requireAcceptable(order);
        return paidPaymentId(order);
    }

    /**
     * 결제수단 판정 (원격 — 트랜잭션 밖, 결정 2026-11-28) — payment 결제 조회로 결제사가 이 결제의 부분 취소를 받는지({@link PaymentQueryResult#allowsPartialCancellation()},
     * 모름은 불가) · 결제가 승인 · 부분 취소 상태인지 본다. 아니면 409 {@code ORDER_056}. 조회 실패(장애 · 인증 · 계약 위반)는 503 {@code ORDER_035}(다시 시도),
     * 결제가 없거나 다른 주문 · 회원의 결제면 데이터 이상이라 500 {@code ORDER_033} 이다. 잠금 · 트랜잭션 없이 부른다 — 원격 응답을 기다리며 주문 행을 쥐지 않는다.
     * 접수 · 미리보기가 같이 쓴다.
     */
    @Transactional(propagation = Propagation.NEVER)
    public void requirePartiallyCancelablePayment(long memberId, long orderId, long paymentId) {
        Optional<PaymentQueryResult> found;
        try {
            found = paymentQueryPort.findPayment(paymentId);
        } catch (PaymentQueryException exception) {
            log.warn("payment query failed for partial cancellation. orderId={}, paymentId={}, failure={}", orderId, paymentId, exception.getFailure());
            throw new OrderException(OrderErrorCode.CANCELLATION_UNAVAILABLE, exception);
        }
        PaymentQueryResult payment = found.orElse(null);
        if (payment == null || payment.orderId() != orderId || payment.memberId() != memberId) {
            log.error("payment for partial cancellation is missing or belongs to another order. orderId={}, paymentId={}, found={}", orderId, paymentId,
                payment != null);
            throw new OrderException(OrderErrorCode.CANCELLATION_PAYMENT_MISSING);
        }
        if (!payment.allowsPartialCancellation() || !PARTIALLY_CANCELABLE_PAYMENT_STATUSES.contains(payment.statusCode())) {
            throw new OrderException(OrderErrorCode.PARTIAL_CANCELLATION_NOT_SUPPORTED);
        }
    }

    /**
     * 접수(tx1) — 본인 주문을 NOWAIT 으로 잠그고 판정을 다시 한 뒤 클레임 REQUESTED · 주문 결제 완료 → 취소 요청 · {@code CUSTOMER} 이력을 한 커밋으로 남긴다.
     * 다음 시도 시각은 {@code now + lease} 라 이 요청이 바로 환불을 이어 가는 동안 재시도 스케줄러가 집지 않는다(전체 취소와 같다).
     *
     * <p>순서: 본인 주문 잠금(404) → 같은 키 재생 · 예약 키 · 다른 본문(049) → {@link #prepare} 의 게이트 · 상태 · 거절 판정 → 결제 완료 기록이 판정 때와 같은가(409 025) →
     * 항목(400 047) → 누적 수량(409 048 — 이미 취소에 잡힌 수량은 거절 밖 취소 전부. 결제 완료 주문에는 반품이 없어 반품 수량은 빼지 않는다) →
     * 환불 내역 → 0 이하 환불(409 050) → 예상 환불액 · 통화(409 051) → 클레임 · 상태 전이. "주문당 열린 취소 하나"는 주문 잠금과
     * {@link Order#requestPartialCancellation()}(결제 완료만, 멱등 분기 없음)이 지킨다.
     *
     * @param paymentId {@link #prepare} 가 꺼내고 {@link #requirePartiallyCancelablePayment} 로 확인한 결제 아이디
     */
    @Transactional(timeout = 5)
    public Requested request(OrderPartialCancellationCommand command, long paymentId) {
        Order order = orderRepositoryPort.findByIdAndMemberIdForUpdate(command.orderId(), command.memberId())
            .orElseThrow(() -> new OrderException(OrderErrorCode.NOT_FOUND_ORDER));
        // 판정 뒤 같은 키의 다른 요청이 먼저 접수했을 수 있다 — 잠금 뒤 재생을 다시 본다
        Optional<Claim> replay = findSameRequest(command);
        if (replay.isPresent()) {
            return new Requested(false, replay.get());
        }
        requireAcceptable(order);
        requireCheckedPayment(order, paymentId);
        Map<Long, Integer> toCancel = requireItems(order, command.items());
        Map<Long, Integer> alreadyCanceled = alreadyCanceled(order);
        CancellationRefundPolicy.RefundBreakdown refund = payableRefund(order, alreadyCanceled, toCancel);
        Money expected = command.expectedRefund();
        if (expected != null && (expected.amount() != refund.amount() || expected.currency() != refund.currency())) {
            throw new OrderException(OrderErrorCode.PARTIAL_CANCELLATION_REFUND_CHANGED);
        }
        Claim claim = Claim.requestPartialCancellation(snowflakeIdGenerator.generateId(), order, command.requestKey(), alreadyCanceled, toCancel, paymentId,
            command.reason(), snowflakeIdGenerator::generateId, clock.instant(), properties.retry().lease());
        orderRepositoryPort.saveStatusChange(order.requestPartialCancellation(),
            OrderStatusHistory.cancellationRequestedByCustomer(snowflakeIdGenerator.generateId(), order, command.reason()));
        return new Requested(true, claimRepositoryPort.insert(claim));
    }

    /**
     * 환불 미리보기 (#684 PR-4b, 읽기 — 잠금 · 쓰기 · 이력 없음) — 접수 tx1 에서 키 · 재생 · 예상 환불액 대조만 뺀 같은 판정 · 같은 산식이다: 본인 주문(404) →
     * 게이트 · 상태 · 거절(503 035 · 409 020 · 055) → 결제 완료 기록이 확인한 결제인가(409 025) → 항목(400 047) → 누적 수량(409 048) → 환불 내역 →
     * 0 이하(409 050). 그래서 응답 환불액은 같은 시점 · 같은 항목의 접수가 다시 계산하는 값과 같다(접수의 {@code expectedRefundAmount} 로 그대로 보내면 051 이 아니다).
     * 그 사이 다른 취소가 정산되면 접수가 051 로 다시 미리보기를 요구한다.
     *
     * @param paymentId {@link #prepareQuote} 가 꺼내고 {@link #requirePartiallyCancelablePayment} 로 확인한 결제 아이디
     */
    @Transactional(readOnly = true, timeout = 5)
    public OrderPartialCancellationQuoteInfo quote(OrderPartialCancellationQuoteCommand command, long paymentId) {
        Order order = ownedOrder(command.memberId(), command.orderId());
        requireAcceptable(order);
        requireCheckedPayment(order, paymentId);
        Map<Long, Integer> toCancel = requireItems(order, command.items());
        return OrderPartialCancellationQuoteInfo.of(order.id(), toCancel, payableRefund(order, alreadyCanceled(order), toCancel));
    }

    /**
     * 진 요청의 재생 판정 — 접수 tx1 의 잠금 · 버전 · 키 충돌, 그리고 판정 · 결제수단 확인의 상태성 거절(020 · 055 · 056, 결제 검토 LOW-1)에서 부른다.
     * 같은 키 · 같은 본문의 클레임이 먼저 접수됐으면 그 클레임이다. 다른 본문이면 409 {@code ORDER_049}, 없으면 빈 값(부르는 쪽이 처음 거절 또는 409
     * {@code ORDER_025} 로 답한다).
     *
     * @throws OrderException 없거나 남의 주문 {@code NOT_FOUND_ORDER} · 예약 키 · 다른 본문 {@code PARTIAL_CANCELLATION_KEY_REUSED}
     */
    @Transactional(readOnly = true, timeout = 5)
    public Optional<Claim> findReplay(OrderPartialCancellationCommand command) {
        ownedOrder(command.memberId(), command.orderId());
        return findSameRequest(command);
    }

    /** 응답 시점의 주문 상태 · 클레임 · 환불 내역 — 엔진 진행 뒤(또는 재생) 다시 읽는다. */
    @Transactional(readOnly = true, timeout = 5)
    public OrderPartialCancellationInfo result(long memberId, long orderId, long claimId, boolean created) {
        Order order = ownedOrder(memberId, orderId);
        Claim claim = claimRepositoryPort.findById(claimId).filter(found -> found.orderId() == orderId)
            .orElseThrow(() -> new OrderException(OrderErrorCode.NOT_FOUND_CLAIM));
        return new OrderPartialCancellationInfo(created, orderId, order.status(), claim, CancellationRefundPolicy.breakdownOf(order, claim));
    }

    /**
     * 같은 키의 클레임 — 예약 키(결정적 전체 취소 키)는 409 {@code ORDER_049} 다(같은 행을 전체 취소 재생이 읽는다). 있으면 같은 본문일 때만 재생이고, 다른 본문
     * (항목 · 수량 · 사유 · 예상 환불액, 같은 키의 반품 포함)이면 409 {@code ORDER_049} 다.
     */
    private Optional<Claim> findSameRequest(OrderPartialCancellationCommand command) {
        if (Claim.isReservedCancellationKey(command.orderId(), command.requestKey())) {
            throw new OrderException(OrderErrorCode.PARTIAL_CANCELLATION_KEY_REUSED);
        }
        Optional<Claim> existing = claimRepositoryPort.findByOrderIdAndRequestKey(command.orderId(), command.requestKey());
        if (existing.isPresent() && !command.matches(existing.get())) {
            throw new OrderException(OrderErrorCode.PARTIAL_CANCELLATION_KEY_REUSED);
        }
        return existing;
    }

    /**
     * 새 접수를 받을 수 있는가 — 기능 게이트(부분 취소 플래그 + 결제 후 취소 재시도 스케줄러, 닫히면 503 {@code ORDER_035}) → 결제 완료만(409 {@code ORDER_020}) →
     * 운영자가 거절한 전체 취소가 있는 주문(409 {@code ORDER_055} — 결제사가 이 결제의 환불을 거절했다. 고객 {@code cancelable=false} 와 같은 판정).
     */
    private void requireAcceptable(Order order) {
        if (!properties.partialCancellationOpen()) {
            throw new OrderException(OrderErrorCode.CANCELLATION_UNAVAILABLE);
        }
        if (!order.status().acceptsPartialCancellation()) {
            throw new OrderException(OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID, order.status().getDisplayName());
        }
        if (!claimRepositoryPort.findOrderIdsBlockingCustomerCancellation(List.of(order.id())).isEmpty()) {
            throw new OrderException(OrderErrorCode.CANCELLATION_ALREADY_REJECTED);
        }
    }

    /** 본인 주문 — 없거나 남의 주문이면 404 {@code ORDER_001}(존재를 숨긴다). */
    private Order ownedOrder(long memberId, long orderId) {
        return orderRepositoryPort.findByIdAndMemberId(orderId, memberId).orElseThrow(() -> new OrderException(OrderErrorCode.NOT_FOUND_ORDER));
    }

    /** 주문의 결제 완료 기록의 결제 아이디 — 없으면 데이터 이상이라 500 {@code ORDER_033} 이다(전체 취소와 같다). */
    private long paidPaymentId(Order order) {
        return orderPaymentRepositoryPort.findPaidByOrderId(order.id()).map(OrderPayment::paymentId).orElseThrow(() -> {
            log.error("paid order has no payment record for partial cancellation. orderId={}, status={}", order.id(), order.status());
            return new OrderException(OrderErrorCode.CANCELLATION_PAYMENT_MISSING);
        });
    }

    /**
     * 결제 완료 기록이 판정 때 결제수단을 확인한 결제와 같은가 — 결제 완료 기록은 주문당 하나이고 바뀌지 않는다. 판정 뒤 달라졌으면 확인한 결제수단이 이 결제의 것이
     * 아니라 다시 판정하게 한다(409 {@code ORDER_025}).
     */
    private void requireCheckedPayment(Order order, long paymentId) {
        if (paidPaymentId(order) != paymentId) {
            log.error("paid payment changed during partial cancellation. orderId={}, checkedPaymentId={}", order.id(), paymentId);
            throw new OrderException(OrderErrorCode.ORDER_CONCURRENTLY_CHANGED);
        }
    }

    /** 항목 판정 — 비었거나 상한을 넘음 · 같은 항목 두 번 · 주문에 없는 항목 · 1 미만 수량이면 400 {@code ORDER_047}. */
    private static Map<Long, Integer> requireItems(Order order, List<OrderPartialCancellationCommand.Item> items) {
        boolean invalid = items.isEmpty() || items.size() > MAX_ITEMS
            || items.stream().map(OrderPartialCancellationCommand.Item::orderItemId).distinct().count() != items.size()
            || items.stream().anyMatch(item -> item.quantity() < 1 || !order.itemIds().contains(item.orderItemId()));
        if (invalid) {
            throw new OrderException(OrderErrorCode.PARTIAL_CANCELLATION_ITEM_INVALID);
        }
        return OrderPartialCancellationCommand.quantitiesOf(items);
    }

    /**
     * 돌려줄 환불 내역 — 누적 수량(409 {@code ORDER_048}) → 산식 → 0 이하(409 {@code ORDER_050}). 접수 · 미리보기가 이것 하나로 금액을 낸다 — 미리보기 금액이
     * 접수의 예상 환불액 대조값과 갈라지지 않게.
     */
    private static CancellationRefundPolicy.RefundBreakdown payableRefund(Order order, Map<Long, Integer> alreadyCanceled, Map<Long, Integer> toCancel) {
        requireWithinOrdered(order, alreadyCanceled, toCancel);
        CancellationRefundPolicy.RefundBreakdown refund = breakdown(order, alreadyCanceled, toCancel);
        if (!refund.isPayable()) {
            throw new OrderException(OrderErrorCode.PARTIAL_CANCELLATION_REFUND_NOT_PAYABLE);
        }
        return refund;
    }

    /**
     * 이미 취소에 잡힌 항목별 수량 — 포트의 {@code Long} 합을 정책 · 팩토리의 {@code int} 로 바꾸는 곳은 여기 하나다({@code toIntExact}). int 를 넘으면 데이터
     * 이상이라 500 {@code ORDER_034} 다.
     */
    private Map<Long, Integer> alreadyCanceled(Order order) {
        Map<Long, Integer> quantities = new HashMap<>();
        try {
            claimRepositoryPort.sumCanceledQuantities(order.id()).forEach((orderItemId, quantity) -> quantities.put(orderItemId, Math.toIntExact(quantity)));
        } catch (ArithmeticException overflow) {
            log.error("canceled quantity overflows for partial cancellation. orderId={}", order.id());
            throw new OrderException(OrderErrorCode.CANCELLATION_AMOUNT_MISMATCH);
        }
        return quantities;
    }

    /** 누적 수량 — 이번에 취소할 항목마다 이미 취소에 잡힌 수량 + 이번 수량이 주문 수량을 넘으면 409 {@code ORDER_048}. */
    private static void requireWithinOrdered(Order order, Map<Long, Integer> alreadyCanceled, Map<Long, Integer> toCancel) {
        for (int index = 0; index < order.itemIds().size(); index++) {
            long orderItemId = order.itemIds().get(index);
            int requested = toCancel.getOrDefault(orderItemId, 0);
            if (requested > 0 && (long) alreadyCanceled.getOrDefault(orderItemId, 0) + requested > order.quote().lines().get(index).quantity()) {
                throw new OrderException(OrderErrorCode.PARTIAL_CANCELLATION_QUANTITY_EXCEEDED);
            }
        }
    }

    /** 환불 내역 — 정책이 거부하면(이미 취소에 잡힌 수량이 다른 항목에서 주문 수량을 넘음 · 주문에 없는 항목 등) 클레임 데이터 이상이라 500 {@code ORDER_034}. */
    private static CancellationRefundPolicy.RefundBreakdown breakdown(Order order, Map<Long, Integer> alreadyCanceled, Map<Long, Integer> toCancel) {
        try {
            return CancellationRefundPolicy.breakdown(order, alreadyCanceled, toCancel);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            log.error("partial cancellation refund cannot be calculated from order claims. orderId={}, error={}", order.id(), invalid.getClass().getSimpleName());
            throw new OrderException(OrderErrorCode.CANCELLATION_AMOUNT_MISMATCH);
        }
    }

    /**
     * 판정 결과 — 같은 키 · 같은 본문의 재생이면 {@code replay}, 새 접수면 결제수단을 확인할 {@code paymentId} 다(둘 중 하나만 있다).
     */
    public record Preparation(Claim replay, Long paymentId) {

        public Preparation {
            if ((replay == null) == (paymentId == null)) {
                throw new IllegalArgumentException("replay or paymentId required");
            }
        }

        static Preparation forReplay(Claim claim) {
            return new Preparation(claim, null);
        }

        static Preparation forIntake(long paymentId) {
            return new Preparation(null, paymentId);
        }

        public boolean isReplay() {
            return replay != null;
        }
    }

    /**
     * 접수 결과.
     *
     * @param created 이번 요청이 접수했는가 — false 면 이미 있던 같은 키 · 같은 본문 클레임의 재생이다(원격 단계를 다시 돌리지 않는다)
     */
    public record Requested(boolean created, Claim claim) {
    }
}
