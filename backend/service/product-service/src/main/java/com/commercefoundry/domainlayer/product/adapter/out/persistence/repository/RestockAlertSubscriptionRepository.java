package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.RestockAlertSubscriptionEntity;
import jakarta.persistence.QueryHint;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

public interface RestockAlertSubscriptionRepository extends JpaRepository<RestockAlertSubscriptionEntity, Long> {

    Optional<RestockAlertSubscriptionEntity> findByMemberIdAndSkuId(Long memberId, Long skuId);

    /**
     * 회원당 상한에 드는 신청 수. 삭제된 상품(soft delete, 복구 경로 없음)의 SKU 신청은 다시 발송될 수 없으므로 세지 않는다.
     * SKU · 상품 행을 찾지 못한 신청은 보수적으로 센다. {@code uk(member_id, sku_id)} 와 SKU · 상품 PK 로 읽는다.
     */
    @Query("select count(subscription) from RestockAlertSubscriptionEntity subscription where subscription.memberId = :memberId"
        + " and not exists (select 1 from SkuEntity sku, ProductEntity product"
        + " where sku.id = subscription.skuId and product.id = sku.productId and product.deletedAt is not null)")
    long countLimitedByMemberId(long memberId);

    /** 한 상품의 SKU 중 이 회원이 신청한 것만 SKU 아이디 순으로 읽는다(상품 상세의 신청 상태 표시). */
    @Query("select subscription from RestockAlertSubscriptionEntity subscription, SkuEntity sku"
        + " where sku.id = subscription.skuId and sku.productId = :productId and subscription.memberId = :memberId order by subscription.skuId")
    List<RestockAlertSubscriptionEntity> findAllByMemberIdAndProductId(long memberId, long productId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from RestockAlertSubscriptionEntity subscription where subscription.memberId = :memberId and subscription.skuId = :skuId")
    int deleteByMemberAndSku(long memberId, long skuId);

    /**
     * 고객 탈퇴 정리 — 한 회원의 신청 전부. {@code uk(member_id, sku_id)} 앞 칸으로 찾는다.
     * 컨슈머의 멱등 처리기 트랜잭션에는 시간 상한이 없어, 재고 조정이 잡은 행을 기다리는 시간을 쿼리에서 5초로 끊는다(넘으면 예외 → 재시도).
     */
    @QueryHints(@QueryHint(name = "jakarta.persistence.query.timeout", value = "5000"))
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from RestockAlertSubscriptionEntity subscription where subscription.memberId = :memberId")
    int deleteAllByMember(long memberId);

    /** 재입고 트리거 — 한 SKU 의 신청 전부를 아이디 순으로 읽는다({@code idx_restock_alert_subscription_sku_id}). */
    List<RestockAlertSubscriptionEntity> findAllBySkuIdOrderByIdAsc(Long skuId);

    /** 재입고 트리거가 발행한 신청만 지운다. 호출자가 IN 크기를 나눠 부른다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from RestockAlertSubscriptionEntity subscription where subscription.id in :ids")
    int deleteByIdIn(Collection<Long> ids);
}
