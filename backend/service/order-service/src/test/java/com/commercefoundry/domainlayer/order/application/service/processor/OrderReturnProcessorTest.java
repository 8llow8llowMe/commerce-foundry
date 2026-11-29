package com.commercefoundry.domainlayer.order.application.service.processor;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.commercefoundry.domainlayer.order.application.command.OrderReturnCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimItem;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 소유·멱등 재생이 상태·수량 검사보다 앞선다는 업무 순서를 검증한다. */
class OrderReturnProcessorTest {
    private final OrderRepositoryPort orders = mock(OrderRepositoryPort.class);
    private final ClaimRepositoryPort claims = mock(ClaimRepositoryPort.class);
    private final OrderReturnProcessor processor = new OrderReturnProcessor(orders, claims, new SnowflakeIdGenerator(4, 4));

    private Order order(OrderStatus status) {
        return new Order(1, 7, status, domesticQuote(quoteLine(101, 1000, 1)), List.of(11L), address("KR"), 99,
            Instant.parse("2026-11-03T00:00:00Z"), null, null, Instant.parse("2026-11-03T00:00:00Z"), 1L);
    }

    private OrderReturnCommand command(ClaimItem.Reason reason) {
        return new OrderReturnCommand(List.of(new OrderReturnCommand.Item(11, 1, reason)));
    }

