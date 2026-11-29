package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.category.domain.model.Category;
import com.commercefoundry.domainlayer.product.application.info.ProductCategoryInternalInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.ProductCategoryIdQueryResult;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 리포트용 상품 대표 카테고리 벌크 조회(#220 PR2, 호출자 operations-service). 대표 카테고리는 {@code product.category_id} 다 — 진열 카테고리
 * ({@code product_category})는 여럿일 수 있어 리포트의 한 줄을 한 묶음에 넣지 못한다.
 *
 * <p>상품은 숨김 · 삭제(soft delete)와 무관하게 읽는다 — 리포트는 지난 판매 상품도 묶어야 한다. 최상위 카테고리는 Facade 가 카테고리 컨텍스트의
 * {@code CategoryProcessor#rootPathsOf} 로 받아 넘긴다(컨텍스트 간 호출은 Facade 가 조합한다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProductCategoryInternalProcessor {

    private final ProductRepositoryPort productRepositoryPort;

    /**
     * 상품 아이디로 대표 카테고리 아이디를 in 절 한 번에 읽는다.
     *
     * @param productIds 요청 순서 그대로. 중복은 첫 등장 순서로 한 번만 센다
     * @return 상품 아이디 → 대표 카테고리 아이디. 요청 순서(중복 제거 후)이고 없는 상품은 빠진다
     */
    public Map<Long, Long> findCategoryIds(List<Long> productIds) {
        List<Long> distinctIds = productIds.stream().distinct().toList();
        Map<Long, Long> foundByProductId = new HashMap<>();
        for (ProductCategoryIdQueryResult row : productRepositoryPort.findCategoryIdsByIds(distinctIds)) {
            foundByProductId.put(row.productId(), row.categoryId());
        }
        Map<Long, Long> orderedByProductId = new LinkedHashMap<>();
        for (Long distinctId : distinctIds) {
            Long categoryId = foundByProductId.get(distinctId);
            if (categoryId != null) {
                orderedByProductId.put(distinctId, categoryId);
            }
        }
        return orderedByProductId;
    }

    /**
     * 상품마다 대표 카테고리와 최상위 카테고리를 붙인다. 순서는 {@code categoryIdsByProductId} 순서 그대로다.
     *
     * <p><b>경로를 풀지 못한 상품은 응답에서 뺀다</b> — 대표 카테고리 행이 없거나, 상위를 따라가다 행이 없거나 순환 · 깊이 초과인 경우다.
     * 모두 쓰기 쪽(어드민 카테고리 · 상품 관리)이 막는 데이터 이상이다. 500 으로 전체를 실패시키면 상품 하나 때문에 그 기간 리포트 전체가 멈추고,
     * 닿은 맨 위를 최상위로 내거나 빈 값을 채우면 잘못된 묶음이 조용히 집계된다. 그래서 "없는 아이디" 와 같이 빼고 경고 로그를 남긴다 —
     * 호출한 쪽은 응답에 없는 상품을 "미분류" 로 묶어 합계가 비지 않게 한다(계약: {@code api-design-guide.md} §1-3 목록).
     *
     * @param rootPaths 카테고리 아이디 → 최상위부터 자기까지 경로. 풀지 못한 카테고리는 키가 없다
     */
    public List<ProductCategoryInternalInfo> toInfos(Map<Long, Long> categoryIdsByProductId, Map<Long, List<Category>> rootPaths) {
        List<ProductCategoryInternalInfo> infos = new ArrayList<>();
        List<Long> unresolvedProductIds = new ArrayList<>();
        for (Map.Entry<Long, Long> entry : categoryIdsByProductId.entrySet()) {
            List<Category> path = rootPaths.get(entry.getValue());
            if (path == null || path.isEmpty()) {
                unresolvedProductIds.add(entry.getKey());
                continue;
            }
            Category representative = path.getLast();
            Category root = path.getFirst();
            infos.add(new ProductCategoryInternalInfo(entry.getKey(), representative.id(), representative.name(), root.id(), root.name()));
        }
        if (!unresolvedProductIds.isEmpty()) {
            // 상품 · 카테고리 아이디만 남긴다(개인정보 없음). 요청당 최대 100개라 한 줄로 충분하다
            log.warn("product representative category unresolved, excluded from internal response. count={}, productIds={}",
                unresolvedProductIds.size(), unresolvedProductIds);
        }
        return infos;
    }
}
