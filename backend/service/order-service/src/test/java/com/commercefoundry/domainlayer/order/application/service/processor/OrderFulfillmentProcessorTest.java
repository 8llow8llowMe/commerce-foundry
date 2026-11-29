package com.commercefoundry.domainlayer.order.application.service.processor;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderFulfillmentInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 출고 반영의 출고 보류 (#695 PR-1) — 실제로 상품 준비중 → 배송 중을 바꿀 때만 보류 취소를 묻고, 보류면 409 ORDER_020(환불 확인 필요)이다. */
class OrderFulfillmentProcessorTest {

    private static final Instant NOW = Instant.parse("2026-11-30T00:00:00Z");
    private static final long ORDER_ID = 1L;

    private final OrderRepositoryPort orders = mock(OrderRepositoryPort.class);
    private final ClaimRepositoryPort claims = mock(ClaimRepositoryPort.class);
    private final OrderFulfillmentProcessor processor =
        new OrderFulfillmentProcessor(orders, claims, new SnowflakeIdGenerator(1, 3), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("상품 준비중이어도 출고를 막는 취소가 있으면 409 ORDER_020 이고 메시지의 상태 이름은 '환불 확인 필요'다 — 아무것도 쓰지 않는다")
    void holdRejectsShipment() {
        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(order(OrderStatus.PREPARING, null)));
        when(claims.existsFulfillmentHoldingCancellation(ORDER_ID)).thenReturn(true);

        assertThatThrownBy(() -> processor.ship(ORDER_ID, NOW.minusSeconds(60)))
            .isInstanceOfSatisfying(OrderException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID);
                assertThat(exception.getMessage()).isEqualTo("현재 주문 상태(환불 확인 필요)에서는 할 수 없는 요청입니다.");
            });
        verify(orders, never()).saveStatusChange(any(), any());
    }

    @Test
    @DisplayName("보류 상태 이름은 delivery 의 원인 추출 정규식([가-힣 ]{1,20})에 맞아야 한다 — 어긋나면 운영자 문구에서 '환불 확인 필요' 가 빠진다")
    void holdStatusNameMatchesDeliveryTranslationContract() {
        assertThat(OrderFulfillmentProcessor.FULFILLMENT_HOLD_STATUS_NAME).matches("^[가-힣 ]{1,20}$");
    }

    @Test
    @DisplayName("보류 판정이 시각 범위보다 먼저다 — 범위 밖 시각이어도 보류면 409 다(같은 송장을 시각만 고쳐 다시 보내도 출고되지 않는다)")
    void holdIsCheckedBeforeTimeWindow() {
        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(order(OrderStatus.PREPARING, null)));
        when(claims.existsFulfillmentHoldingCancellation(ORDER_ID)).thenReturn(true);

        assertThatThrownBy(() -> processor.ship(ORDER_ID, NOW.plusSeconds(3_600)))
            .isInstanceOfSatisfying(OrderException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID));
    }

    @Test
    @DisplayName("이미 출고된 주문의 재요청은 클레임을 묻지 않고 200(바꾸지 않음)이다 — 멱등 재시도가 그 뒤의 클레임 때문에 깨지지 않는다")
    void idempotentRetryDoesNotAskClaims() {
        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(order(OrderStatus.SHIPPING, NOW.minusSeconds(600))));

        OrderFulfillmentInfo info = processor.ship(ORDER_ID, NOW.minusSeconds(600));

        assertThat(info.changed()).isFalse();
        assertThat(info.status()).isEqualTo(OrderStatus.SHIPPING);
        verifyNoInteractions(claims);
        verify(orders, never()).saveStatusChange(any(), any());
    }

    @Test
    @DisplayName("보류가 아니면 상품 준비중 → 배송 중으로 바꾸고 저장한다")
    void shipsWhenNotHeld() {
        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(order(OrderStatus.PREPARING, null)));
        when(claims.existsFulfillmentHoldingCancellation(ORDER_ID)).thenReturn(false);

        OrderFulfillmentInfo info = processor.ship(ORDER_ID, NOW.minusSeconds(60));

        assertThat(info.changed()).isTrue();
        assertThat(info.status()).isEqualTo(OrderStatus.SHIPPING);
        verify(orders).saveStatusChange(any(), any());
    }

    @Test
    @DisplayName("바꿀 수 없는 상태(결제 완료)는 보류를 묻기 전에 그 상태 이름으로 409 다 — 배송 완료 반영은 보류를 보지 않는다")
    void statusRejectionComesFirstAndDeliveryIgnoresHold() {
        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(order(OrderStatus.PAID, null)));

        assertThatThrownBy(() -> processor.ship(ORDER_ID, NOW))
            .isInstanceOfSatisfying(OrderException.class, exception -> assertThat(exception.getMessage()).contains(OrderStatus.PAID.getDisplayName()));
        verifyNoInteractions(claims);

        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(order(OrderStatus.SHIPPING, NOW.minusSeconds(600))));
        assertThat(processor.completeDelivery(ORDER_ID, NOW.minusSeconds(60)).status()).isEqualTo(OrderStatus.DELIVERED);
        verifyNoInteractions(claims);
    }

    private static Order order(OrderStatus status, Instant shippedAt) {
        AtomicLong ids = new AtomicLong(10);
        Order placed = Order.place(ORDER_ID, 7L, domesticQuote(quoteLine(9001, 10_000, 1)), ids::incrementAndGet, address("KR"), 99L, NOW.plusSeconds(1_800));
        return new Order(placed.id(), placed.memberId(), status, placed.quote(), placed.itemIds(), placed.shippingAddress(), placed.stockReservationId(),
            placed.paymentDueAt(), shippedAt, null, NOW.minusSeconds(86_400), 2L);
    }
}
