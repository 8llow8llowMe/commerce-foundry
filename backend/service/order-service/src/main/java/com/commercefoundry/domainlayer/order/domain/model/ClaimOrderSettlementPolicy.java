package com.commercefoundry.domainlayer.order.domain.model;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 정리 불가 클레임의 주문 정리 판정 (#695 PR-2 · PR-4, {@code order-flow-guide.md} §5 "주문 정리") — 환불은 기록됐는데 주문을 정리하지 못해
 * {@code RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)} 로 닫힌 취소({@link Claim#isUnsettledCancellation()}) · 반품({@link Claim#isUnsettledReturn()})을
 * 운영자가 어떻게 정리할지 정한다. 순수 판정이고 미리보기와 실행이 이 메서드 하나를 쓴다. 새 환불을 부르지 않는다 — 대조는 저장된 값(주문서 · 결제 기록 · 클레임)만 본다.
 *
 * <table>
 *   <caption>취소의 정리 방법 (위에서부터 처음 맞는 줄)</caption>
 *   <tr><th>조건</th><th>결과</th></tr>
 *   <tr><td>정리 불가 취소 · 반품이 아님</td><td>{@link Blocker#NOT_TARGET}</td></tr>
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
 * 취소된 수량이 출고될 수 있다. 취소는 늘 재고 복원으로 잇고(출고 뒤 종결만 빼고), 출고된 주문은 재고를 되돌리지 않는다.
 *
 * <p><b>반품</b>(#695 PR-4)은 결제 대기 · 열린 취소 · 데이터 이상(없는 항목 · 수량 초과 · 취소 뒤 남은 수량 없음)까지 취소와 같은 순서로 막고, 다음 상태는 {@link ReturnRefundPolicy#outcome} 이 클레임 전부로 다시
 * 판정한 결과로 {@link Order#settleUnsettledReturn} 의 표({@link Order#unsettledReturnStatus})가 정한다(불가면 {@link Blocker#ORDER_NOT_SETTLEABLE}) — 반품 완료로 바뀜
 * {@link Action#COMPLETE_RETURN}, 배송 완료로 돌아감 {@link Action#RESUME_DELIVERED}, 그대로 {@link Action#KEEP_ORDER}. 재고는 승인 기록의 재고로 되돌림
 * ({@link Claim#requiresRestoration()})을 그대로 따른다 — 검수 뒤 돌아온 물건에 대한 결정이라 취소의 "출고된 주문은 복원 금지"와 근거가 다르다. 반품은 출고 보류와 무관하다.
 *
 * <p>정리 방법이 정해져도 돈 대조({@link RefundCheck})가 어긋나면 {@link Blocker#REFUND_TOTAL_MISMATCH} 다 — 모든 정리 방법에 적용한다. 같은 주문에 이 클레임 말고
 * 정리 불가 취소가 남아 있으면 {@link Notice#OTHER_UNSETTLED_CANCELLATION}, 정리 불가 반품이 남아 있으면 {@link Notice#OTHER_UNSETTLED_RETURN} 을 대상 유형과 무관하게
 * 붙인다 — 이 정리는 이 클레임만 다루고, 남은 취소가 정리될 때까지 출고 보류도 남는다. 재고로 되돌리는 반품에는 {@link Notice#MANUAL_RESTOCK_CHECK} 를 붙인다.
 * 안내는 표시 전용이다 — 실행의 재대조(409 {@code ORDER_076})는 주문 상태와 정리 방법만 본다.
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
        if (!claim.isUnsettled()) {
            return Plan.blocked(Blocker.NOT_TARGET, refundCheck);
        }
        if (order.isAwaitingPaymentApproval()) {
            return Plan.blocked(Blocker.ORDER_NOT_SETTLEABLE, refundCheck);
        }
        if (claims.stream().anyMatch(Claim::isOpenCancellation)) {
            return Plan.blocked(Blocker.OTHER_CANCELLATION_OPEN, refundCheck);
        }
        return claim.isUnsettledReturn() ? planReturn(claim, order, claims, refundCheck) : planCancellation(claim, order, claims, refundCheck);
    }

    private static Plan planCancellation(Claim claim, Order order, List<Claim> claims, RefundCheck refundCheck) {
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
        Notice other = otherUnsettled(claim, claims, Claim::isUnsettledCancellation) ? Notice.OTHER_UNSETTLED_CANCELLATION : null;
        Notice otherReturn = otherUnsettled(claim, claims, Claim::isUnsettledReturn) ? Notice.OTHER_UNSETTLED_RETURN : null;
        if (order.isShippedOrLater()) {
            return planned(Action.CLOSE_WITHOUT_RESTOCK, null, null, order.status(), false, refundCheck,
                notices(Notice.RETRIEVE_SHIPPED_GOODS, other, otherReturn));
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
        Action action = cancellationActionOf(order.status(), next);
        if (action == null) {
            return Plan.blocked(Blocker.ORDER_NOT_SETTLEABLE, refundCheck);
        }
        Notice remaining = outcome == CancellationRefundPolicy.CancellationOutcome.PARTIALLY_CANCELED ? Notice.REMAINING_QUANTITY_SHIPS : null;
        return planned(action, outcome, null, next, true, refundCheck, notices(remaining, other, otherReturn));
    }

    /** 반품 정리 (#695 PR-4) — 다음 상태는 {@link Order#unsettledReturnStatus} 의 표, 재고는 승인 기록의 재고로 되돌림이다. */
    private static Plan planReturn(Claim claim, Order order, List<Claim> claims, RefundCheck refundCheck) {
        if (hasUnknownItem(order, claims)) {
            // 반품 판정은 주문 항목만 돌아 없는 항목을 놓친다 — 취소 판정과 같이 데이터 이상으로 막는다
            return Plan.blocked(Blocker.ORDER_NOT_SETTLEABLE, refundCheck);
        }
        ReturnRefundPolicy.ReturnOutcome outcome;
        OrderStatus next;
        try {
            // 정산된 취소 · 반품 수량이 주문 수량을 넘거나 취소 뒤 남은 수량이 없으면 데이터 이상이다
            outcome = ReturnRefundPolicy.outcome(order, claims);
            next = order.unsettledReturnStatus(outcome);
        } catch (IllegalStateException | OrderStatusTransitionException notSettleable) {
            return Plan.blocked(Blocker.ORDER_NOT_SETTLEABLE, refundCheck);
        }
        Action action = returnActionOf(order.status(), next);
        if (action == null) {
            return Plan.blocked(Blocker.ORDER_NOT_SETTLEABLE, refundCheck);
        }
        boolean restock = claim.requiresRestoration();
        return planned(action, null, outcome, next, restock, refundCheck, notices(
            // 재고로 되돌리는 반품은 손으로 이미 넣은 수량이 없는지 확인하게 한다 — 복원 단계는 이 클레임 수량을 그대로 더한다(이중 복원 방지)
            restock ? Notice.MANUAL_RESTOCK_CHECK : Notice.RETURN_NOT_RESTOCKED,
            order.status() == OrderStatus.PURCHASE_CONFIRMED && outcome == ReturnRefundPolicy.ReturnOutcome.RETURNED ? Notice.PURCHASE_CONFIRMED_KEPT : null,
            outcome == ReturnRefundPolicy.ReturnOutcome.STILL_REQUESTED ? Notice.OTHER_RETURN_OPEN : null,
            otherUnsettled(claim, claims, Claim::isUnsettledReturn) ? Notice.OTHER_UNSETTLED_RETURN : null,
            otherUnsettled(claim, claims, Claim::isUnsettledCancellation) ? Notice.OTHER_UNSETTLED_CANCELLATION : null));
    }

    /** 같은 주문에 이 클레임 말고 {@code kind} 에 맞는 정리 불가 클레임이 남아 있는가 — 유형과 무관하게 "정리할 클레임 더 있음" 안내를 정한다. */
    private static boolean otherUnsettled(Claim claim, List<Claim> claims, Predicate<Claim> kind) {
        return claims.stream().anyMatch(each -> each.id() != claim.id() && kind.test(each));
    }

    private static Plan planned(
        Action action, CancellationRefundPolicy.CancellationOutcome outcome, ReturnRefundPolicy.ReturnOutcome returnOutcome, OrderStatus next,
        boolean restoresStock, RefundCheck refundCheck, List<Notice> notices
    ) {
        if (!refundCheck.matched()) {
            return Plan.blocked(Blocker.REFUND_TOTAL_MISMATCH, refundCheck);
        }
        return new Plan(action, null, outcome, returnOutcome, next, restoresStock, refundCheck, notices);
    }

    /** 취소로 본 정리 방법 — 취소 완료로 바뀜 · 결제 완료로 돌아감 · 그대로. 그 밖의 바뀜은 도메인 전이와 어긋난 것이라 null(판정 불가)이다. */
    private static Action cancellationActionOf(OrderStatus current, OrderStatus next) {
        if (next == current) {
            return Action.KEEP_ORDER;
        }
        if (next == OrderStatus.CANCELED) {
            return Action.CANCEL_ORDER;
        }
        return current == OrderStatus.CANCEL_REQUESTED && next == OrderStatus.PAID ? Action.RESUME_ORDER : null;
    }

    /** 반품 판정에 드는 클레임(정산된 취소 · 정산된 반품 · 열린 반품)에 주문에 없는 항목이 있는가. */
    private static boolean hasUnknownItem(Order order, List<Claim> claims) {
        return claims.stream().filter(each -> each.isSettledCancellation() || each.isSettledReturn() || each.isOpenReturn())
            .flatMap(each -> each.items().stream()).anyMatch(item -> !order.itemIds().contains(item.orderItemId()));
    }

    /** 반품으로 본 정리 방법 — 반품 완료로 바뀜 · 배송 완료로 돌아감 · 그대로. 그 밖의 바뀜은 도메인 표와 어긋난 것이라 null(판정 불가)이다. */
    private static Action returnActionOf(OrderStatus current, OrderStatus next) {
        if (next == current) {
            return Action.KEEP_ORDER;
        }
        if (next == OrderStatus.RETURNED) {
            return Action.COMPLETE_RETURN;
        }
        return current == OrderStatus.RETURN_REQUESTED && next == OrderStatus.DELIVERED ? Action.RESUME_DELIVERED : null;
    }

    /** 안내 목록 — null 은 건너뛴다. */
    private static List<Notice> notices(Notice... candidates) {
        List<Notice> notices = new ArrayList<>(candidates.length);
        for (Notice candidate : candidates) {
            if (candidate != null) {
                notices.add(candidate);
            }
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
     * @param outcome 취소면 클레임 전부로 다시 한 취소 판정 — 주문 정리({@link Order#settleUnsettledCancellation})의 입력이다.
     *     반품 · 출고 뒤 종결({@link Action#CLOSE_WITHOUT_RESTOCK}) · 막힘이면 null
     * @param returnOutcome 반품이면 클레임 전부로 다시 한 반품 판정 — 주문 정리({@link Order#settleUnsettledReturn})의 입력이다. 취소 · 막힘이면 null
     * @param nextOrderStatus 정리 뒤 주문 상태 — 주문 정리 결과의 상태(출고 뒤 종결은 지금 상태). 막힘이면 null
     * @param restoresStock 정리 뒤 재고 복원이 이어지는가 — 클레임이 REFUNDED(재고 복원 대기)로 열린다. 아니면 같은 커밋에서 COMPLETED 다. 취소는 출고 뒤 종결만 아니고,
     *     반품은 승인 기록의 재고로 되돌림({@link Claim#requiresRestoration()})이다. 막힘이면 false
     * @param refundCheck 돈 대조 — 막힘이어도 계산할 수 있는 만큼 싣는다(화면 참고용)
     * @param notices 운영자 안내. 막힘이면 비어 있다
     */
    public record Plan(
        Action action, Blocker blocker, CancellationRefundPolicy.CancellationOutcome outcome, ReturnRefundPolicy.ReturnOutcome returnOutcome,
        OrderStatus nextOrderStatus, boolean restoresStock, RefundCheck refundCheck, List<Notice> notices
    ) {

        public Plan {
            Objects.requireNonNull(refundCheck, "refundCheck");
            notices = List.copyOf(notices);
            if ((action == null) == (blocker == null)) {
                throw new IllegalArgumentException("정리 방법과 막힌 이유는 하나만 있습니다");
            }
            if (blocker != null && (outcome != null || returnOutcome != null || nextOrderStatus != null || restoresStock || !notices.isEmpty())) {
                throw new IllegalArgumentException("막힌 판정에는 정리 결과가 없습니다: blocker=" + blocker);
            }
            if (action != null && (nextOrderStatus == null || !refundCheck.matched() || !shapeMatches(action, outcome, returnOutcome, restoresStock))) {
                throw new IllegalArgumentException("정리 방법에는 다음 주문 상태 · 맞는 돈 대조 · 유형에 맞는 판정이 있습니다: action=" + action);
            }
        }

        /**
         * 정리 방법과 판정 · 재고 복원의 짝 — 출고 뒤 종결은 판정 없이 복원하지 않고, 취소 쪽 방법은 취소 판정과 복원, 반품 쪽 방법은 반품 판정(복원은 승인 기록)이다.
         * 그대로는 둘 중 하나의 판정을 갖고, 취소면 복원한다.
         */
        private static boolean shapeMatches(
            Action action, CancellationRefundPolicy.CancellationOutcome outcome, ReturnRefundPolicy.ReturnOutcome returnOutcome, boolean restoresStock
        ) {
            return switch (action) {
                case CLOSE_WITHOUT_RESTOCK -> outcome == null && returnOutcome == null && !restoresStock;
                case CANCEL_ORDER, RESUME_ORDER -> outcome != null && returnOutcome == null && restoresStock;
                case COMPLETE_RETURN, RESUME_DELIVERED -> outcome == null && returnOutcome != null;
                case KEEP_ORDER -> outcome != null ? returnOutcome == null && restoresStock : returnOutcome != null;
            };
        }

        static Plan blocked(Blocker blocker, RefundCheck refundCheck) {
            return new Plan(null, blocker, null, null, null, false, refundCheck, List.of());
        }

        /** 지금 정리할 수 있는가 — 막힌 이유가 없다. */
        public boolean settleable() {
            return blocker == null;
        }
    }

    /**
     * 돈 대조 — 원격 없이 저장된 값만 본다. 기호는 P 결제 총액, Q 주문서 총액, Sc 환불이 기록된 취소({@link Claim#isSettledCancellation()})의 환불 예정액 합,
     * Sr 환불이 기록된 반품({@link Claim#isSettledReturn()})의 환불 예정액 합, D 그 반품들의 승인 차감액 합이다(정리할 클레임 포함). 검사가 모두 맞아야
     * {@code matched} 다.
     * <ol>
     *   <li>결제 완료 기록이 이 주문의 것이고, 정리할 클레임과 환불이 기록된 취소 · 반품 모두 그 결제 아이디다</li>
     *   <li>결제 금액 · 주문서 · 환불이 기록된 취소 · 반품의 환불액 · 차감액 통화가 모두 같다</li>
     *   <li>P = Q</li>
     *   <li>Sc = Q − 취소 뒤 남은 수량 금액({@link CancellationRefundPolicy#due} — 남은 수량 = 주문 수량 − 환불이 기록된 취소 수량). 3이 맞으면 P − 남은 수량 금액과 같다</li>
     *   <li>반품이 있으면 — 반품 수량이 주문 항목 안이고 취소 뒤 남은 수량 이하, Sc + Sr + D ≤ P, 취소 뒤 남은 수량을 다 반품했으면 Sc + Sr + D = P (#695 PR-4)</li>
     * </ol>
     * 정상 취소 · 반품 경로의 금액 규칙과 같은 등식이다 — 전체 취소 접수가 {@code 정산된 취소 환불 합 + due(남은 수량) = 결제 금액} 을 보고, 부분 취소 환불 합은 망원 합이다.
     * 반품 정책 금액(환불액 + 차감액)은 남은 결제액을 넘지 않고 주문을 비우는 마지막 반품은 귀책과 무관하게 남은 결제액 전부라({@link ReturnRefundPolicy}) 전량 반품의
     * 합은 결제 총액이다. 반품이 없으면 4까지만 보고 결과는 반품 정리 전과 같다.
     *
     * @param paid P. 결제 완료 기록이 없으면 null
     * @param settledRefund 실제로 나간 환불 합 — Sc + Sr(반품이 없으면 Sc). 통화가 섞였거나 합이 넘치면 null
     * @param returnDeduction D — 환불이 기록된 반품이 없으면 null. 통화가 섞였거나 합이 넘치면 null
     * @param expectedSettledRefund {@code settledRefund} 가 맞아야 할 값 — 반품이 없으면 Q − 취소 뒤 남은 수량 금액, 취소 뒤 남은 수량을 다 반품했으면 Q − D,
     *     일부만 반품했으면 하나로 정할 수 없어 null(상한 P 만 대조한다). 수량이 맞지 않거나 0 미만이면 null
     */
    public record RefundCheck(Money paid, Money settledRefund, Money returnDeduction, Money expectedSettledRefund, boolean matched) {

        /** 대조하지 못함 — 주문이 없는 클레임(데이터 이상)처럼 판정 입력이 없을 때 쓴다. 모든 칸이 null 이고 어긋남이다. */
        public static RefundCheck notChecked() {
            return new RefundCheck(null, null, null, null, false);
        }

        static RefundCheck of(Claim claim, Order order, List<Claim> claims, OrderPayment paid) {
            OrderQuote quote = order.quote();
            CurrencyCode currency = quote.currency();
            boolean samePayment = paid != null && paid.result() == OrderPayment.Result.PAID && paid.orderId() == order.id()
                && Objects.equals(claim.paymentId(), paid.paymentId());
            boolean sameCurrency = (paid == null || paid.totalAmount().currency() == currency) && quote.totalAmount().currency() == currency;
            Long canceled = 0L;
            Long returned = 0L;
            Long deduction = 0L;
            boolean hasReturn = false;
            Map<Long, Integer> canceledQuantities = new HashMap<>();
            Map<Long, Integer> returnedQuantities = new HashMap<>();
            for (Claim each : claims) {
                boolean cancellation = each.isSettledCancellation();
                if (!cancellation && !each.isSettledReturn()) {
                    continue;
                }
                samePayment &= paid != null && Objects.equals(each.paymentId(), paid.paymentId());
                sameCurrency &= each.expectedRefund().currency() == currency;
                if (cancellation) {
                    canceled = addOrNull(canceled, each.expectedRefund(), currency);
                } else {
                    hasReturn = true;
                    sameCurrency &= each.approval().deduction().currency() == currency;
                    returned = addOrNull(returned, each.expectedRefund(), currency);
                    deduction = addOrNull(deduction, each.approval().deduction(), currency);
                }
                Map<Long, Integer> quantities = cancellation ? canceledQuantities : returnedQuantities;
                for (ClaimItem item : each.items()) {
                    quantities.merge(item.orderItemId(), item.quantity(), Integer::sum);
                }
            }
            int[] remaining = remainingAfter(order, canceledQuantities);
            Long expectedCanceled = remaining == null ? null : subtractOrNull(quote.totalAmount().amount(), CancellationRefundPolicy.due(quote, remaining));
            boolean matched = samePayment && sameCurrency && paid.totalAmount().amount() == quote.totalAmount().amount()
                && canceled != null && expectedCanceled != null && canceled.longValue() == expectedCanceled.longValue();
            if (!hasReturn) {
                // 반품 없는 대조 — 반품 정리 전(#695 PR-2) 모양과 같고 차감액은 null 이다
                return new RefundCheck(paid == null ? null : paid.totalAmount(), money(canceled, currency), null, money(expectedCanceled, currency), matched);
            }
            Boolean fullyReturned = remaining == null ? null : fullyReturned(order, remaining, returnedQuantities);
            Long refunded = canceled == null || returned == null ? null : addOrNull(canceled, returned);
            Long recorded = refunded == null || deduction == null ? null : addOrNull(refunded, deduction);
            Long expected = Boolean.TRUE.equals(fullyReturned) && deduction != null ? subtractOrNull(quote.totalAmount().amount(), deduction) : null;
            // 결제 기록이 없으면 위에서 이미 어긋났다 — 단락 평가로 결제 금액을 읽지 않는다
            matched = matched && fullyReturned != null && recorded != null && recorded <= paid.totalAmount().amount()
                && (!fullyReturned || recorded.longValue() == paid.totalAmount().amount());
            return new RefundCheck(paid == null ? null : paid.totalAmount(), money(refunded, currency), money(deduction, currency), money(expected, currency),
                matched);
        }

        /** 취소 뒤 남은 수량(주문 항목 순서). 주문에 없는 항목 · 주문 수량을 넘는 취소면 null 이다. */
        private static int[] remainingAfter(Order order, Map<Long, Integer> canceledQuantities) {
            if (!order.itemIds().containsAll(canceledQuantities.keySet())) {
                return null;
            }
            int[] remaining = new int[order.itemIds().size()];
            for (int index = 0; index < remaining.length; index++) {
                remaining[index] = order.quote().lines().get(index).quantity() - canceledQuantities.getOrDefault(order.itemIds().get(index), 0);
                if (remaining[index] < 0) {
                    return null;
                }
            }
            return remaining;
        }

        /** 취소 뒤 남은 수량을 다 반품했는가. 주문에 없는 항목 · 남은 수량을 넘는 반품이면 null(데이터 이상)이다. */
        private static Boolean fullyReturned(Order order, int[] remaining, Map<Long, Integer> returnedQuantities) {
            if (!order.itemIds().containsAll(returnedQuantities.keySet())) {
                return null;
            }
            boolean all = true;
            for (int index = 0; index < remaining.length; index++) {
                int quantity = returnedQuantities.getOrDefault(order.itemIds().get(index), 0);
                if (quantity > remaining[index]) {
                    return null;
                }
                all &= quantity == remaining[index];
            }
            return all;
        }

        /** 합 — 이미 null(어긋남)이거나 통화가 다르거나 넘치면 null 이다. */
        private static Long addOrNull(Long sum, Money money, CurrencyCode currency) {
            return sum == null || money.currency() != currency ? null : addOrNull(sum, money.amount());
        }

        private static Long addOrNull(long left, long right) {
            try {
                return Math.addExact(left, right);
            } catch (ArithmeticException overflow) {
                return null;
            }
        }

        /** 차 — 넘치거나 0 미만이면 null 이다. */
        private static Long subtractOrNull(long left, long right) {
            try {
                long difference = Math.subtractExact(left, right);
                return difference < 0 ? null : difference;
            } catch (ArithmeticException overflow) {
                return null;
            }
        }

        private static Money money(Long amount, CurrencyCode currency) {
            return amount == null ? null : Money.of(amount, currency);
        }
    }

    /** 정리 방법 — 이름(코드)이 API 값이다. 화면은 미리보기의 값을 실행 요청의 {@code expectedAction} 으로 그대로 보낸다. 재고 복원 여부는 {@link Plan#restoresStock()} 이다. */
    @Getter
    @RequiredArgsConstructor
    public enum Action implements CodeNameDescribable {
        CANCEL_ORDER("주문 취소 완료", "주문을 취소 완료로 바꾸고 이 취소의 수량만 재고로 되돌립니다."),
        RESUME_ORDER("결제 완료로 복귀", "주문을 결제 완료로 되돌려 남은 수량을 출고하고, 이 취소의 수량만 재고로 되돌립니다."),
        KEEP_ORDER("주문 상태 유지", "주문 상태는 그대로 두고 이 취소 · 반품만 정리합니다. 재고를 되돌리는지는 재고 복원 여부를 따릅니다."),
        CLOSE_WITHOUT_RESTOCK("재고 복원 없이 종결", "이미 출고된 주문이라 주문 상태와 재고는 그대로 두고 이 취소를 종결합니다."),
        COMPLETE_RETURN("반품 완료", "취소 뒤 남은 모든 수량의 반품 환불이 기록돼 주문을 반품 완료로 바꿉니다. 재고를 되돌리는지는 재고 복원 여부를 따릅니다."),
        RESUME_DELIVERED("배송 완료로 복귀", "남은 반품이 없어 주문을 배송 완료로 되돌립니다. 자동 구매 확정 기한은 정상 반품 정리와 같이 다시 정합니다.");

        private final String displayName;
        private final String description;
    }

    /**
     * 데이터로 본 정리할 수 없는 이유 — 저장된 값만으로 정한다. 설정(기능 꺼짐 · 자동 처리 꺼짐)은 판정 밖이라 여기 없다 — 미리보기의 최종 막힘 이유는 application 이
     * 정한다. 실행 API 의 오류 코드와 짝을 이룬다 — {@link #NOT_TARGET} 409 {@code ORDER_041}, {@link #ORDER_NOT_SETTLEABLE} · {@link #OTHER_CANCELLATION_OPEN}
     * 409 {@code ORDER_074}, {@link #REFUND_TOTAL_MISMATCH} 409 {@code ORDER_075}.
     */
    @Getter
    @RequiredArgsConstructor
    public enum Blocker implements CodeNameDescribable {
        NOT_TARGET("정리 대상 아님", "환불은 기록됐지만 주문 상태가 맞지 않아 멈춘 결제 후 취소 · 반품이 아닙니다. 주문 정리를 할 수 없습니다."),
        ORDER_NOT_SETTLEABLE("정리 방법 판정 불가", "주문 상태나 취소 · 반품 수량이 정리 규칙에 맞지 않아 정리 방법을 정할 수 없습니다. 시스템 관리자에게 확인을 요청해 주세요."),
        OTHER_CANCELLATION_OPEN("다른 취소 진행 중", "같은 주문의 다른 취소가 아직 끝나지 않았습니다. 그 취소를 먼저 마무리해야 정리할 수 있습니다."),
        REFUND_TOTAL_MISMATCH("환불 합계 불일치", "결제 기록 · 주문 금액 · 기록된 환불 합계가 서로 맞지 않습니다. 시스템 관리자에게 확인을 요청해 주세요.");

        private final String displayName;
        private final String description;
    }

    /** 운영자 안내 — 이름(코드)이 API 값이다. 표시 전용이라 실행 요청이 보내지 않고 재대조(409 {@code ORDER_076})에도 들지 않는다. */
    @Getter
    @RequiredArgsConstructor
    public enum Notice implements CodeNameDescribable {
        RETRIEVE_SHIPPED_GOODS("출고 상품 회수 확인", "이미 출고된 주문이라 재고를 되돌리지 않습니다. 환불된 수량의 상품 회수와 재고 조정은 따로 확인해 주세요."),
        REMAINING_QUANTITY_SHIPS("남은 수량 출고", "정리 뒤 취소되지 않은 수량은 그대로 출고를 이어 갑니다."),
        OTHER_UNSETTLED_CANCELLATION("정리할 취소 더 있음",
            "같은 주문에 정리할 취소가 더 있습니다. 이 정리는 이 취소 · 반품만 다루니 남은 취소도 이어서 정리해 주세요. 남은 취소를 정리해야 출고 보류가 풀립니다."),
        RETURN_NOT_RESTOCKED("재고 미복원 반품", "반품 승인 때 재고로 되돌리지 않기로 해 재고는 그대로 두고 이 반품을 종결합니다."),
        OTHER_RETURN_OPEN("다른 반품 진행 중", "같은 주문에 아직 끝나지 않은 반품이 있어 주문은 반품 요청에 머뭅니다. 그 반품이 끝나면 주문이 정리됩니다."),
        PURCHASE_CONFIRMED_KEPT("구매 확정 주문 상태 유지", "모든 수량이 환불됐지만 주문이 이미 구매 확정이라 상태를 바꾸지 않습니다. 구매 확정에 따른 후속 처리는 따로 확인해 주세요."),
        OTHER_UNSETTLED_RETURN("정리할 반품 더 있음", "같은 주문에 정리할 반품이 더 있습니다. 이 정리는 이 취소 · 반품만 다루니 남은 반품도 이어서 정리해 주세요."),
        MANUAL_RESTOCK_CHECK("수동 재고 조정 확인",
            "정리 뒤 이 반품의 수량을 재고로 되돌립니다. 이 수량을 어드민 재고 조정 등으로 이미 재고에 넣었다면 이중 복원이 되니 정리 전에 확인해 주세요.");

        private final String displayName;
        private final String description;
    }
}
