package com.commercefoundry.domainlayer.salesreport.adapter.out.client;

import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.OrderSalesSummaryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.PaymentApprovalSummaryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.ProductCategoryClient;
import com.commercefoundry.domainlayer.salesreport.adapter.out.client.support.SalesReportSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportSourcePort;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.OrderSalesSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.PaymentApprovalSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.ProductCategoryQueryResult;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 매출 원천 internal 호출. 서킷 안에서는 호출만 하고, 응답 계약 검사는 서킷 밖에서 한다. */
@Component
@RequiredArgsConstructor
public class SalesReportSourceClientAdapter implements SalesReportSourcePort {

    private final OrderSalesSummaryClient orderClient;
    private final PaymentApprovalSummaryClient paymentClient;
    private final ProductCategoryClient productClient;
    private final SalesReportSourceInternalResponseSupport support;

    @Override
    public OrderSalesSummaryQueryResult summarizeOrders(Instant from, Instant to) {
        var response = support.call(SalesReportSourceInternalResponseSupport.ORDER_CIRCUIT, () -> orderClient.summarize(from.toString(), to.toString()));
        return support.toOrderSummary(response, from, to);
    }

    @Override
    public PaymentApprovalSummaryQueryResult summarizeApprovals(Instant from, Instant to) {
        var response = support.call(SalesReportSourceInternalResponseSupport.PAYMENT_CIRCUIT, () -> paymentClient.summarize(from.toString(), to.toString()));
        return support.toApprovalSummary(response, from, to);
    }

    @Override
    public List<ProductCategoryQueryResult> findProductCategories(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty() || productIds.size() > MAX_PRODUCT_IDS) {
            throw new IllegalArgumentException("productIds 는 1 ~ " + MAX_PRODUCT_IDS + "개여야 합니다.");
        }
        return support.toProductCategories(
            support.call(SalesReportSourceInternalResponseSupport.PRODUCT_CIRCUIT, () -> productClient.getCategories(productIds)));
    }
}
