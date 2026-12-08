package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.application.command.OrderContributionSourceQuery;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

public interface OrderContributionSourceQueryPort {

    List<Approval> findApprovals(OrderContributionSourceQuery query, int limit);

    List<DecisionRow> findDecisions(List<Long> paymentIds);

    List<OrderAmounts> findOrders(List<Long> orderIds);

    List<Line> findLines(List<Long> orderIds);

    List<Refund> findRecordedRefunds(List<Long> orderIds);

    List<RefundLine> findRecordedRefundLines(List<Long> orderIds);

    record Approval(long id, long orderId, Long paidOrderId, long paymentId, Instant approvedAt, long amount, CurrencyCode currency) {
    }

    record DecisionRow(long id, long orderId, long paymentId, Instant approvedAt, CurrencyCode currency, OrderPayment.Result result,
                       Long restorationClaimId, Instant restoredAt) {
    }

    record OrderAmounts(long orderId, long itemsAmount, CurrencyCode itemsCurrency, long shippingFeeAmount, CurrencyCode shippingFeeCurrency,
                        long totalAmount, CurrencyCode currency) {
    }

    record Line(long orderId, long lineId, long productId, Long skuId, int quantity, long unitAmount, CurrencyCode unitCurrency,
                long lineAmount, CurrencyCode lineCurrency) {
    }

    record Refund(long orderId, long claimId, Long paymentId, Claim.Type type, Long amount, CurrencyCode currency, Long deduction,
                  Boolean restockRequested) {
    }

    record RefundLine(long claimId, long lineId, int quantity) {
    }
}
