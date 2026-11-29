package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuReorderSettingEntity;
import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface SkuReorderSettingRepository extends JpaRepository<SkuReorderSettingEntity, Long> {

    /** SKU 잠금 안에서만 호출한다. 기존 생성 시각을 보존하고 변경 가능한 설정 칸만 갱신한다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update SkuReorderSettingEntity setting set setting.leadTimeDays = :leadTimeDays, setting.incomingQuantity = :incomingQuantity, "
        + "setting.incomingUpdatedAt = :incomingUpdatedAt, setting.updatedAt = :updatedAt where setting.skuId = :skuId")
    int updateSetting(long skuId, Integer leadTimeDays, Long incomingQuantity, Instant incomingUpdatedAt, Instant updatedAt);
}
