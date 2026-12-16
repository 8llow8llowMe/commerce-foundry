package com.commercefoundry.domainlayer.order.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 정리 불가 취소의 주문 정리 판정 (#695 PR-2, {@code order-flow-guide.md} §5 "주문 정리") — 환불은 기록됐는데 주문을 정리하지 못해
 * {@code RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)} 로 닫힌 취소({@link Claim#isUnsettledCancellation()})를 운영자가 어떻게 정리할지 정한다.
 * 순수 판정이고 미리보기와 실행이 이 메서드 하나를 쓴다. 새 환불을 부르지 않는다 — 대조는 저장된 값(주문서 · 결제 기록 · 클레임)만 본다.
 *
 * <table>
 *   <caption>정리 방법 (위에서부터 처음 맞는 줄)</caption>
 *   <tr><th>조건</th><th>결과</th></tr>
 *   <tr><td>정리 불가 취소가 아님</td><td>{@link Blocker#NOT_TARGET}</td></tr>
 *   <tr><td>주문 결제 대기 · 만료</td><td>{@link Blocker#ORDER_NOT_SETTLEABLE}</td></tr>
 *   <tr><td>같은 주문에 열린 취소(환불 대기 · 환불 실패)</td><td>{@link Blocker#OTHER_CANCELLATION_OPEN}</td></tr>
 *   <tr><td>클레임 전부의 취소 판정이 데이터 이상(수량 초과 · 없는 항목)</td><td>{@link Blocker#ORDER_NOT_SETTLEABLE}</td></tr>
 *   <tr><td>배송 중 · 배송 완료 · 구매 확정 · 반품 요청 · 반품 완료</td><td>{@link Action#CLOSE_WITHOUT_RESTOCK} — 취소 판정 결과는 보지 않는다</td></tr>
 *   <tr><td>출고 전 상태인데 출고 증거(출고 시각 · 배송 완료 시각, {@link Order#hasShipmentEvidence()}) 있음</td><td>{@link Blocker#ORDER_NOT_SETTLEABLE}</td></tr>
 *   <tr><td>그 밖 — 다음 상태는 {@link Order#settleUnsettledCancellation} 의 결과다(전이 예외면 {@link Blocker#ORDER_NOT_SETTLEABLE})</td>
 *     <td>취소 완료로 바뀜 {@link Action#CANCEL_ORDER}, 결제 완료로 돌아감 {@link Action#RESUME_ORDER}, 그대로 {@link Action#KEEP_ORDER}</td></tr>
 * </table>
 *
 * <p>출고 전 상태 × 전 수량 · 일부 수량의 다음 상태 표는 {@link Order#settleUnsettledCancellation} 한 곳에 있다 — 결제 완료 · 제작 중 · 상품 준비중 · 취소 요청 +
 * 전 수량은 취소 완료, 취소 완료 + 전 수량은 그대로, 취소 요청 + 일부 수량은 결제 완료, 결제 완료 · 제작 중 + 일부 수량은 그대로, 그 밖(상품 준비중 · 취소 완료 +
 * 일부 수량)은 판정 불가다. 상품 준비중의 일부 수량은 막는다(자체 결정) — delivery 피킹 묶음이 상품 준비중 주문의 수량을 스냅숏하므로 남은 수량 출고를 다시 열면
 * 취소된 수량이 출고될 수 있다.
 *
 * <p>정리 방법이 정해져도 돈 대조({@link RefundCheck})가 어긋나면 {@link Blocker#REFUND_TOTAL_MISMATCH} 다 — 모든 정리 방법에 적용한다. 같은 주문에 다른 정리 불가 취소가
 * 남아 있으면 {@link Notice#OTHER_UNSETTLED_CANCELLATION} 을 붙인다 — 이 정리는 이 취소만 다루고, 남은 취소가 정리될 때까지 출고 보류도 남는다.
 */
public final class ClaimOrderSettlementPolicy {

    private ClaimOrderSettlementPolicy() {
    }

    /**
     * 정리 방법을 판정한다.
     *
     * @param claim 정리할 클레임 — 부르는 쪽이 읽은(실행이면 잠근) 값
     * @param order 클레임의 주문
     * @param orderClaims 이 주문의 클레임 전부(실행이면 잠금 뒤 읽은 것). {@code claim} 은 이 목록에 있든 없든 {@code claim} 값으로 바꿔 넣는다
     * @param paid 이 주문의 결제 완료 기록. 없으면 null(돈 대조가 어긋난다)
     * @throws IllegalArgumentException 다른 주문의 클레임 — 부르는 쪽 오류다
     */
    public static Plan plan(Claim claim, Order order, List<Claim> orderClaims, OrderPayment paid) {
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(orderClaims, "orderClaims");
        List<Claim> claims = withClaim(order, orderClaims, claim);
        RefundCheck refundCheck = RefundCheck.of(claim, order, claims, paid);
        if (!claim.isUnsettledCancellation()) {
            return Plan.blocked(Blocker.NOT_TARGET, refundCheck);
        }
        if (order.isAwaitingPaymentApproval()) {
            return Plan.blocked(Blocker.ORDER_NOT_SETTLEABLE, refundCheck);
        }
        if (claims.stream().anyMatch(Claim::isOpenCancellation)) {
            return Plan.blocked(Blocker.OTHER_CANCELLATION_OPEN, refundCheck);
        }
        CancellationRefundPolicy.CancellationOutcome outcome;
        try {
            // 출고 뒤 상태도 수량 데이터 이상은 같은 이유로 막는다 — 정리 방법은 출고 여부만으로 정하고 판정 결과는 아래에서 출고 전 상태만 쓴다
            outcome = CancellationRefundPolicy.outcome(order, claims);
        } catch (IllegalStateException invalid) {
            return Plan.blocked(Blocker.ORDER_NOT_SETTLEABLE, refundCheck);
        }
        if (outcome == CancellationRefundPolicy.CancellationOutcome.STILL_REQUESTED) {
            return Plan.blocked(Blocker.OTHER_CANCELLATION_OPEN, refundCheck);
        }
        boolean otherUnsettled = claims.stream().anyMatch(each -> each.id() != claim.id() && each.isUnsettledCancellation());
        if (order.isShippedOrLater()) {
            return planned(Action.CLOSE_WITHOUT_RESTOCK, null, order.status(), refundCheck, notices(Notice.RETRIEVE_SHIPPED_GOODS, otherUnsettled));
        }
        if (order.hasShipmentEvidence()) {
            return Plan.blocked(Blocker.ORDER_NOT_SETTLEABLE, refundCheck);
        }
        OrderStatus next;
        try {
            next = order.settleUnsettledCancellation(outcome).status();
        } catch (OrderStatusTransitionException notSettleable) {
            return Plan.blocked(Blocker.ORDER_NOT_SETTLEABLE, refundCheck);
        }
        Action action = actionOf(order.status(), next);
        if (action == null) {
            return Plan.blocked(Blocker.ORDER_NOT_SETTLEABLE, refundCheck);
        }
        Notice remaining = outcome == CancellationRefundPolicy.CancellationOutcome.PARTIALLY_CANCELED ? Notice.REMAINING_QUANTITY_SHIPS : null;
        return planned(action, outcome, next, refundCheck, notices(remaining, otherUnsettled));
    }

    private static Plan planned(
        Action action, CancellationRefundPolicy.CancellationOutcome outcome, OrderStatus next, RefundCheck refundCheck, List<Notice> notices
    ) {
        if (!refundCheck.matched()) {
            return Plan.blocked(Blocker.REFUND_TOTAL_MISMATCH, refundCheck);
        }
        return new Plan(action, null, outcome, next, refundCheck, notices);
    }

    /** 주문의 다음 상태로 본 정리 방법 — 취소 완료로 바뀜 · 결제 완료로 돌아감 · 그대로. 그 밖의 바뀜은 도메인 전이와 어긋난 것이라 null(판정 불가)이다. */
    private static Action actionOf(OrderStatus current, OrderStatus next) {
        if (next == current) {
            return Action.KEEP_ORDER;
        }
        if (next == OrderStatus.CANCELED) {
            return Action.CANCEL_ORDER;
        }
        return current == OrderStatus.CANCEL_REQUESTED && next == OrderStatus.PAID ? Action.RESUME_ORDER : null;
    }

    private static List<Notice> notices(Notice first, boolean otherUnsettled) {
        List<Notice> notices = new ArrayList<>(2);
        if (first != null) {
            notices.add(first);
        }
        if (otherUnsettled) {
            notices.add(Notice.OTHER_UNSETTLED_CANCELLATION);
        }
        return notices;
    }

    /** 판정 입력 — 목록에서 이 클레임을 빼고 넘겨받은 값을 넣는다({@link CancellationRefundPolicy#outcome(Order, List, Claim)} 와 같다). */
    private static List<Claim> withClaim(Order order, List<Claim> orderClaims, Claim claim) {
        List<Claim> claims = new ArrayList<>(orderClaims.size() + 1);
        for (Claim each : orderClaims) {
            if (each.orderId() != order.id()) {
                throw new IllegalArgumentException("다른 주문의 클레임입니다: claimId=" + each.id());
            }
            if (each.id() != claim.id()) {
                claims.add(each);
            }
        }
        if (claim.orderId() != order.id()) {
            throw new IllegalArgumentException("다른 주문의 클레임입니다: claimId=" + claim.id());
        }
        claims.add(claim);
        return claims;
    }

    /**
     * 판정 결과. 정리 방법({@code action})과 막힌 이유({@code blocker}) 중 하나만 있다.
     *
     * @param outcome 클레임 전부로 다시 한 취소 판정 — 주문 정리({@link Order#settleUnsettledCancellation})의 입력이다.
     *     출고 뒤 종결({@link Action#CLOSE_WITHOUT_RESTOCK})과 막힘이면 null
     * @param nextOrderStatus 정리 뒤 주문 상태 — {@code order.settleUnsettledCancellation(outcome).status()}(출고 뒤 종결은 지금 상태). 막힘이면 null
     * @param refundCheck 돈 대조 — 막힘이어도 계산할 수 있는 만큼 싣는다(화면 참고용)
     * @param notices 운영자 안내. 막힘이면 비어 있다
     */
    public record Plan(
        Action action, Blocker blocker, CancellationRefundPolicy.CancellationOutcome outcome, OrderStatus nextOrderStatus, RefundCheck refundCheck,
        List<Notice> notices
    ) {

        public Plan {
            Objects.requireNonNull(refundCheck, "refundCheck");
            notices = List.copyOf(notices);
            if ((action == null) == (blocker == null)) {
                throw new IllegalArgumentException("정리 방법과 막힌 이유는 하나만 있습니다");
            }
            if (blocker != null && (outcome != null || nextOrderStatus != null || !notices.isEmpty())) {
                throw new IllegalArgumentException("막힌 판정에는 정리 결과가 없습니다: blocker=" + blocker);
            }
            if (action != null && (nextOrderStatus == null || (action == Action.CLOSE_WITHOUT_RESTOCK) != (outcome == null) || !refundCheck.matched())) {
                throw new IllegalArgumentException("정리 방법에는 다음 주문 상태 · 맞는 돈 대조가 있고, 취소 판정은 출고 뒤 종결에만 없습니다: action=" + action);
            }
        }

        static Plan blocked(Blocker blocker, RefundCheck refundCheck) {
            return new Plan(null, blocker, null, null, refundCheck, List.of());
        }

        /** 지금 정리할 수 있는가 — 막힌 이유가 없다. */
        public boolean settleable() {
            return blocker == null;
        }

        /** 정리 뒤 재고 복원이 이어지는가 — 클레임이 REFUNDED(재고 복원 대기)로 열린다. 막힘이면 false. */
        public boolean restoresStock() {
            return action != null && action.restoresStock();
        }
    }

    /**
     * 돈 대조 — 원격 없이 저장된 값만 본다. 네 검사가 모두 맞아야 {@code matched} 다.
     * <ol>
     *   <li>결제 완료 기록이 이 주문의 것이고, 정리할 클레임과 환불이 기록된 취소 모두 그 결제 아이디다</li>
     *   <li>결제 금액 · 주문서 · 환불이 기록된 취소의 통화가 모두 같다</li>
     *   <li>결제 총액 = 주문서 총액</li>
     *   <li>환불이 기록된 취소({@link Claim#isSettledCancellation()} — 정리할 클레임 포함)의 환불 예정액 합 = 주문서 총액 − 남은 수량 금액
     *       ({@link CancellationRefundPolicy#due} — 남은 수량 = 주문 수량 − 환불이 기록된 취소 수량). 3이 맞으면 결제 총액 − 남은 수량 금액과 같다</li>
     * </ol>
     * 정상 취소 경로의 금액 규칙과 같은 등식이다 — 전체 취소 접수가 {@code 정산된 취소 환불 합 + due(남은 수량) = 결제 금액} 을 보고, 부분 취소 환불 합은 망원 합이다.
     *
     * @param paid 결제 총액. 결제 완료 기록이 없으면 null
     * @param settledRefund 환불이 기록된 취소의 환불 예정액 합. 통화가 섞였거나 합이 넘치면 null
     * @param expectedSettledRefund 주문서 총액 − 남은 수량 금액. 수량이 맞지 않거나 0 미만이면 null
     */
    public record RefundCheck(Money paid, Money settledRefund, Money expectedSettledRefund, boolean matched) {

        static RefundCheck of(Claim claim, Order order, List<Claim> claims, OrderPayment paid) {
            OrderQuote quote = order.quote();
            CurrencyCode currency = quote.currency();
            boolean samePayment = paid != null && paid.result() == OrderPayment.Result.PAID && paid.orderId() == order.id()
                && Objects.equals(claim.paymentId(), paid.paymentId());
            boolean sameCurrency = (paid == null || paid.totalAmount().currency() == currency) && quote.totalAmount().currency() == currency;
            Long settled = 0L;
            Map<Long, Integer> settledQuantities = new HashMap<>();
            for (Claim each : claims) {
                if (!each.isSettledCancellation()) {
                    continue;
                }
                samePayment &= paid != null && Objects.equals(each.paymentId(), paid.paymentId());
                if (each.expectedRefund().currency() != currency) {
                    sameCurrency = false;
                    settled = null;
                } else if (settled != null) {
                    settled = addOrNull(settled, each.expectedRefund().amount());
                }
                for (ClaimItem item : each.items()) {
                    settledQuantities.merge(item.orderItemId(), item.quantity(), Integer::sum);
                }
            }
            Long expected = expectedSettledRefund(order, settledQuantities);
            boolean matched = samePayment && sameCurrency && paid.totalAmount().amount() == quote.totalAmount().amount()
                && settled != null && expected != null && settled.longValue() == expected.longValue();
            return new RefundCheck(paid == null ? null : paid.totalAmount(), settled == null ? null : Money.of(settled, currency),
                expected == null ? null : Money.of(expected, currency), matched);
        }

        /** 주문서 총액 − 남은 수량 금액. 주문에 없는 항목 · 주문 수량을 넘는 취소 · 0 미만이면 null 이다. */
        private static Long expectedSettledRefund(Order order, Map<Long, Integer> settledQuantities) {
            OrderQuote quote = order.quote();
            if (!order.itemIds().containsAll(settledQuantities.keySet())) {
                return null;
            }
            int[] remaining = new int[order.itemIds().size()];
            for (int index = 0; index < remaining.length; index++) {
                remaining[index] = quote.lines().get(index).quantity() - settledQuantities.getOrDefault(order.itemIds().get(index), 0);
                if (remaining[index] < 0) {
                    return null;
                }
            }
            try {
                long expected = Math.subtractExact(quote.totalAmount().amount(), CancellationRefundPolicy.due(quote, remaining));
                return expected < 0 ? null : expected;
            } catch (ArithmeticException overflow) {
                return null;
            }
        }

        private static Long addOrNull(long left, long right) {
            try {
                return Math.addExact(left, right);
            } catch (ArithmeticException overflow) {
                return null;
            }
        }
    }

    /** 정리 방법 — 이름(코드)이 API 값이다. 화면은 미리보기의 값을 실행 요청의 {@code expectedAction} 으로 그대로 보낸다. */
    @Getter
    @RequiredArgsConstructor
    public enum Action implements CodeNameDescribable {
        CANCEL_ORDER("주문 취소 완료", "주문을 취소 완료로 바꾸고 이 취소의 수량만 재고로 되돌립니다."),
        RESUME_ORDER("결제 완료로 복귀", "주문을 결제 완료로 되돌려 남은 수량을 출고하고, 이 취소의 수량만 재고로 되돌립니다."),
        KEEP_ORDER("주문 상태 유지", "주문 상태는 그대로 두고 이 취소의 수량만 재고로 되돌립니다."),
        CLOSE_WITHOUT_RESTOCK("재고 복원 없이 종결", "이미 출고된 주문이라 주문 상태와 재고는 그대로 두고 이 취소를 종결합니다.");

        private final String displayName;
        private final String description;

        /** 정리 뒤 재고 복원이 이어지는가 — 클레임을 REFUNDED(재고 복원 대기)로 연다. 출고 뒤 종결만 아니고, 그때는 같은 커밋에서 COMPLETED 다. */
        public boolean restoresStock() {
            return this != CLOSE_WITHOUT_RESTOCK;
        }
    }

    /**
     * 데이터로 본 정리할 수 없는 이유 — 저장된 값만으로 정한다. 설정(기능 꺼짐 · 자동 처리 꺼짐)은 판정 밖이라 여기 없다 — 미리보기의 최종 막힘 이유는 application 이
     * 정한다. 실행 API 의 오류 코드와 짝을 이룬다 — {@link #NOT_TARGET} 409 {@code ORDER_041}, {@link #ORDER_NOT_SETTLEABLE} · {@link #OTHER_CANCELLATION_OPEN}
     * 409 {@code ORDER_074}, {@link #REFUND_TOTAL_MISMATCH} 409 {@code ORDER_075}.
     */
    @Getter
    @RequiredArgsConstructor
    public enum Blocker implements CodeNameDescribable {
        NOT_TARGET("정리 대상 아님", "환불은 기록됐지만 주문 상태가 맞지 않아 멈춘 결제 후 취소가 아닙니다. 주문 정리를 할 수 없습니다."),
        ORDER_NOT_SETTLEABLE("정리 방법 판정 불가", "주문 상태나 취소 수량이 정리 규칙에 맞지 않아 정리 방법을 정할 수 없습니다. 시스템 관리자에게 확인을 요청해 주세요."),
        OTHER_CANCELLATION_OPEN("다른 취소 진행 중", "같은 주문의 다른 취소가 아직 끝나지 않았습니다. 그 취소를 먼저 마무리해야 정리할 수 있습니다."),
        REFUND_TOTAL_MISMATCH("환불 합계 불일치", "결제 기록 · 주문 금액 · 기록된 환불 합계가 서로 맞지 않습니다. 시스템 관리자에게 확인을 요청해 주세요.");

        private final String displayName;
        private final String description;
    }

    /** 운영자 안내 — 이름(코드)이 API 값이다. */
    @Getter
    @RequiredArgsConstructor
    public enum Notice implements CodeNameDescribable {
        RETRIEVE_SHIPPED_GOODS("출고 상품 회수 확인", "이미 출고된 주문이라 재고를 되돌리지 않습니다. 환불된 수량의 상품 회수와 재고 조정은 따로 확인해 주세요."),
        REMAINING_QUANTITY_SHIPS("남은 수량 출고", "정리 뒤 취소되지 않은 수량은 그대로 출고를 이어 갑니다."),
        OTHER_UNSETTLED_CANCELLATION("정리할 취소 더 있음", "같은 주문에 정리할 취소가 더 있습니다. 이 정리는 이 취소의 수량만 재고로 되돌리고, 남은 취소를 정리해야 출고 보류가 풀립니다.");

        private final String displayName;
        private final String description;
    }
}
