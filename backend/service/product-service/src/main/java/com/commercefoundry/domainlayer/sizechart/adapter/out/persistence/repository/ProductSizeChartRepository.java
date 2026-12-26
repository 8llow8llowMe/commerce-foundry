package com.commercefoundry.domainlayer.sizechart.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.sizechart.adapter.out.persistence.entity.ProductSizeChartEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

public interface ProductSizeChartRepository extends JpaRepository<ProductSizeChartEntity, Long> {

    Optional<ProductSizeChartEntity> findByProductId(long productId);

    @Query("select chart.productId from ProductSizeChartEntity chart where chart.templateId = :templateId")
    List<Long> findProductIdsByTemplateId(long templateId);

    /** 같은 상품 표를 고치는 쓰기가 줄을 선다. 잠금 대기는 {@link #LOCK_TIMEOUT_MILLIS} 까지다. */
    String LOCK_TIMEOUT_MILLIS = "2000";

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = LOCK_TIMEOUT_MILLIS))
    @Query("select chart from ProductSizeChartEntity chart where chart.productId = :productId")
    Optional<ProductSizeChartEntity> findByProductIdForUpdate(long productId);

    /** 표를 지우기 전에 아이디 순서로 잠근다. 기다리는 동안 다른 템플릿으로 옮겨 간 표는 조건을 다시 봐서 빠진다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = LOCK_TIMEOUT_MILLIS))
    @Query("select chart from ProductSizeChartEntity chart where chart.templateId = :templateId order by chart.id")
    List<ProductSizeChartEntity> findByTemplateIdForUpdate(long templateId);

    /** 표를 한 문장으로 지운다. 칸 · 행을 먼저 지운 뒤에 부른다. 잠그며 읽어 둔 엔티티가 남지 않게 영속성 컨텍스트를 비운다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ProductSizeChartEntity chart where chart.templateId = :templateId")
    int deleteByTemplateId(long templateId);
}
