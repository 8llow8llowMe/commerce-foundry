package com.commercefoundry.domainlayer.order.adapter.in.web.presenter;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.item.OrderClaimItem;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.item.OrderSummaryItem;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderDetailResponse;
import com.commercefoundry.domainlayer.order.application.info.OrderCustomerDetailInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderMemberSummaryInfo;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.persistence.dto.SliceResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Component;

/**
 * 고객 주문 내역 · 상세 (#16). 항목 · 금액 · 배송비 · 배송지 모양은 주문 생성 응답과 같다 — {@link OrderQuoteWebPresenter} · {@link OrderWebPresenter} 의 변환을 쓴다.
 * {@code cancelable} · {@code partialCancelable} · 항목별 취소 수량은 application 이 판정한 값을 옮기기만 한다(#16 PR-2 — 결제 후 취소 게이트 · 제작 중 설정 ·
 * 거절된 결제 후 취소(#17 A4) · 부분 취소 플래그(#684)가 섞인 정책이다).
 */
@Component
@RequiredArgsConstructor
public class OrderHistoryWebPresenter {

    private final OrderQuoteWebPresenter orderQuoteWebPresenter;

    public SliceResponse<OrderSummaryItem> toSliceResponse(Slice<OrderMemberSummaryInfo> slice) {
        return SliceResponse.of(slice).map(OrderHistoryWebPresenter::toSummaryItem);
    }

    /** 주문 상세 — 판정 칸({@code cancelable} · {@code partialCancelable}) · 항목별 취소 수량은 Processor 가 낸 값을 옮기기만 한다(#684 PR-4b). */
    public OrderDetailResponse toDetailResponse(OrderCustomerDetailInfo detail) {
        Order order = detail.order();
        return OrderDetailResponse.builder()
            .orderId(String.valueOf(order.id()))
            .status(order.status().toMetadata())
            .cancelable(detail.cancelable())
            .partialCancelable(detail.partialCancelable())
            .paymentDueAt(order.paymentDueAt())
            .currency(order.quote().currency().name())
            .items(orderQuoteWebPresenter.toLineItems(order.quote().lines(), order.itemIds(), detail.canceledQuantities()))
            .amounts(orderQuoteWebPresenter.toAmountsItem(order.quote()))
            .shipping(orderQuoteWebPresenter.toShippingFeeItem(order.quote().shippingFeeQuote()))
            .shippingAddress(OrderWebPresenter.toShippingAddressItem(order.shippingAddress()))
            .createdAt(order.createdAt())
            .build();
    }

    /** 내 주문의 클레임 (#609) — 식별자는 문자열, 유형 · 상태 · 사유는 metadata, 환불 예정액 null 은 미산정이다. 결제 아이디 · 실패 코드 · 멱등 키는 내지 않는다. */
    public List<OrderClaimItem> toClaimItems(List<Claim> claims) {
        return claims.stream().map(claim -> new OrderClaimItem(String.valueOf(claim.id()), claim.type().toMetadata(), claim.status().toMetadata(),
            OrderQuoteWebPresenter.toMoneyItem(claim.expectedRefund()), claim.requestedAt(), claim.items().stream()
                .map(item -> new OrderClaimItem.Line(String.valueOf(item.orderItemId()), item.quantity(), item.reason().toMetadata())).toList())).toList();
    }

    private static OrderSummaryItem toSummaryItem(OrderMemberSummaryInfo summary) {
        return OrderSummaryItem.builder()
            .orderId(String.valueOf(summary.orderId()))
            .status(summary.status().toMetadata())
            .orderName(orderName(summary.firstProductName(), summary.itemCount()))
            .itemCount(summary.itemCount())
            .totalAmount(MoneyItem.of(summary.totalAmount(), summary.currency().name()))
            .cancelable(summary.cancelable())
            .paymentDueAt(summary.paymentDueAt())
            .createdAt(summary.createdAt())
            .build();
    }

    /** "첫 상품명" 또는 "첫 상품명 외 N건". */
    static String orderName(String firstProductName, int itemCount) {
        if (firstProductName == null) {
            return null;
        }
        return itemCount > 1 ? firstProductName + " 외 " + (itemCount - 1) + "건" : firstProductName;
    }
}
