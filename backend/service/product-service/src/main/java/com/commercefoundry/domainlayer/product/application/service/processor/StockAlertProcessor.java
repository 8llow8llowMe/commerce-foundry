package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.exception.StockAlertErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.StockAlertException;
import com.commercefoundry.domainlayer.product.application.info.StockAlertInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ReorderSnapshotPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.StockAlertPolicyRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockAlertQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.StockAlertPolicy;
import com.commercefoundry.domainlayer.product.domain.model.StockAlertThresholdBasis;
import com.commercefoundry.global.properties.StockAlertVelocityThresholdProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class StockAlertProcessor {

    private final SkuRepositoryPort skuRepositoryPort;
    private final ProductRepositoryPort productRepositoryPort;
    private final StockAlertPolicyRepositoryPort policyRepositoryPort;
    private final ReorderSnapshotPort reorderSnapshotPort;
    private final StockAlertVelocityThresholdProperties velocityThresholdProperties;
    private final Clock clock;

    public StockAlertInfo.Policy getPolicy(long skuId) {
        Sku sku = skuRepositoryPort.findAllByIds(List.of(skuId)).stream().findFirst().orElseThrow(StockAlertProcessor::notFound);
        requireProduct(sku);
        return policyRepositoryPort.findBySkuId(skuId).map(StockAlertProcessor::toPolicy)
            .orElseGet(() -> new StockAlertInfo.Policy(skuId, false, null, false, null));
    }

    /** 호출자의 읽기 트랜잭션 안에서 스냅숏 상태 행과 목록 · count 를 함께 읽는다(어드민은 REPEATABLE_READ 한 스냅숏). */
    public Page<StockAlertInfo.LowStock> getLowStocks(int page, int size) {
        return policyRepositoryPort.findLowStocks(page, size, velocityThresholdUsable()).map(StockAlertProcessor::toLowStock);
    }

    public StockAlertInfo.Scan getLowStocksAfter(long afterSkuId, int size) {
        var rows = policyRepositoryPort.findLowStocksAfter(afterSkuId, size + 1, velocityThresholdUsable()).stream()
            .map(StockAlertProcessor::toLowStock).toList();
        boolean hasNext = rows.size() > size;
        var contents = hasNext ? List.copyOf(rows.subList(0, size)) : rows;
        return new StockAlertInfo.Scan(contents, hasNext, hasNext ? contents.getLast().skuId() : null);
    }

    /**
     * SKU 잠금 → 상품 삭제 여부 확인 → 정책 저장 순서. 재고 행은 잠그거나 갱신하지 않는다.
     * 판매 속도 opt-in 이 null 이면 잠금 안에서 읽은 기존 정책 값을 유지한다(신규는 꺼짐).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public StockAlertInfo.Policy setPolicy(long skuId, long thresholdQuantity, Boolean velocityThresholdEnabled) {
        requireProduct(skuRepositoryPort.findByIdForUpdate(skuId).orElseThrow(StockAlertProcessor::notFound));
        StockAlertPolicy current = velocityThresholdEnabled == null ? policyRepositoryPort.findBySkuId(skuId).orElse(null) : null;
        return toPolicy(policyRepositoryPort.save(StockAlertPolicy.configure(skuId, thresholdQuantity, velocityThresholdEnabled, current)));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void clearPolicy(long skuId) {
        requireProduct(skuRepositoryPort.findByIdForUpdate(skuId).orElseThrow(StockAlertProcessor::notFound));
        policyRepositoryPort.delete(skuId);
    }

    private void requireProduct(Sku sku) {
        boolean exists = productRepositoryPort.findAllByIdsIncludingHidden(List.of(sku.productId())).stream().anyMatch(product -> !product.isDeleted());
        if (!exists) {
            throw notFound();
        }
    }

    /**
     * 재주문 추천 스냅숏이 있고 계산 시각이 지금 − 최대 경과 이상일 때만 판매 속도 기준을 쓴다.
     * 없거나 오래됐으면(재계산 게이트 OFF · 장애) 모든 SKU 가 고정 기준만 쓰고 목록 쿼리는 스냅숏을 조인하지 않는다.
     */
    private boolean velocityThresholdUsable() {
        Instant oldestAllowed = clock.instant().minus(velocityThresholdProperties.maxSnapshotAge());
        return reorderSnapshotPort.findState().map(state -> !state.calculatedAt().isBefore(oldestAllowed)).orElse(false);
    }

    private static StockAlertInfo.LowStock toLowStock(StockAlertQueryResult row) {
        return new StockAlertInfo.LowStock(
            row.skuId(), row.productId(), row.productName(), row.optionValueKey(), row.availableQuantity(),
            row.thresholdQuantity(), row.configuredThresholdQuantity(), row.velocityThresholdQuantity(),
            StockAlertThresholdBasis.resolve(row.configuredThresholdQuantity(), row.velocityThresholdQuantity()),
            row.productVisible(), row.productSaleStatus(), row.skuSaleStatus(), row.policyUpdatedAt()
        );
    }

    private static StockAlertInfo.Policy toPolicy(StockAlertPolicy policy) {
        return new StockAlertInfo.Policy(policy.skuId(), true, policy.thresholdQuantity(), policy.velocityThresholdEnabled(), policy.updatedAt());
    }

    private static StockAlertException notFound() {
        return new StockAlertException(StockAlertErrorCode.NOT_FOUND_SKU);
    }
}
