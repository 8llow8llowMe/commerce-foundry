package com.commercefoundry.domainlayer.order.domain.model;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.krw;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 반품 정리 뒤 재접수 유예 (#722) — 배송 완료 복귀 때 정한 자동 구매 확정 기한({@code autoConfirmDueAt})과 기존 배송 완료 기준의 경계를 도메인에서 본다.
 *
 * <p>기본 기간 P = 7일, 유예 N = 7일, 상한 M = P + 30일 = 37일(배송 완료 기준). 기한 = max(D + P, min(정리 + N, D + M)).
 * 자동 확정만 미루고 고객 직접 구매 확정 · 신규 반품 접수는 바꾸지 않는다. 배송 완료 시각 보존과 열린 반품 제외는 #722 이전 회귀를 그대로 유지한다.
 */
class OrderReturnReapplyGraceTest {
    private static final Duration PERIOD = Duration.ofDays(7);
    private static final ReturnReapplyGrace GRACE = new ReturnReapplyGrace(PERIOD, Duration.ofDays(7), Duration.ofDays(37));
    private static final Instant DELIVERED_AT = Instant.parse("2026-11-01T00:00:00Z");
    private static final long FIRST_ITEM = 101L;
    private static final long SECOND_ITEM = 102L;

    @ParameterizedTest(name = "기한 {0}µs → {1}")
    @CsvSource({"-1, DELIVERED", "0, PURCHASE_CONFIRMED", "1, PURCHASE_CONFIRMED"})
    @DisplayName("기본 기한이 지난 뒤 거절하면 거절 시각 + 유예까지 자동 확정을 미룬다 — 기한 직전은 그대로, 정각 · 직후는 확정한다")
    void lastRejectionDefersAutoConfirmationUntilGraceDue(long microsecondsFromDue, OrderStatus expected) {
        Order order = returnRequested(DELIVERED_AT);
        Claim first = requestedClaim(11, order, FIRST_ITEM);
        Instant rejectedAt = DELIVERED_AT.plus(Duration.ofDays(10));

        Order settled = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(first), reject(first, rejectedAt)), rejectedAt, GRACE);

        assertThat(settled.status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(settled.deliveredAt()).as("배송 완료 시각은 보존한다").isEqualTo(order.deliveredAt());
        Instant due = rejectedAt.plus(Duration.ofDays(7));
        assertThat(settled.autoConfirmDueAt()).isEqualTo(due);
        assertThat(confirmAt(settled, rejectedAt)).as("거절 직후에는 기본 기한이 지났어도 확정하지 않는다").isSameAs(settled);
        assertThat(confirmAt(settled, due.plus(microsecondsFromDue, ChronoUnit.MICROS)).status()).isEqualTo(expected);
    }

    @Test
    @DisplayName("일찍 거절해 유예 기한이 기본 기한보다 이르면 기한은 배송 완료 + 기본 기간이다 — 유예가 확정을 앞당기지 않는다")
    void defaultDueWinsWhenGraceEndsEarlier() {
        ReturnReapplyGrace shortGrace = new ReturnReapplyGrace(PERIOD, Duration.ofDays(2), Duration.ofDays(37));
        Order order = returnRequested(DELIVERED_AT);
        Claim first = requestedClaim(11, order, FIRST_ITEM);
        Instant rejectedAt = DELIVERED_AT.plus(Duration.ofDays(1));

        Order settled = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(first), reject(first, rejectedAt)), rejectedAt, shortGrace);

        Instant defaultDue = DELIVERED_AT.plus(PERIOD);
        assertThat(settled.autoConfirmDueAt()).isEqualTo(defaultDue);
        assertThat(confirmAt(settled, rejectedAt.plus(Duration.ofDays(2)))).as("거절 + 유예(3일째)에는 아직 기본 기한 전").isSameAs(settled);
        assertThat(confirmAt(settled, defaultDue.minus(1, ChronoUnit.MICROS))).isSameAs(settled);
        assertThat(confirmAt(settled, defaultDue).status()).isEqualTo(OrderStatus.PURCHASE_CONFIRMED);
        // 기본 기간 설정을 뒤에 10일로 늘려도 저장된 기한이 새 기본 기한보다 먼저 확정하지 않는다
        assertThat(settled.autoConfirmPurchase(defaultDue, defaultDue.minus(Duration.ofDays(10)))).isSameAs(settled);
    }

    @Test
    @DisplayName("반복 거절은 매번 새 정리 시각으로 다시 계산하되 배송 완료 + 상한에서 멈추고, 상한이 지나면 다음 배치에서 확정한다")
    void repeatedRejectionsStopAtTheDeliveryCap() {
        Instant cap = DELIVERED_AT.plus(Duration.ofDays(37));
        Order order = returnRequested(DELIVERED_AT);
        List<Instant> dues = new ArrayList<>();
        long claimId = 11;
        // (재접수, 거절) 일수 — 거절마다 기한: 17일 · 32일 · 37일(상한) · 37일(상한)
        long[][] rounds = {{-1, 10}, {16, 25}, {31, 35}, {36, 45}};
        for (long[] round : rounds) {
            if (round[0] >= 0) {
                order = order.changeStatus(OrderStatus.RETURN_REQUESTED);
            }
            Claim open = requestedClaim(claimId++, order, FIRST_ITEM);
            Instant rejectedAt = DELIVERED_AT.plus(Duration.ofDays(round[1]));
            order = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(open), reject(open, rejectedAt)), rejectedAt, GRACE);
            dues.add(order.autoConfirmDueAt());
            assertThat(order.deliveredAt()).isEqualTo(DELIVERED_AT);
        }

        assertThat(dues).containsExactly(DELIVERED_AT.plus(Duration.ofDays(17)), DELIVERED_AT.plus(Duration.ofDays(32)), cap, cap);
        assertThat(dues).allSatisfy(due -> assertThat(due).isBeforeOrEqualTo(cap));
        assertThat(confirmAt(order, DELIVERED_AT.plus(Duration.ofDays(45))).status()).as("상한을 지난 마지막 거절 뒤에는 바로 확정 대상").isEqualTo(OrderStatus.PURCHASE_CONFIRMED);
    }

    @Test
    @DisplayName("상한이 지나도 열린 반품(반품 요청)은 강제로 확정하지 않는다")
    void openReturnAtCapIsNotForcedToConfirm() {
        Order order = returnRequested(DELIVERED_AT);
        Claim first = requestedClaim(11, order, FIRST_ITEM);
        Instant rejectedAt = DELIVERED_AT.plus(Duration.ofDays(35));
        Order settled = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(first), reject(first, rejectedAt)), rejectedAt, GRACE);
        Order requestedAgain = settled.changeStatus(OrderStatus.RETURN_REQUESTED);

        assertThat(confirmAt(requestedAgain, DELIVERED_AT.plus(Duration.ofDays(60)))).isSameAs(requestedAgain);
    }

    @ParameterizedTest(name = "배송 완료 = cutoff {0}µs → {1}")
    @CsvSource({"-1, PURCHASE_CONFIRMED", "0, PURCHASE_CONFIRMED", "1, DELIVERED"})
    @DisplayName("기한이 없는 기존 행(#722 전 배송 완료 · 정리)은 배송 완료 시각 기준 그대로다")
    void legacyRowWithoutDueKeepsDeliveryCutoff(long microsecondsFromCutoff, OrderStatus expected) {
        Instant now = Instant.parse("2026-11-20T00:00:00Z");
        Instant cutoff = now.minus(PERIOD);
        Order legacy = delivered(cutoff.plus(microsecondsFromCutoff, ChronoUnit.MICROS), null);

        assertThat(legacy.autoConfirmPurchase(now, cutoff).status()).isEqualTo(expected);
    }

    @Test
    @DisplayName("일부 환불 정리로 배송 완료에 돌아와도 기한을 정한다")
    void partialRefundSettlementSetsDue() {
        Order order = returnRequested(DELIVERED_AT);
        Instant refundedAt = DELIVERED_AT.plus(Duration.ofDays(12));
        Claim refunded = completedReturn(21, order, FIRST_ITEM, refundedAt);

        Order settled = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(refunded)), refundedAt, GRACE);

        assertThat(settled.status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(settled.autoConfirmDueAt()).isEqualTo(refundedAt.plus(Duration.ofDays(7)));
        assertThat(confirmAt(settled, refundedAt)).isSameAs(settled);
    }

    @Test
    @DisplayName("전량 반품 완료(RETURNED)는 기한과 무관하다 — 없던 기한을 만들지 않고 있던 기한도 그대로 둔다")
    void fullReturnLeavesDueUntouched() {
        Order order = returnRequested(DELIVERED_AT);
        Instant refundedAt = DELIVERED_AT.plus(Duration.ofDays(12));
        List<Claim> all = List.of(completedReturn(21, order, FIRST_ITEM, refundedAt), completedReturn(22, order, SECOND_ITEM, refundedAt));

        Order returned = order.settleReturn(ReturnRefundPolicy.outcome(order, all), refundedAt, GRACE);
        Instant earlierDue = DELIVERED_AT.plus(Duration.ofDays(9));
        Order withDue = withDue(order, earlierDue).settleReturn(ReturnRefundPolicy.outcome(order, all), refundedAt, GRACE);

        assertThat(returned.status()).isEqualTo(OrderStatus.RETURNED);
        assertThat(returned.autoConfirmDueAt()).isNull();
        assertThat(withDue.status()).isEqualTo(OrderStatus.RETURNED);
        assertThat(withDue.autoConfirmDueAt()).isEqualTo(earlierDue);
        assertThat(confirmAt(returned, refundedAt.plus(Duration.ofDays(60)))).isSameAs(returned);
    }

    @Test
    @DisplayName("고객 직접 구매 확정은 기한 전에도 된다 — 자동 확정만 미룬다")
    void customerConfirmationIgnoresDue() {
        Order order = returnRequested(DELIVERED_AT);
        Claim first = requestedClaim(11, order, FIRST_ITEM);
        Instant rejectedAt = DELIVERED_AT.plus(Duration.ofDays(10));
        Order settled = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(first), reject(first, rejectedAt)), rejectedAt, GRACE);

        Order confirmed = settled.changeStatus(OrderStatus.PURCHASE_CONFIRMED);

        assertThat(settled.autoConfirmDueAt()).isAfter(rejectedAt);
        assertThat(confirmed.status()).isEqualTo(OrderStatus.PURCHASE_CONFIRMED);
        assertThat(confirmed.autoConfirmDueAt()).isEqualTo(settled.autoConfirmDueAt());
    }

    @Test
    @DisplayName("배송 완료 시각이 없는 옛 행은 기한도 null 이고 자동 확정 대상이 아니다")
    void legacyRowWithoutDeliveredAtHasNoDue() {
        Order order = returnRequested(null);
        Claim first = requestedClaim(11, order, FIRST_ITEM);
        Instant rejectedAt = DELIVERED_AT.plus(Duration.ofDays(10));

        Order settled = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(first), reject(first, rejectedAt)), rejectedAt, GRACE);

        assertThat(settled.status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(settled.deliveredAt()).isNull();
        assertThat(settled.autoConfirmDueAt()).isNull();
        assertThat(confirmAt(settled, rejectedAt.plus(Duration.ofDays(60)))).isSameAs(settled);
    }

    @Test
    @DisplayName("다른 열린 반품이 남으면 주문은 반품 요청에 머물고 기한도 정하지 않는다 — 자동 확정 대상이 아니다")
    void anotherOpenReturnKeepsOrderOutOfAutoConfirmation() {
        Order order = returnRequested(DELIVERED_AT);
        Claim first = requestedClaim(11, order, FIRST_ITEM);
        Claim second = requestedClaim(12, order, SECOND_ITEM);
        Instant rejectedAt = DELIVERED_AT.plus(Duration.ofDays(10));
        Claim rejected = reject(first, rejectedAt);

        Order settled = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(first, second), rejected), rejectedAt, GRACE);

        assertThat(rejected.reservesReturnQuantity()).isFalse();
        assertThat(second.reservesReturnQuantity()).isTrue();
        assertThat(settled).isSameAs(order);
        assertThat(settled.autoConfirmDueAt()).isNull();
        assertThat(confirmAt(settled, rejectedAt.plus(Duration.ofDays(60)))).isSameAs(settled);
    }

    @Test
    @DisplayName("기한이 지나 확정 대상이어도 신규 반품 접수 전이는 그대로 되고, 먼저 일어난 전이가 다른 쪽을 막는다")
    void newReturnAndAutoConfirmationExcludeEachOtherAfterTheFirstTransition() {
        Order order = returnRequested(DELIVERED_AT);
        Claim first = requestedClaim(11, order, FIRST_ITEM);
        Instant rejectedAt = DELIVERED_AT.plus(Duration.ofDays(10));
        Order settled = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(first), reject(first, rejectedAt)), rejectedAt, GRACE);
        Instant afterDue = settled.autoConfirmDueAt();

        Order requestedAgain = settled.changeStatus(OrderStatus.RETURN_REQUESTED);
        Order confirmed = confirmAt(settled, afterDue);

        assertThat(requestedAgain.status()).isEqualTo(OrderStatus.RETURN_REQUESTED);
        assertThat(confirmAt(requestedAgain, afterDue)).isSameAs(requestedAgain);
        assertThat(confirmed.status()).isEqualTo(OrderStatus.PURCHASE_CONFIRMED);
        assertThatThrownBy(() -> confirmed.changeStatus(OrderStatus.RETURN_REQUESTED)).isInstanceOf(OrderStatusTransitionException.class);
    }

    @Test
    @DisplayName("자동 확정 기준 시각(cutoff)이 현재보다 뒤면 설정 · 호출 오류다")
    void cutoffAfterNowIsRejected() {
        Order order = delivered(DELIVERED_AT, null);

        assertThatThrownBy(() -> order.autoConfirmPurchase(DELIVERED_AT, DELIVERED_AT.plusNanos(1000))).isInstanceOf(IllegalArgumentException.class);
    }

    /** 배치와 같은 기준 — {@code cutoff = now − 기본 기간}. */
    private static Order confirmAt(Order order, Instant now) {
        return order.autoConfirmPurchase(now, now.minus(PERIOD));
    }

    private static OrderQuote quote() {
        return domesticQuote(quoteLine(1, 10_000, 1), quoteLine(2, 5_000, 1));
    }

    private static Order returnRequested(Instant deliveredAt) {
        Instant shippedAt = deliveredAt == null ? null : deliveredAt.minusSeconds(1);
        return new Order(1L, 7L, OrderStatus.RETURN_REQUESTED, quote(), List.of(FIRST_ITEM, SECOND_ITEM), address("KR"), 9L, Instant.EPOCH,
            shippedAt, deliveredAt, Instant.EPOCH, 3L);
    }

    private static Order delivered(Instant deliveredAt, Instant due) {
        return new Order(1L, 7L, OrderStatus.DELIVERED, quote(), List.of(FIRST_ITEM, SECOND_ITEM), address("KR"), 9L, Instant.EPOCH,
            deliveredAt.minusSeconds(1), deliveredAt, Instant.EPOCH, 3L, due);
    }

    private static Order withDue(Order order, Instant due) {
        return new Order(order.id(), order.memberId(), order.status(), order.quote(), order.itemIds(), order.shippingAddress(), order.stockReservationId(),
            order.paymentDueAt(), order.shippedAt(), order.deliveredAt(), order.createdAt(), order.version(), due);
    }

    private static Claim requestedClaim(long id, Order order, long itemId) {
        ClaimItem item = new ClaimItem(id + 100, itemId, 1, ClaimItem.Reason.DEFECTIVE);
        return new Claim(id, order.id(), new UUID(0, id), Claim.Type.RETURN, Claim.Status.REQUESTED, null, List.of(item), DELIVERED_AT.plusSeconds(1), 0L);
    }

    /** 환불 · 복원까지 끝난 반품(판매자 귀책, 항목 금액 그대로 환불). */
    private static Claim completedReturn(long id, Order order, long itemId, Instant at) {
        ClaimItem item = new ClaimItem(id + 100, itemId, 1, ClaimItem.Reason.DEFECTIVE);
        long amount = itemId == FIRST_ITEM ? 10_000 : 5_000;
        return new Claim(id, order.id(), new UUID(0, id), Claim.Type.RETURN, Claim.Status.COMPLETED, krw(amount), 77L, 0, null, null, null,
            new Claim.ReturnApproval(ReturnRefundPolicy.Fault.SELLER, true, krw(0), 23L, at), List.of(item), DELIVERED_AT.plusSeconds(1), 2L);
    }

    private static Claim reject(Claim claim, Instant at) {
        return claim.rejectReturn(new Claim.Decision("검수 결과에 따른 반품 거절", 23L, at, null));
    }
}
