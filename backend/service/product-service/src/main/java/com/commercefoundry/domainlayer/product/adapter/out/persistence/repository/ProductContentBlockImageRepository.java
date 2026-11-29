package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductContentBlockImageEntity;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ProductContentBlockImageRepository extends JpaRepository<ProductContentBlockImageEntity, Long> {

    /** 여러 블록의 이미지를 in 절 한 번으로 — 블록마다 부르지 않는다. 블록 안에서는 고른 순서대로. */
    List<ProductContentBlockImageEntity> findAllByBlockIdInOrderByBlockIdAscDisplayOrderAsc(Collection<Long> blockIds);

    /** 상품의 모든 블록 이미지 참조를 한 문장으로 지운다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        delete from ProductContentBlockImageEntity i
         where i.blockId in (select b.id from ProductContentBlockEntity b where b.productId = :productId)
        """)
    int deleteAllByProductId(long productId);

    /** 갤러리에서 빠진 이미지를 가리키는 참조만 지운다. 블록 소속을 상품으로 한 번 더 좁혀 남의 상품 참조를 건드리지 않는다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        delete from ProductContentBlockImageEntity i
         where i.imageId in :imageIds
           and i.blockId in (select b.id from ProductContentBlockEntity b where b.productId = :productId)
        """)
    int deleteAllByProductIdAndImageIdIn(long productId, Collection<Long> imageIds);
}