    @Test
    void unknownOwnerNeverReadsClaims() {
        when(orders.findByIdAndMemberIdForUpdate(1, 8)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> processor.request(8, 1, UUID.randomUUID(), command(ClaimItem.Reason.DEFECTIVE)))
            .isInstanceOfSatisfying(OrderException.class, e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.NOT_FOUND_ORDER));
        verifyNoInteractions(claims);
    }

    @Test
    void replayIgnoresLaterOrderStateAndDoesNotCountOrWriteAnything() {
        UUID key = UUID.randomUUID();
        Claim saved = new Claim(2, 1, key, Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.DEFECTIVE)), Instant.parse("2026-11-03T00:00:00Z"), 0L);
        when(orders.findByIdAndMemberIdForUpdate(1, 7)).thenReturn(Optional.of(order(OrderStatus.RETURNED)));
        when(claims.findByOrderIdAndRequestKey(1, key)).thenReturn(Optional.of(saved));
        var result = processor.request(7, 1, key, command(ClaimItem.Reason.DEFECTIVE));
        assertThat(result.created()).isFalse();
        assertThat(result.claim()).isEqualTo(saved);
        verify(claims, never()).sumRequestedReturnQuantities(anyLong());
        verify(claims, never()).sumCanceledQuantities(anyLong());
        verify(claims, never()).insert(any());
        verify(orders, never()).saveStatusChange(any(), any());
    }

    /** 수량 2 짜리 항목(11)과 1 짜리 항목(12)의 배송 완료 주문. */
    private Order twoLineDelivered() {
        return new Order(1, 7, OrderStatus.DELIVERED, domesticQuote(quoteLine(101, 1000, 2), quoteLine(102, 500, 1)), List.of(11L, 12L), address("KR"), 99,
            Instant.parse("2026-11-03T00:00:00Z"), null, null, Instant.parse("2026-11-03T00:00:00Z"), 1L);
    }

    @Test
    @DisplayName("반품 접수 가능 수량 = 주문 − 취소 − 반품 (#684 PR-3) — 부분 취소 1 · 반품 0 인 수량 2 항목은 2 개 반품을 거절하고 1 개는 받는다")
    void returnableQuantityExcludesCanceledQuantity() {
        when(orders.findByIdAndMemberIdForUpdate(1, 7)).thenReturn(Optional.of(twoLineDelivered()));
        when(claims.sumCanceledQuantities(1)).thenReturn(Map.of(11L, 1L));
        when(claims.insert(any())).thenAnswer(invocation -> invocation.getArgument(0));

        assertThatThrownBy(() -> processor.request(7, 1, UUID.randomUUID(), new OrderReturnCommand(List.of(
            new OrderReturnCommand.Item(11, 2, ClaimItem.Reason.CHANGE_OF_MIND)))))
            .isInstanceOfSatisfying(OrderException.class, e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.RETURN_QUANTITY_EXCEEDED));
        verify(claims, never()).insert(any());

        var accepted = processor.request(7, 1, UUID.randomUUID(), new OrderReturnCommand(List.of(
            new OrderReturnCommand.Item(11, 1, ClaimItem.Reason.CHANGE_OF_MIND), new OrderReturnCommand.Item(12, 1, ClaimItem.Reason.DEFECTIVE))));
        assertThat(accepted.created()).isTrue();
        assertThat(accepted.claim().items()).extracting(ClaimItem::quantity).containsExactly(1, 1);
    }

    @Test
    @DisplayName("취소 · 반품 수량을 함께 센다 — 취소 1 + 반품 1 로 이미 다 잡힌 항목은 1 개도 더 받지 않는다")
    void canceledAndReturnedTogetherExhaustItem() {
        when(orders.findByIdAndMemberIdForUpdate(1, 7)).thenReturn(Optional.of(twoLineDelivered()));
        when(claims.sumCanceledQuantities(1)).thenReturn(Map.of(11L, 1L));
        when(claims.sumRequestedReturnQuantities(1)).thenReturn(Map.of(11L, 1L));

        assertThatThrownBy(() -> processor.request(7, 1, UUID.randomUUID(), command(ClaimItem.Reason.DEFECTIVE)))
            .isInstanceOfSatisfying(OrderException.class, e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.RETURN_QUANTITY_EXCEEDED));
        verify(claims, never()).insert(any());
        verify(orders, never()).saveStatusChange(any(), any());
    }

    @Test
    void changedReasonWithSameKeyFailsBeforeStatePolicy() {
        UUID key = UUID.randomUUID();
        Claim saved = new Claim(2, 1, key, Claim.Type.RETURN, Claim.Status.REQUESTED, null,
            List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.DEFECTIVE)), Instant.parse("2026-11-03T00:00:00Z"), 0L);
        when(orders.findByIdAndMemberIdForUpdate(1, 7)).thenReturn(Optional.of(order(OrderStatus.PURCHASE_CONFIRMED)));
        when(claims.findByOrderIdAndRequestKey(1, key)).thenReturn(Optional.of(saved));
        assertThatThrownBy(() -> processor.request(7, 1, key, command(ClaimItem.Reason.CHANGE_OF_MIND)))
            .isInstanceOfSatisfying(OrderException.class, e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.RETURN_KEY_REUSED));
        verify(claims, never()).sumRequestedReturnQuantities(anyLong());
    }

    /** 반품 API 에 결제 후 취소의 결정적 키를 넣어도(사유 · 수량이 같아 보여도) 취소 클레임을 반품으로 재생하지 않는다 (#16 PR-2). */
    @Test
    void cancellationClaimUnderSameKeyIsKeyReuse() {
        UUID key = Claim.cancellationRequestKey(1);
        Claim cancellation = new Claim(2, 1, key, Claim.Type.CANCELLATION, Claim.Status.REQUESTED, krw(4_000), 77L, 0,
            Instant.parse("2026-11-03T00:02:00Z"), null, List.of(new ClaimItem(3, 11, 1, ClaimItem.Reason.CHANGE_OF_MIND)),
            Instant.parse("2026-11-03T00:00:00Z"), 0L);
        when(orders.findByIdAndMemberIdForUpdate(1, 7)).thenReturn(Optional.of(order(OrderStatus.DELIVERED)));
        when(claims.findByOrderIdAndRequestKey(1, key)).thenReturn(Optional.of(cancellation));

        assertThatThrownBy(() -> processor.request(7, 1, key, command(ClaimItem.Reason.CHANGE_OF_MIND)))
            .isInstanceOfSatisfying(OrderException.class, e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.RETURN_KEY_REUSED));
        verify(claims, never()).insert(any());
        verify(orders, never()).saveStatusChange(any(), any());
    }
}
