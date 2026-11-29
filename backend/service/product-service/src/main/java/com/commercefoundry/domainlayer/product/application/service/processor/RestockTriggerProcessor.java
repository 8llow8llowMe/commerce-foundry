package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.RestockAlertEventPort;
import com.commercefoundry.domainlayer.product.application.port.out.RestockAlertSubscriptionRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.product.domain.model.RestockAlertSubscription;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.Stock;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 재입고 알림 트리거(#229 ③-2b). 어드민 재고 조정이 "품절(관리 · 0 이하) → 판매 가능(관리 · 양수 또는 무제한)" 전이일 때만,
 * 그 SKU 신청자마다 마케팅 트리거를 outbox 에 쓰고 같은 트랜잭션에서 신청을 지운다 — 재고 조정 · 이력 · outbox · 신청 삭제가 함께 커밋되거나 함께 롤백된다.
 *
 * <p>상품이 숨김 · 삭제 · 판매 종료이거나 옵션이 판매 종료면 보내지 않고 신청을 남긴다(다시 판매를 열고 재고가 들어오면 그때 보낸다).
 * 결제 후 취소 · 반품 복원으로 판매 가능해지는 경로는 트리거하지 않는다(#856). 재고 수량은 읽지도 쓰지도 않는다 — 조정 결과를 받기만 한다.
 */
@Component
@RequiredArgsConstructor
public class RestockTriggerProcessor {

    private final ProductRepositoryPort productRepositoryPort;
    private final SkuRepositoryPort skuRepositoryPort;
    private final RestockAlertSubscriptionRepositoryPort subscriptionRepositoryPort;
    private final RestockAlertEventPort restockAlertEventPort;
    private final Clock clock;

    /** @return 트리거를 낸 신청 수 (전이가 아니거나 신청이 없으면 0) */
    @Transactional(propagation = Propagation.MANDATORY)
    public int onAdjusted(Stock before, Stock after) {
        if (!soldOut(before) || !sellable(after)) {
            return 0;
        }
        long skuId = after.skuId();
        List<RestockAlertSubscription> subscriptions = subscriptionRepositoryPort.findAllBySku(skuId);
        if (subscriptions.isEmpty() || !onSale(skuId)) {
            return 0;
        }
        Instant occurredAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        restockAlertEventPort.restocked(subscriptions, occurredAt);
        subscriptionRepositoryPort.deleteAll(subscriptions.stream().map(RestockAlertSubscription::id).toList());
        return subscriptions.size();
    }

    static boolean soldOut(Stock stock) {
        return stock.stockManaged() && stock.availableQuantity() <= 0;
    }

    static boolean sellable(Stock stock) {
        return !stock.stockManaged() || stock.availableQuantity() > 0;
    }

    private boolean onSale(long skuId) {
        Optional<Sku> sku = skuRepositoryPort.findAllByIds(List.of(skuId)).stream().findFirst();
        if (sku.isEmpty() || sku.get().saleStatus() != SaleStatus.ON_SALE) {
            return false;
        }
        Optional<Product> product = productRepositoryPort.findVisibleById(sku.get().productId());
        return product.isPresent() && product.get().saleStatus() == SaleStatus.ON_SALE;
    }
}
