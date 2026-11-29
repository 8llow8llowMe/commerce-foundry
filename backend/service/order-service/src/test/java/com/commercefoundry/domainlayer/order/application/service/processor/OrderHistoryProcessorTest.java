package com.commercefoundry.domainlayer.order.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.application.info.OrderCustomerDetailInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderMemberSummaryInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderEventPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderMemberSummaryQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.global.properties.OrderCancellationProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.SliceImpl;

/**
 * 고객 응답의 {@code cancelable} (#17 A4 PR-3) — 상태 판정 AND 거절된 전체 취소 없음. 상태 판정이 false 거나 결제 대기면 클레임을 읽지 않고,
 * 목록은 상태 판정이 true 인 결제 후 주문만 한 번에 묻는다. 상세의 {@code partialCancelable} · 항목별 취소 수량(#684 PR-4b)도 여기서 본다. 테스트 값은 모두 가짜다.
 */
class OrderHistoryProcessorTest {
    private static final long MEMBER = 7L;
    private static final Instant NOW = Instant.parse("2026-11-28T00:00:00Z");

    private final OrderRepositoryPort orders = mock(OrderRepositoryPort.class);
    private final ClaimRepositoryPort claims = mock(ClaimRepositoryPort.class);
    private final OrderCancellationProperties properties = mock(OrderCancellationProperties.class);
    private final OrderHistoryProcessor processor = new OrderHistoryProcessor(orders, mock(OrderEventPort.class), mock(SnowflakeIdGenerator.class), properties,
        claims);

    /** 결제 후 취소 열림 여부 · 제작 중 허용 여부를 정한다. */
    private void gate(boolean paidCancellationOpen, boolean allowWhileMaking) {
        when(properties.paidCancellationOpen()).thenReturn(paidCancellationOpen);
        when(properties.allowWhileMaking()).thenReturn(allowWhileMaking);
    }

    private static Order order(long id, OrderStatus status) {
        Order order = mock(Order.class);
        when(order.id()).thenReturn(id);
        when(order.status()).thenReturn(status);
        return order;
    }

    private static OrderMemberSummaryQueryResult row(long orderId, OrderStatus status) {
        return new OrderMemberSummaryQueryResult(orderId, status, 28_000, CurrencyCode.KRW, "상품" + orderId, 2, NOW, NOW.plusSeconds(600));
    }

    private void givenRows(OrderMemberSummaryQueryResult... rows) {
        when(orders.findMemberSummarySlice(MEMBER, 0, 20)).thenReturn(new SliceImpl<>(Arrays.asList(rows), PageRequest.of(0, 20), false));
    }

    private Map<Long, Boolean> cancelableByOrderId() {
        return processor.findSlice(MEMBER, 0, 20).getContent().stream()
            .collect(Collectors.toMap(OrderMemberSummaryInfo::orderId, OrderMemberSummaryInfo::cancelable));
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"PENDING_PAYMENT", "PAID", "PREPARING", "MAKING"}, mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("상세 — 상태 판정이 false 인 주문(배송 중 이후 · 취소 요청 · 취소 완료 · 만료 등)은 클레임을 읽지 않고 false 다")
    void detailSkipsClaimLookupWhenStatusIsNotCancelable(OrderStatus status) {
        gate(true, true);

        assertThat(processor.cancelable(order(1L, status))).isFalse();

        verifyNoInteractions(claims);
    }

