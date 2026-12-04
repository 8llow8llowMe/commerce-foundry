package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.util.List;

public record OrderContributionSourceInfo(List<OrderRow> orders, Cursor next) {

    public record OrderRow(long orderId, long paymentId, Instant approvedAt, Money itemsAmount, Money shippingFee, Money totalAmount,
                           List<OrderLine> lines, List<RecordedRefund> refunds) {
    }

    public record OrderLine(long lineId, long productId, Long skuId, int quantity, Money unitPrice, Money lineAmount) {
    }

    public record RecordedRefund(long claimId, Claim.Type kind, Money recordedRefund, Money returnDeduction, RestockState restockState,
                                 List<RefundItem> lines) {
    }

    public record RefundItem(long lineId, int quantity, Integer restockedQuantity) {
    }

    public record Cursor(Instant approvedAt, long approvalId) {
    }

    public enum RestockState {
        NOT_APPLICABLE, NOT_REQUESTED, UNKNOWN
    }
}
