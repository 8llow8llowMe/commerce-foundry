package com.commercefoundry.domainlayer.product.application.service;

import com.commercefoundry.domainlayer.category.application.service.processor.CategoryProcessor;
import com.commercefoundry.domainlayer.category.domain.model.Category;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductCategoryInternalResponse;
import com.commercefoundry.domainlayer.product.adapter.in.internal.presenter.ProductCategoryInternalPresenter;
import com.commercefoundry.domainlayer.product.application.port.in.ProductCategoryInternalUseCase;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductCategoryInternalProcessor;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 리포트용 상품 대표 카테고리 벌크 조회(#220 PR2, 호출자 operations-service). 상품 → 대표 카테고리 쌍은 상품 컨텍스트가, 최상위까지의 경로는
 * 카테고리 컨텍스트({@link CategoryProcessor#rootPathsOf})가 읽는다 — 의존 방향은 상품 → 카테고리다.
 *
 * <p>쿼리는 상품 in 절 1번 + 카테고리 in 절 최대 {@code CategoryTree.MAX_DEPTH}(3)번이다. 상품 조회가 0건이면 카테고리 조회를 보내지 않는다.
 */
@Service
@RequiredArgsConstructor
public class ProductCategoryInternalFacade implements ProductCategoryInternalUseCase {

    private final ProductCategoryInternalProcessor productCategoryInternalProcessor;
    private final CategoryProcessor categoryProcessor;
    private final ProductCategoryInternalPresenter productCategoryInternalPresenter;

    @Override
    @Transactional(readOnly = true)
    public List<String> existingCategoryIds(List<Long> categoryIds) {
        return productCategoryInternalPresenter.categoryIds(categoryProcessor.existingIds(categoryIds));
    }

    /**
     * 외부 I/O 가 없는 읽기라 Facade 에 읽기 전용 트랜잭션을 건다. 층마다 다른 문장으로 읽으므로 REPEATABLE_READ 로 한 스냅숏에서 읽는다 —
     * 그 사이 어드민이 카테고리를 옮겨도 한 번도 존재하지 않은 경로(옛 하위 + 새 상위)나 일시적 순환을 보지 않는다. 읽기 전용이라 직렬화 실패가 없다.
     */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ProductCategoryInternalResponse getCategories(List<Long> productIds) {
        Map<Long, Long> categoryIdsByProductId = productCategoryInternalProcessor.findCategoryIds(productIds);
        if (categoryIdsByProductId.isEmpty()) {
            return productCategoryInternalPresenter.toResponse(List.of());
        }
        Map<Long, List<Category>> rootPaths = categoryProcessor.rootPathsOf(categoryIdsByProductId.values());
        return productCategoryInternalPresenter.toResponse(productCategoryInternalProcessor.toInfos(categoryIdsByProductId, rootPaths));
    }
}
