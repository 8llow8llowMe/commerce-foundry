package com.commercefoundry.domainlayer.order.domain.model;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OrderReturnReapplyGraceTest {
    private static final Instant CUTOFF = Instant.parse("2026-11-10T00:00:00Z");
    private static final Instant REJECTED_AT = Instant.parse("2026-11-18T00:00:00Z");
    private static final long FIRST_ITEM = 101L;
    private static final long SECOND_ITEM = 102L;

    @ParameterizedTest
    @CsvSource({"-1, PURCHASE_CONFIRMED", "0, PURCHASE_CONFIRMED", "1, DELIVERED"})
    void lastRejectionKeepsOriginalDeliveryCutoff(long microsecondsFromCutoff, OrderStatus expected) {
        Order order = returnRequestedAt(CUTOFF.plus(microsecondsFromCutoff, ChronoUnit.MICROS));
        Claim first = requestedClaim(11, order, FIRST_ITEM);

        Order settled = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(first), reject(first)));

        assertThat(settled.status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(settled.deliveredAt()).isEqualTo(order.deliveredAt());
        assertThat(settled.autoConfirmPurchase(CUTOFF).status()).isEqualTo(expected);
    }

    @Test
    void anotherOpenReturnKeepsOrderOutOfAutoConfirmation() {
        Order order = returnRequestedAt(CUTOFF.minusSeconds(1));
        Claim first = requestedClaim(11, order, FIRST_ITEM);
        Claim second = requestedClaim(12, order, SECOND_ITEM);
        Claim rejected = reject(first);

        Order settled = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(first, second), rejected));

        assertThat(rejected.reservesReturnQuantity()).isFalse();
        assertThat(second.reservesReturnQuantity()).isTrue();
        assertThat(settled).isSameAs(order);
        assertThat(settled.autoConfirmPurchase(CUTOFF)).isSameAs(settled);
    }

    @Test
    void newReturnAndAutoConfirmationExcludeEachOtherAfterTheFirstTransition() {
        Order order = returnRequestedAt(CUTOFF.minusSeconds(1));
        Claim first = requestedClaim(11, order, FIRST_ITEM);
        Order settled = order.settleReturn(ReturnRefundPolicy.outcome(order, List.of(first), reject(first)));

        Order requestedAgain = settled.changeStatus(OrderStatus.RETURN_REQUESTED);
        Order confirmed = settled.autoConfirmPurchase(CUTOFF);

        assertThat(requestedAgain.status()).isEqualTo(OrderStatus.RETURN_REQUESTED);
        assertThat(requestedAgain.autoConfirmPurchase(CUTOFF)).isSameAs(requestedAgain);
        assertThat(confirmed.status()).isEqualTo(OrderStatus.PURCHASE_CONFIRMED);
        assertThatThrownBy(() -> confirmed.changeStatus(OrderStatus.RETURN_REQUESTED)).isInstanceOf(OrderStatusTransitionException.class);
    }

    private static Order returnRequestedAt(Instant deliveredAt) {
        OrderQuote quote = domesticQuote(quoteLine(1, 10_000, 1), quoteLine(2, 5_000, 1));
        return new Order(1L, 7L, OrderStatus.RETURN_REQUESTED, quote, List.of(FIRST_ITEM, SECOND_ITEM), address("KR"), 9L, Instant.EPOCH,
            deliveredAt.minusSeconds(1), deliveredAt, Instant.EPOCH, 3L);
    }

    private static Claim requestedClaim(long id, Order order, long itemId) {
        ClaimItem item = new ClaimItem(id + 100, itemId, 1, ClaimItem.Reason.DEFECTIVE);
        return new Claim(id, order.id(), new UUID(0, id), Claim.Type.RETURN, Claim.Status.REQUESTED, null, List.of(item),
            REJECTED_AT.minusSeconds(1), 0L);
    }

    private static Claim reject(Claim claim) {
        return claim.rejectReturn(new Claim.Decision("검수 결과에 따른 반품 거절", 23L, REJECTED_AT, null));
    }
}
