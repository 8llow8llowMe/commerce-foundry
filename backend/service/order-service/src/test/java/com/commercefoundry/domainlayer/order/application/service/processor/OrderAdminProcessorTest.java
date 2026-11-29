package com.commercefoundry.domainlayer.order.application.service.processor;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.HS_CODE;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.WEIGHT_GRAMS;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.krw;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.application.command.OrderStatusChangeCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderCustomOptions;
import com.commercefoundry.domainlayer.order.domain.model.OrderQuoteLine;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 어드민 상태 변경의 출고 보류 (#695 PR-1) — 목표가 제작 중 · 상품 준비중이면 출고를 막는 취소가 없어야 한다(409 ORDER_020, 환불 확인 필요).
 * 배송 중 → 배송 완료는 막지 않는다. 단건 PATCH · 일괄 변경이 같은 {@code changeStatus} 를 주문마다 부른다({@code OrderAdminFacade}).
 */
class OrderAdminProcessorTest {

    private static final Instant NOW = Instant.parse("2026-11-30T00:00:00Z");
    private static final long ORDER_ID = 1L;
    private static final long ADMIN_ID = 77L;

    private final OrderRepositoryPort orders = mock(OrderRepositoryPort.class);
    private final ClaimRepositoryPort claims = mock(ClaimRepositoryPort.class);
    private final OrderAdminProcessor processor = new OrderAdminProcessor(orders, claims, new SnowflakeIdGenerator(1, 3), Clock.fixed(NOW, ZoneOffset.UTC));

    @ParameterizedTest
    @CsvSource({"PAID, MAKING", "PAID, PREPARING", "MAKING, PREPARING"})
    @DisplayName("출고 보류 취소가 있으면 제작 중 · 상품 준비중으로 바꾸지 않는다 — 409 ORDER_020(환불 확인 필요)이고 아무것도 쓰지 않는다")
    void holdRejectsProgressTargets(OrderStatus from, OrderStatus target) {
        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(customOrder(from)));
        when(claims.existsFulfillmentHoldingCancellation(ORDER_ID)).thenReturn(true);

        assertThatThrownBy(() -> processor.changeStatus(ORDER_ID, new OrderStatusChangeCommand(target, null), ADMIN_ID))
            .isInstanceOfSatisfying(OrderException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_STATUS_TRANSITION_INVALID);
                assertThat(exception.getMessage()).isEqualTo("현재 주문 상태(환불 확인 필요)에서는 할 수 없는 요청입니다.");
            });
        verify(orders, never()).saveStatusChange(any(), any());
    }

    @ParameterizedTest
    @CsvSource({"PAID, MAKING", "PAID, PREPARING", "MAKING, PREPARING"})
    @DisplayName("보류가 아니면 제작 중 · 상품 준비중으로 바꾼다")
    void progressesWhenNotHeld(OrderStatus from, OrderStatus target) {
        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(customOrder(from)));
        when(claims.existsFulfillmentHoldingCancellation(ORDER_ID)).thenReturn(false);

        assertThat(processor.changeStatus(ORDER_ID, new OrderStatusChangeCommand(target, null), ADMIN_ID)).isTrue();
        verify(orders).saveStatusChange(any(), any());
    }

    @Test
    @DisplayName("배송 중 → 배송 완료는 보류를 묻지 않고 바꾼다 — 이미 나간 물건이다")
    void deliveredIsNotHeld() {
        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(customOrder(OrderStatus.SHIPPING)));

        assertThat(processor.changeStatus(ORDER_ID, new OrderStatusChangeCommand(OrderStatus.DELIVERED, "택배사 조회로 수령 확인"), ADMIN_ID)).isTrue();
        verifyNoInteractions(claims);
        verify(orders).saveStatusChange(any(), any());
    }

    @Test
    @DisplayName("이미 목표 상태면 보류를 묻지 않고 false(그대로 둔 것)다 — 일괄 재실행이 안전하다")
    void alreadyTargetDoesNotAskClaims() {
        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(customOrder(OrderStatus.PREPARING)));

        assertThat(processor.changeStatus(ORDER_ID, new OrderStatusChangeCommand(OrderStatus.PREPARING, null), ADMIN_ID)).isFalse();
        verifyNoInteractions(claims);
    }

    @Test
    @DisplayName("다른 흐름의 전이 · 맞춤 제작 판정이 보류보다 먼저다 — 지금 상태로 결정되는 거부는 클레임을 읽지 않는다")
    void policyRejectionsComeFirst() {
        when(orders.findById(ORDER_ID)).thenReturn(Optional.of(customOrder(OrderStatus.CANCEL_REQUESTED)));

        assertThatThrownBy(() -> processor.changeStatus(ORDER_ID, new OrderStatusChangeCommand(OrderStatus.PREPARING, null), ADMIN_ID))
            .isInstanceOfSatisfying(OrderException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.ADMIN_STATUS_CHANGE_NOT_ALLOWED));
        verifyNoInteractions(claims);
    }

    /** 맞춤 제작 항목이 있는 주문 — 결제 완료 → 제작 중도 어드민 정책이 받는다. */
    private static Order customOrder(OrderStatus status) {
        AtomicLong ids = new AtomicLong(10);
        OrderQuoteLine line = OrderQuoteLine.of(101, 7101, "맞춤 두루마기", "M", krw(90_000), 1, OrderCustomOptions.empty(), true, WEIGHT_GRAMS, HS_CODE);
        Order placed = Order.place(ORDER_ID, 7L, domesticQuote(line), ids::incrementAndGet, address("KR"), 99L, NOW.plusSeconds(1_800));
        Instant shippedAt = status == OrderStatus.SHIPPING ? NOW.minusSeconds(86_400) : null;
        return new Order(placed.id(), placed.memberId(), status, placed.quote(), placed.itemIds(), placed.shippingAddress(), placed.stockReservationId(),
            placed.paymentDueAt(), shippedAt, null, NOW.minusSeconds(172_800), 2L);
    }
}
