package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductContentBlockEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ProductContentBlockRepository extends JpaRepository<ProductContentBlockEntity, Long> {

    /** 노출 순서대로. 순서는 {@code uk_product_content_block_product_id_display_order} 가 상품 안에서 겹치지 않게 한다. */
    List<ProductContentBlockEntity> findAllByProductIdOrderByDisplayOrderAscIdAsc(Long productId);

    /** 상품의 블록 전체를 한 문장으로 지운다. 블록 이미지 참조는 호출자가 먼저 지운다(테이블 FK 가 없다). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ProductContentBlockEntity b where b.productId = :productId")
    int deleteAllByProductId(long productId);
}
