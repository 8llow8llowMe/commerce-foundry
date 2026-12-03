package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.category.application.service.processor.CategoryProcessor;
import com.commercefoundry.domainlayer.category.domain.model.CategoryNode;
import com.commercefoundry.domainlayer.product.adapter.in.web.dto.response.CategoryAvailabilityResponse;
import com.commercefoundry.domainlayer.product.adapter.in.web.presenter.CategoryAvailabilityPresenter;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.info.CategoryAvailabilityInfo;
import com.commercefoundry.domainlayer.product.application.port.in.CategoryAvailabilityUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.CategoryAvailabilityProcessor;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class CategoryAvailabilityFacade implements CategoryAvailabilityUseCase {

    private final CategoryProcessor categoryProcessor;
    private final CategoryAvailabilityProcessor availabilityProcessor;
    private final CategoryAvailabilityPresenter availabilityPresenter;

    @Override
    public List<CategoryAvailabilityResponse> getAvailability(String market) {
        if (!"KR".equals(market)) {
            throw new ProductException(ProductErrorCode.CATEGORY_MARKET_UNSUPPORTED);
        }

        List<CategoryNode> roots = categoryProcessor.getShopAvailabilityRoots();
        List<Long> categoryIds = new ArrayList<>();
        roots.forEach(node -> collectScope(node, categoryIds));

        Set<Long> sellablePlacements = availabilityProcessor.findSellablePlacements(categoryIds, CurrencyCode.KRW);

        List<CategoryAvailabilityInfo> results = new ArrayList<>();
        roots.forEach(node -> collectAvailability(node, sellablePlacements, results, true));
        return results.stream().map(availabilityPresenter::toResponse).toList();
    }

    private static void collectScope(CategoryNode node, List<Long> ids) {
        ids.add(node.category().id());
        node.children().forEach(child -> collectScope(child, ids));
    }

    private static boolean collectAvailability(
        CategoryNode node, Set<Long> sellablePlacements, List<CategoryAvailabilityInfo> results, boolean parentVisible
    ) {
        long categoryId = node.category().id();
        boolean visible = parentVisible && node.category().visible();
        int position = results.size();
        if (visible) {
            // 트리 표시 순서로 자리를 정하고 자손의 판정이 모이면 값을 채운다.
            results.add(null);
        }

        boolean sellable = sellablePlacements.contains(categoryId);
        for (CategoryNode child : node.children()) {
            sellable |= collectAvailability(child, sellablePlacements, results, visible);
        }
        if (visible) {
            results.set(position, new CategoryAvailabilityInfo(categoryId, sellable));
        }
        return sellable;
    }
}
