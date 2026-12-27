package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.exception.RestockAlertErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.RestockAlertException;
import com.commercefoundry.domainlayer.product.application.info.RestockAlertInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.RestockAlertSubscriptionRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.StockRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.RestockAlertSubscription;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.Stock;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 재입고 알림 신청 · 취소 · 조회. 재고는 읽기만 하고 잠그거나 바꾸지 않는다 — 신청 판정 직후 재고가 바뀌어도 신청은 남고, 알림 대상 판정은 재입고 트리거(③-2)가 한다.
 * 발송 · 마케팅 동의 판정은 하지 않는다.
 */
@Component
@RequiredArgsConstructor
public class RestockAlertProcessor {

    private final ProductRepositoryPort productRepositoryPort;
    private final SkuRepositoryPort skuRepositoryPort;
    private final StockRepositoryPort stockRepositoryPort;
    private final RestockAlertSubscriptionRepositoryPort subscriptionRepositoryPort;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    /**
     * 이미 신청했으면 그 신청을 그대로 돌려준다(멱등 — 상품 · 재고 상태가 바뀌었어도). 새 신청은 노출 상품의 판매 중 SKU 가 품절일 때만 받는다.
     * 같은 회원 × SKU 동시 신청은 유니크 키로 한쪽이 실패하고, Facade 가 이긴 신청을 다시 읽어 돌려준다.
     */
    @Transactional(timeout = 5)
    public RestockAlertInfo.Subscription subscribe(long memberId, long productId, long skuId) {
        Product product = productRepositoryPort.findVisibleById(productId).orElseThrow(() -> new RestockAlertException(RestockAlertErrorCode.NOT_FOUND_PRODUCT));
        Sku sku = skuRepositoryPort.findAllByIds(List.of(skuId)).stream().filter(found -> found.productId() == productId).findFirst()
            .orElseThrow(() -> new RestockAlertException(RestockAlertErrorCode.NOT_FOUND_SKU));
        Optional<RestockAlertSubscription> existing = subscriptionRepositoryPort.findByMemberAndSku(memberId, skuId);
        if (existing.isPresent()) {
            return toInfo(productId, existing.get());
        }
        if (product.saleStatus() == SaleStatus.STOP_SELLING || sku.saleStatus() == SaleStatus.STOP_SELLING) {
            throw new RestockAlertException(RestockAlertErrorCode.SALE_ENDED);
        }
        if (!soldOut(skuId)) {
            throw new RestockAlertException(RestockAlertErrorCode.IN_STOCK);
        }
        if (subscriptionRepositoryPort.countLimitedByMember(memberId) >= RestockAlertSubscription.MAX_PER_MEMBER) {
            throw new RestockAlertException(RestockAlertErrorCode.LIMIT_EXCEEDED);
        }
        RestockAlertSubscription created = subscriptionRepositoryPort.insert(
            RestockAlertSubscription.request(snowflakeIdGenerator.generateId(), memberId, skuId));
        return toInfo(productId, created);
    }

    @Transactional(readOnly = true)
    public Optional<RestockAlertInfo.Subscription> findSubscription(long memberId, long productId, long skuId) {
        return subscriptionRepositoryPort.findByMemberAndSku(memberId, skuId).map(subscription -> toInfo(productId, subscription));
    }

    @Transactional(readOnly = true)
    public List<RestockAlertInfo.Subscription> findSubscriptions(long memberId, long productId) {
        return subscriptionRepositoryPort.findAllByMemberAndProduct(memberId, productId).stream()
            .map(subscription -> toInfo(productId, subscription)).toList();
    }

    /** 상품 · SKU 상태와 무관하게 자기 신청만 지운다. 없으면 아무것도 하지 않는다(멱등). */
    @Transactional(timeout = 5)
    public void cancel(long memberId, long skuId) {
        subscriptionRepositoryPort.delete(memberId, skuId);
    }

    /** 탈퇴한 회원의 신청을 모두 지운다(#1927). 없으면 0이다. 호출자(Facade)의 트랜잭션에서 돈다. */
    public int deleteAllByMember(long memberId) {
        return subscriptionRepositoryPort.deleteAllByMember(memberId);
    }

    /** 재고 행이 없으면 품절(수량 0)이고, 무제한 SKU 는 품절이 아니다 — 품절 임박 판정과 같은 기준. */
    private boolean soldOut(long skuId) {
        List<Stock> stocks = stockRepositoryPort.findAllBySkuIds(List.of(skuId));
        return stocks.isEmpty() || (stocks.getFirst().stockManaged() && stocks.getFirst().availableQuantity() <= 0);
    }

    private static RestockAlertInfo.Subscription toInfo(long productId, RestockAlertSubscription subscription) {
        return new RestockAlertInfo.Subscription(productId, subscription.skuId(), subscription.createdAt());
    }
}
