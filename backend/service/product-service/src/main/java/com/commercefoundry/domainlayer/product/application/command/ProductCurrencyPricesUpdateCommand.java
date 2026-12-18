package com.commercefoundry.domainlayer.product.application.command;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 추가 통화 가격 병합 편집 (#20 B2). 요청에 없는 통화 · SKU 는 보존한다.
 *
 * @param changes 통화별 변경. 같은 통화는 한 번만 온다
 */
public record ProductCurrencyPricesUpdateCommand(long productId, long version, long actorMemberId, List<CurrencyChange> changes) {

    public ProductCurrencyPricesUpdateCommand {
        changes = List.copyOf(changes);
    }

    /**
     * @param pricing null 이면 그 통화의 상품 가격행과 SKU 행 전부 삭제
     */
    public record CurrencyChange(CurrencyCode currency, Pricing pricing) {
        public CurrencyChange {
            Objects.requireNonNull(currency, "currency");
        }
    }

    /**
     * 금액은 그 통화의 최소 화폐 단위다.
     *
     * @param listPrice null 이면 정가 없음
     * @param skuAmounts SKU 아이디 → 추가금. upsert 하며 0 은 실제 0 이다
     * @param removedSkuIds 행을 지울(미지원으로 돌릴) SKU 아이디
     */
    public record Pricing(long salePrice, Long listPrice, Map<Long, Long> skuAmounts, Set<Long> removedSkuIds) {
        public Pricing {
            skuAmounts = Map.copyOf(skuAmounts);
            removedSkuIds = Set.copyOf(removedSkuIds);
        }
    }
}
