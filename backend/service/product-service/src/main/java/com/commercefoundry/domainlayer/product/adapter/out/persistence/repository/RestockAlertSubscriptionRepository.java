package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.RestockAlertSubscriptionEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface RestockAlertSubscriptionRepository extends JpaRepository<RestockAlertSubscriptionEntity, Long> {

    Optional<RestockAlertSubscriptionEntity> findByMemberIdAndSkuId(Long memberId, Long skuId);

    long countByMemberId(Long memberId);

    /** 한 상품의 SKU 중 이 회원이 신청한 것만 SKU 아이디 순으로 읽는다(상품 상세의 신청 상태 표시). */
    @Query("select subscription from RestockAlertSubscriptionEntity subscription, SkuEntity sku"
        + " where sku.id = subscription.skuId and sku.productId = :productId and subscription.memberId = :memberId order by subscription.skuId")
    List<RestockAlertSubscriptionEntity> findAllByMemberIdAndProductId(long memberId, long productId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from RestockAlertSubscriptionEntity subscription where subscription.memberId = :memberId and subscription.skuId = :skuId")
    int deleteByMemberAndSku(long memberId, long skuId);
}
