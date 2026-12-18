package com.commercefoundry.domainlayer.product.adapter.in.admin.presenter;

import com.commercefoundry.commerce.support.web.MoneyItems;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductCurrencyPricesAdminResponse;
import com.commercefoundry.domainlayer.product.application.info.ProductCurrencyPricesInfo;
import org.springframework.stereotype.Component;

/** 어드민 추가 통화 가격 (#20 B2). 식별자를 문자열로 바꾸고, 행 없음을 {@code registered=false} · null 금액으로 낸다. */
@Component
public class ProductCurrencyPriceAdminPresenter {

    public ProductCurrencyPricesAdminResponse toResponse(ProductCurrencyPricesInfo info) {
        return ProductCurrencyPricesAdminResponse.builder()
            .productId(String.valueOf(info.productId()))
            .version(info.version())
            .baseCurrency(info.baseCurrency().name())
            .editableCurrencies(info.editableCurrencies().stream().map(Enum::name).toList())
            .currencyPrices(info.currencyPrices().stream().map(ProductCurrencyPriceAdminPresenter::toCurrencyPrice).toList())
            .build();
    }

    private static ProductCurrencyPricesAdminResponse.CurrencyPrice toCurrencyPrice(ProductCurrencyPricesInfo.CurrencyPrice price) {
        return ProductCurrencyPricesAdminResponse.CurrencyPrice.builder()
            .currency(price.currency().name())
            .salePrice(MoneyItems.of(price.salePrice()))
            .listPrice(MoneyItems.of(price.listPrice()))
            .skus(price.skus().stream().map(sku -> ProductCurrencyPricesAdminResponse.SkuPrice.builder()
                .skuId(String.valueOf(sku.skuId()))
                .registered(sku.additionalPrice() != null)
                .additionalPrice(MoneyItems.of(sku.additionalPrice()))
                .build()).toList())
            .build();
    }
}
