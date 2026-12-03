package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.DirectCategoryAvailability;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CategoryAvailabilityProcessor {

    private final ProductRepositoryPort productRepositoryPort;

    public Set<Long> findSellablePlacements(Collection<Long> categoryIds, CurrencyCode currency) {
        Set<Long> categoryIdsWithSellableProducts = new HashSet<>();
        for (DirectCategoryAvailability placement : productRepositoryPort.findDirectCategoryAvailability(categoryIds, currency)) {
            if (placement.hasInvalidPrice()) {
                throw new ProductException(ProductErrorCode.CATEGORY_AVAILABILITY_PRICE_INVALID);
            }
            categoryIdsWithSellableProducts.add(placement.categoryId());
        }
        return categoryIdsWithSellableProducts;
    }
}
