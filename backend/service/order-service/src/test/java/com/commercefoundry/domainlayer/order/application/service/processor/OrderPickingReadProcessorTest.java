package com.commercefoundry.domainlayer.order.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.OrderPickingInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderPickingReadPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderPickingQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderPickingQueryResult.Line;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 피킹 스냅숏의 취소 뒤 남은 수량 (#684 PR-3) — 줄마다 주문 수량 − 거절 밖 취소 수량, 0 인 줄은 빼고, 주문은 줄이 다 빠져도 빼지 않는다.
 * 취소 수량은 찾은 주문을 묶어 한 번만 읽는다(N+1 방지). 아이디 · 수량은 모두 가짜다.
 */
class OrderPickingReadProcessorTest {
    private final OrderPickingReadPort readPort = mock(OrderPickingReadPort.class);
    private final ClaimRepositoryPort claims = mock(ClaimRepositoryPort.class);
    private final OrderPickingReadProcessor processor = new OrderPickingReadProcessor(readPort, claims);

    private static OrderPickingQueryResult preparing(long orderId, Line... lines) {
        return new OrderPickingQueryResult(orderId, OrderStatus.PREPARING, "KR", List.of(lines));
    }

    @SuppressWarnings("unchecked")
    private Collection<Long> bulkQueriedOrderIds() {
        ArgumentCaptor<Collection<Long>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(claims, times(1)).sumCanceledQuantitiesByOrderIds(captor.capture());
        verify(claims, never()).sumCanceledQuantities(anyLong());
        return captor.getValue();
    }

    @Test
    @DisplayName("일부 취소된 줄은 남은 수량, 전량 취소된 줄은 빠지고, 취소 없는 주문은 그대로다 — 여러 주문의 취소 수량은 한 질의로 읽는다")
    void remainingQuantitiesAcrossOrdersInOneBulkRead() {
        when(readPort.findAll(List.of(1L, 2L, 3L))).thenReturn(List.of(
            preparing(1, new Line(11, 7001, 101, 3, false), new Line(12, 7002, 102, 1, false), new Line(13, 7003, 103, 2, false)),
            preparing(2, new Line(21, 7001, 101, 2, false))));
        when(claims.sumCanceledQuantitiesByOrderIds(anyCollection())).thenReturn(Map.of(1L, Map.of(11L, 1L, 12L, 1L)));

        OrderPickingInfo info = processor.findAll(List.of(1L, 2L, 3L));

        assertThat(info.orders()).extracting(OrderPickingInfo.Snapshot::orderId).as("없는 주문(3)은 order 응답에 없다 — 그대로").containsExactly(1L, 2L);
        assertThat(info.orders().getFirst().lines()).extracting(OrderPickingInfo.Line::skuId).as("전량 취소된 102 는 빠진다").containsExactly(101L, 103L);
        assertThat(info.orders().getFirst().lines()).extracting(OrderPickingInfo.Line::quantity).containsExactly(2L, 2L);
        assertThat(info.orders().getLast().lines()).extracting(OrderPickingInfo.Line::quantity).as("취소 없음").containsExactly(2L);
        assertThat(bulkQueriedOrderIds()).as("찾은 주문만 한 번에").containsExactlyInAnyOrder(1L, 2L);
    }

    /**
     * 출고 묶음과의 계약 (중추 조건 ④ · #742) — delivery 는 주문 단위로 판정한다: 요청했는데 응답에 없으면 "찾을 수 없는 주문", 같은 주문 스냅숏이 두 번 오면
     * 계약 위반(묶음 생성 실패), 대상 주문은 묶음 안에서 한 행({@code uk_picking_order_batch_id_order_id}). 줄을 빼는 보정이 이 규칙을 건드리지 않아야 한다 —
     * 줄이 다 빠진 주문도 스냅숏 하나로 남고(delivery 가 "상품이 없는 주문"으로 뺀다), 주문이 둘로 나뉘거나 사라지지 않는다.
     */
    @Test
    @DisplayName("줄을 빼도 주문마다 스냅숏 하나다 — 모든 줄이 취소된 주문은 빈 줄로 남고(대상 판정은 delivery), 주문 순서 · 상태 · 국가는 그대로다")
    void everyFoundOrderKeepsExactlyOneSnapshotEvenWhenAllLinesAreCanceled() {
        when(readPort.findAll(List.of(5L, 4L))).thenReturn(List.of(
            preparing(4, new Line(41, 7001, 101, 1, false), new Line(42, 7009, 109, 1, true)),
            preparing(5, new Line(51, 7001, 101, 2, false))));
        when(claims.sumCanceledQuantitiesByOrderIds(anyCollection())).thenReturn(Map.of(4L, Map.of(41L, 1L, 42L, 1L), 5L, Map.of(51L, 1L)));

        OrderPickingInfo info = processor.findAll(List.of(5L, 4L));

        assertThat(info.orders()).extracting(OrderPickingInfo.Snapshot::orderId).containsExactly(4L, 5L).doesNotHaveDuplicates();
        assertThat(info.orders().getFirst().lines()).as("제작 줄까지 전량 취소 — 빈 줄, delivery 가 상품 없는 주문으로 뺀다").isEmpty();
        assertThat(info.orders().getFirst().status()).isEqualTo(OrderStatus.PREPARING);
        assertThat(info.orders().getFirst().countryCode()).isEqualTo("KR");
        assertThat(info.orders().getLast().lines()).extracting(OrderPickingInfo.Line::quantity).containsExactly(1L);
        assertThat(bulkQueriedOrderIds()).containsExactlyInAnyOrder(4L, 5L);
    }

    @Test
    @DisplayName("제작 줄만 전량 취소되면 남은 줄은 일반 상품뿐이다 — 제작 여부는 남은 줄로만 보인다")
    void canceledCustomLineNoLongerShows() {
        when(readPort.findAll(List.of(6L))).thenReturn(List.of(preparing(6, new Line(61, 7001, 101, 1, false), new Line(62, 7009, 109, 1, true))));
        when(claims.sumCanceledQuantitiesByOrderIds(anyCollection())).thenReturn(Map.of(6L, Map.of(62L, 1L)));

        OrderPickingInfo info = processor.findAll(List.of(6L));

        assertThat(info.orders().getFirst().lines()).extracting(OrderPickingInfo.Line::customOrder).containsExactly(false);
    }

    @Test
    @DisplayName("취소 수량이 주문 수량을 넘는 데이터 이상이면 그 주문은 줄을 하나도 내지 않는다(잘못된 수량으로 꺼내지 않음) — 다른 주문은 그대로")
    void overCanceledLineWithholdsWholeOrder() {
        when(readPort.findAll(List.of(7L, 8L))).thenReturn(List.of(
            preparing(7, new Line(71, 7001, 101, 2, false), new Line(72, 7002, 102, 1, false)),
            preparing(8, new Line(81, 7001, 101, 1, false))));
        when(claims.sumCanceledQuantitiesByOrderIds(anyCollection())).thenReturn(Map.of(7L, Map.of(72L, 2L)));

        OrderPickingInfo info = processor.findAll(List.of(7L, 8L));

        assertThat(info.orders()).extracting(OrderPickingInfo.Snapshot::orderId).containsExactly(7L, 8L);
        assertThat(info.orders().getFirst().lines()).isEmpty();
        assertThat(info.orders().getLast().lines()).extracting(OrderPickingInfo.Line::quantity).containsExactly(1L);
    }

    @Test
    @DisplayName("요청 모양이 틀리면(0건 · 20건 초과 · 0 이하 · 중복) 400 이고 아무것도 읽지 않는다 — 20건이 IN 절 길이 상한이다")
    void invalidRequestReadsNothing() {
        List<Long> tooMany = LongStream.rangeClosed(1, OrderPickingReadProcessor.MAX_ORDERS + 1).boxed().toList();
        for (List<Long> invalid : List.of(List.<Long>of(), tooMany, List.of(0L), List.of(1L, 1L))) {
            assertThatThrownBy(() -> processor.findAll(invalid)).as(invalid.toString())
                .isInstanceOfSatisfying(OrderException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.INVALID_REQUEST));
        }
        verifyNoInteractions(readPort, claims);
    }

    @Test
    @DisplayName("찾은 주문이 없으면 빈 묶음으로 취소 수량을 묻는다(어댑터가 질의 없이 빈 맵) — 결과도 비어 있다")
    void noFoundOrderYieldsEmpty() {
        when(readPort.findAll(List.of(9L))).thenReturn(List.of());

        assertThat(processor.findAll(List.of(9L)).orders()).isEmpty();
        assertThat(bulkQueriedOrderIds()).isEmpty();
    }
}
