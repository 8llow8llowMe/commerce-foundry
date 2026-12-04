package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import com.commercefoundry.common.dto.item.MoneyItem;
import java.time.Instant;
import java.util.List;

/** 운영 서비스 전용 승인 주문 원자료. 회원, 주소, 결제키, 운영자 사유는 포함하지 않는다. */
public record OrderContributionSourceInternalResponse(List<OrderItem> orders, Cursor next) {

    public record Cursor(Instant approvedAt, String approvalId) {
    }

    public record OrderItem(String orderId, String paymentId, Instant approvedAt, String currency, MoneyItem itemsAmount, MoneyItem shippingFee,
                            MoneyItem totalAmount, List<Line> lines, List<Refund> refunds) {
    }

    public record Line(String lineId, String productId, String skuId, int quantity, MoneyItem unitPrice, MoneyItem lineAmount) {
    }

    public record Refund(String claimId, String kind, MoneyItem recordedRefund, MoneyItem returnDeduction, String restockState,
                         List<RefundLine> lines) {
    }

    /** restockedQuantity는 확인된 미복원 반품일 때 0, 취소나 실제 수량 미확보이면 null이다. */
    public record RefundLine(String lineId, int quantity, Integer restockedQuantity) {
    }
}
