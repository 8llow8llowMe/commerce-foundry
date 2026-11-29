package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.exception.StockReorderErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderException;
import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ProductRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuReorderSettingRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.SkuRepositoryPort;
import com.commercefoundry.domainlayer.product.domain.model.Sku;
import com.commercefoundry.domainlayer.product.domain.model.SkuReorderSetting;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class StockReorderSettingProcessor {

    private final SkuRepositoryPort skuRepositoryPort;
    private final ProductRepositoryPort productRepositoryPort;
    private final SkuReorderSettingRepositoryPort settingRepositoryPort;
    private final Clock clock;

    public StockReorderInfo.Setting getSetting(long skuId) {
        Sku sku = skuRepositoryPort.findAllByIds(List.of(skuId)).stream().findFirst().orElseThrow(StockReorderSettingProcessor::notFound);
        requireProduct(sku);
        return settingRepositoryPort.findBySkuId(skuId).map(StockReorderSettingProcessor::toInfo)
            .orElseGet(() -> new StockReorderInfo.Setting(skuId, false, null, null, null, null));
    }

    /** SKU 잠금 → 상품 삭제 여부 확인 → 설정 저장 순서. 재고 행은 잠그거나 갱신하지 않는다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public StockReorderInfo.Setting setSetting(long skuId, Integer leadTimeDays, Long incomingQuantity) {
        if (SkuReorderSetting.isEmpty(leadTimeDays, incomingQuantity)) {
            throw new StockReorderException(StockReorderErrorCode.EMPTY_SETTING);
        }
        requireProduct(skuRepositoryPort.findByIdForUpdate(skuId).orElseThrow(StockReorderSettingProcessor::notFound));
        SkuReorderSetting previous = settingRepositoryPort.findBySkuId(skuId).orElse(null);
        SkuReorderSetting setting = SkuReorderSetting.configure(skuId, leadTimeDays, incomingQuantity, previous,
            clock.instant().truncatedTo(ChronoUnit.MICROS));
        return toInfo(settingRepositoryPort.save(setting));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void clearSetting(long skuId) {
        requireProduct(skuRepositoryPort.findByIdForUpdate(skuId).orElseThrow(StockReorderSettingProcessor::notFound));
        settingRepositoryPort.delete(skuId);
    }

    private void requireProduct(Sku sku) {
        boolean exists = productRepositoryPort.findAllByIdsIncludingHidden(List.of(sku.productId())).stream().anyMatch(product -> !product.isDeleted());
        if (!exists) {
            throw notFound();
        }
    }

    private static StockReorderInfo.Setting toInfo(SkuReorderSetting setting) {
        return new StockReorderInfo.Setting(setting.skuId(), true, setting.leadTimeDays(), setting.incomingQuantity(), setting.incomingUpdatedAt(),
            setting.updatedAt());
    }

    private static StockReorderException notFound() {
        return new StockReorderException(StockReorderErrorCode.NOT_FOUND_SKU);
    }
}