    @Test
    @DisplayName("상세 — 결제 후 취소가 닫혔거나 제작 중 취소를 막은 결제 후 주문은 클레임을 읽지 않고 false, 결제 대기는 클레임을 읽지 않고 true 다")
    void detailSkipsClaimLookupForGateAndPendingPayment() {
        gate(false, true);
        assertThat(processor.cancelable(order(1L, OrderStatus.PAID))).isFalse();
        assertThat(processor.cancelable(order(2L, OrderStatus.PREPARING))).isFalse();
        assertThat(processor.cancelable(order(3L, OrderStatus.PENDING_PAYMENT))).isTrue();

        gate(true, false);
        assertThat(processor.cancelable(order(4L, OrderStatus.MAKING))).isFalse();
        assertThat(processor.cancelable(order(5L, OrderStatus.PENDING_PAYMENT))).isTrue();

        verifyNoInteractions(claims);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"PAID", "PREPARING", "MAKING"})
    @DisplayName("상세 — 고객 전체 취소를 막는 클레임이 있으면 false 다(재취소 ORDER_055 와 같은 판정). 내역과 같은 묶음 질의를 그 주문 하나로 한 번만 부른다")
    void detailIsFalseWithRejectedFullCancellation(OrderStatus status) {
        gate(true, true);
        when(claims.findOrderIdsBlockingCustomerCancellation(Set.of(1L))).thenReturn(Set.of(1L));

        assertThat(processor.cancelable(order(1L, status))).isFalse();

        verify(claims, times(1)).findOrderIdsBlockingCustomerCancellation(Set.of(1L));
        verifyNoMoreInteractions(claims);
    }

    @Test
    @DisplayName("상세 — 고객 전체 취소를 막는 클레임이 없으면 true 다(어떤 클레임이 막는지는 영속성 계약 시험이 고정한다)")
    void detailIsTrueWithoutRejectedFullCancellation() {
        gate(true, true);
        when(claims.findOrderIdsBlockingCustomerCancellation(any())).thenReturn(Set.of());

        assertThat(processor.cancelable(order(1L, OrderStatus.PAID))).isTrue();
    }

    /** 부분 취소 플래그(#684)까지 정한다 — {@code partialCancellationOpen} 은 플래그 AND 결제 후 취소 게이트다. */
    private void gate(boolean paidCancellationOpen, boolean allowWhileMaking, boolean partialEnabled) {
        gate(paidCancellationOpen, allowWhileMaking);
        when(properties.partialCancellationOpen()).thenReturn(partialEnabled && paidCancellationOpen);
    }

    @Test
    @DisplayName("상세 (#684 PR-4b) — 결제 완료 · 부분 취소 열림 · 거절된 취소 없음이면 partialCancelable true, 항목별 취소 수량은 수량 합 질의를 int 로 옮긴다. "
        + "거절 확인은 한 번만 묻는다")
    void detailHasPartialCancelableAndCanceledQuantities() {
        gate(true, false, true);
        when(claims.findOrderIdsBlockingCustomerCancellation(Set.of(1L))).thenReturn(Set.of());
        when(claims.sumCanceledQuantities(1L)).thenReturn(Map.of(101L, 1L));

        OrderCustomerDetailInfo detail = processor.detail(order(1L, OrderStatus.PAID));

        assertThat(detail.cancelable()).isTrue();
        assertThat(detail.partialCancelable()).isTrue();
        assertThat(detail.canceledQuantities()).isEqualTo(Map.of(101L, 1));
        verify(claims, times(1)).findOrderIdsBlockingCustomerCancellation(Set.of(1L));
    }

    @Test
    @DisplayName("상세 (#684 PR-4b) — 거절된 전체 취소가 있으면 cancelable · partialCancelable 모두 false(접수 409 ORDER_055 와 같은 판정)")
    void detailRejectedCancellationBlocksBoth() {
        gate(true, false, true);
        when(claims.findOrderIdsBlockingCustomerCancellation(Set.of(1L))).thenReturn(Set.of(1L));

        OrderCustomerDetailInfo detail = processor.detail(order(1L, OrderStatus.PAID));

        assertThat(detail.cancelable()).isFalse();
        assertThat(detail.partialCancelable()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = "PAID", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("상세 (#684 PR-4b) — 결제 완료가 아니면(상품 준비중 · 제작 중 · 취소 요청 등) partialCancelable false 다 — 전체 취소만 된다")
    void detailPartialCancelableOnlyWhenPaid(OrderStatus status) {
        gate(true, true, true);
        when(claims.findOrderIdsBlockingCustomerCancellation(any())).thenReturn(Set.of());

        assertThat(processor.detail(order(1L, status)).partialCancelable()).isFalse();
    }

    @Test
    @DisplayName("상세 (#684 PR-4b) — 부분 취소 플래그가 꺼져 있으면 결제 완료라도 partialCancelable false 이고 cancelable 은 그대로다")
    void detailPartialCancelableFollowsFlag() {
        gate(true, false, false);
        when(claims.findOrderIdsBlockingCustomerCancellation(Set.of(1L))).thenReturn(Set.of());

        OrderCustomerDetailInfo detail = processor.detail(order(1L, OrderStatus.PAID));

        assertThat(detail.cancelable()).isTrue();
        assertThat(detail.partialCancelable()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"PENDING_PAYMENT", "EXPIRED"})
    @DisplayName("상세 (#684 PR-4b) — 결제 대기 · 만료는 결제 후 취소가 없어 취소 수량 · 거절을 묻지 않는다(취소 수량은 빈 맵 — 응답 0)")
    void detailSkipsClaimQueriesBeforePayment(OrderStatus status) {
        gate(true, true, true);

        OrderCustomerDetailInfo detail = processor.detail(order(1L, status));

        assertThat(detail.canceledQuantities()).isEmpty();
        assertThat(detail.partialCancelable()).isFalse();
        verifyNoInteractions(claims);
    }

    @Test
    @DisplayName("목록 — 거절된 취소는 상태 판정이 true 인 결제 후 주문 아이디만 모아 한 번에 묻고, 거절된 주문만 false 다")
    void listAsksOnceForCancelablePaidOrdersAndFlagsOnlyRejected() {
        gate(true, false);
        givenRows(row(1L, OrderStatus.PAID), row(2L, OrderStatus.PREPARING), row(3L, OrderStatus.PENDING_PAYMENT), row(4L, OrderStatus.SHIPPING),
            row(5L, OrderStatus.MAKING), row(6L, OrderStatus.CANCELED));
        when(claims.findOrderIdsBlockingCustomerCancellation(any())).thenReturn(Set.of(1L));

        Map<Long, Boolean> cancelable = cancelableByOrderId();

        assertThat(cancelable).isEqualTo(Map.of(1L, false, 2L, true, 3L, true, 4L, false, 5L, false, 6L, false));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<Long>> asked = ArgumentCaptor.forClass(Collection.class);
        verify(claims, times(1)).findOrderIdsBlockingCustomerCancellation(asked.capture());
        assertThat(asked.getValue()).as("결제 대기 · 배송 중 · 제작 중(허용 안 함) · 취소 완료는 묻지 않는다").containsExactlyInAnyOrder(1L, 2L);
        verifyNoMoreInteractions(claims);
        verify(orders, times(1)).findMemberSummarySlice(MEMBER, 0, 20);
    }

    @Test
    @DisplayName("목록 — 상태 판정이 true 인 결제 후 주문이 없으면 클레임을 묻지 않는다")
    void listSkipsClaimLookupWithoutCandidates() {
        gate(false, true);
        givenRows(row(1L, OrderStatus.PAID), row(2L, OrderStatus.PENDING_PAYMENT), row(3L, OrderStatus.DELIVERED));

        assertThat(cancelableByOrderId()).isEqualTo(Map.of(1L, false, 2L, true, 3L, false));

        verifyNoInteractions(claims);
    }

    @Test
    @DisplayName("목록 — 빈 쪽은 클레임을 묻지 않는다")
    void emptySliceSkipsClaimLookup() {
        gate(true, true);
        when(orders.findMemberSummarySlice(anyLong(), anyInt(), anyInt())).thenReturn(new SliceImpl<>(List.of(), PageRequest.of(0, 20), false));

        assertThat(processor.findSlice(MEMBER, 0, 20).getContent()).isEmpty();

        verifyNoInteractions(claims);
    }
}
