package com.commercefoundry.domainlayer.order.adapter.in.internal.presenter;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionObservationInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionObservationInternalResponse.Decision;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionObservationInternalResponse.Reference;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionSourceInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionSourceInternalResponse.Cursor;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionSourceInternalResponse.Line;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionSourceInternalResponse.OrderItem;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionSourceInternalResponse.Refund;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionSourceInternalResponse.RefundLine;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionObservation;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.OrderRow;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.RecordedRefund;
import com.commercefoundry.shared.commerce.Money;
import org.springframework.stereotype.Component;

@Component
public class OrderContributionSourceInternalPresenter {

    public OrderContributionSourceInternalResponse toResponse(OrderContributionSourceInfo info) {
        var next = info.next();
        return new OrderContributionSourceInternalResponse(info.orders().stream().map(this::toOrder).toList(),
            next == null ? null : new Cursor(next.approvedAt(), Long.toString(next.approvalId())));
    }

    public OrderContributionObservationInternalResponse toResponse(OrderContributionObservation observation) {
        String currency = observation.currency() == null ? null : observation.currency().name();
        return new OrderContributionObservationInternalResponse(observation.from(), observation.to(), currency, observation.readStartedAt(),
            observation.paidOrders().stream().map(this::toOrder).toList(), observation.expectedDecisions().stream().map(this::toDecision).toList());
    }

    private Decision toDecision(OrderContributionObservation.Decision decision) {
        var expected = decision.reference();
        var reference = new Reference(Long.toString(expected.orderId()), Long.toString(expected.paymentId()), expected.approvedAt(),
            expected.currency().name());
        var rowId = decision.orderPaymentId();
        var result = decision.recordedResult();
        return new Decision(reference, decision.status().name(), rowId == null ? null : Long.toString(rowId), result == null ? null : result.name(),
            decision.reservationRestorationClaimRecorded(), decision.reservationRestoredAt());
    }

    private OrderItem toOrder(OrderRow row) {
        var lines = row.lines().stream().map(line -> new Line(Long.toString(line.lineId()), Long.toString(line.productId()),
            line.skuId() == null ? null : Long.toString(line.skuId()), line.quantity(), money(line.unitPrice()), money(line.lineAmount()))).toList();
        return new OrderItem(Long.toString(row.orderId()), Long.toString(row.paymentId()), row.approvedAt(), row.totalAmount().currency().name(),
            money(row.itemsAmount()), money(row.shippingFee()), money(row.totalAmount()), lines, row.refunds().stream().map(this::toRefund).toList());
    }

    private Refund toRefund(RecordedRefund refund) {
        var lines = refund.lines().stream().map(line -> new RefundLine(Long.toString(line.lineId()), line.quantity(), line.restockedQuantity())).toList();
        return new Refund(Long.toString(refund.claimId()), refund.kind().name(), money(refund.recordedRefund()), money(refund.returnDeduction()),
            refund.restockState().name(), lines);
    }

    private static MoneyItem money(Money value) {
        return value == null ? null : MoneyItem.of(value.amount(), value.currency().name());
    }
}
