package com.commercefoundry.domainlayer.order.adapter.in.internal.presenter;

import com.commercefoundry.commerce.support.web.MoneyItems;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderSalesSummaryInternalResponse;
import com.commercefoundry.domainlayer.order.application.info.OrderSalesSummaryInfo;
import org.springframework.stereotype.Component;

@Component
public class OrderSalesSummaryInternalPresenter {

    public OrderSalesSummaryInternalResponse toResponse(OrderSalesSummaryInfo info) {
        return new OrderSalesSummaryInternalResponse(info.from(), info.to(), info.definitionVersion(),
            info.groups().stream().map(OrderSalesSummaryInternalPresenter::toGroup).toList(),
            info.products().stream().map(OrderSalesSummaryInternalPresenter::toProduct).toList(), info.productsTruncated());
    }

    private static OrderSalesSummaryInternalResponse.Group toGroup(OrderSalesSummaryInfo.Group group) {
        return new OrderSalesSummaryInternalResponse.Group(group.shippingScope().name(), group.paidOrderCount(), MoneyItems.of(group.itemsAmount()),
            MoneyItems.of(group.shippingFeeAmount()), MoneyItems.of(group.grossAmount()), MoneyItems.of(group.refundedAmount()),
            MoneyItems.of(group.netAmount()), group.cancellationOrderCount(), group.returnOrderCount());
    }

    private static OrderSalesSummaryInternalResponse.Product toProduct(OrderSalesSummaryInfo.Product product) {
        return new OrderSalesSummaryInternalResponse.Product(String.valueOf(product.productId()), product.productName(), product.quantity(),
            MoneyItems.of(product.lineAmount()), product.orderCount());
    }
}
