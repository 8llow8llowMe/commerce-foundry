package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.domain.model.SkuReorderSetting;
import java.util.Optional;

public interface SkuReorderSettingRepositoryPort {

    Optional<SkuReorderSetting> findBySkuId(long skuId);

    /** SKU 쓰기 잠금과 같은 트랜잭션 안에서 설정만 저장한다. 재고 수량은 변경하지 않는다. */
    SkuReorderSetting save(SkuReorderSetting setting);

    /** SKU 쓰기 잠금 안에서만 호출한다. 미설정이면 아무것도 하지 않는다. */
    void delete(long skuId);
}
