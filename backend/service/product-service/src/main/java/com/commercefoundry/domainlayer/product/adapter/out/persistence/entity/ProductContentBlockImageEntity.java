package com.commercefoundry.domainlayer.product.adapter.out.persistence.entity;

import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

/**
 * 콘텐츠 블록이 가리키는 상품 갤러리 이미지 하나 (#810). 블록은 새로 올리지 않고 이미 올린 {@code product_image} 행을 가리킨다.
 *
 * <ul>
 *   <li>블록의 이미지 조회는 {@code uk_product_content_block_image_block_id_display_order} 의 선두 칸({@code block_id})을 탄다.</li>
 *   <li>{@code uk_product_content_block_image_block_id_image_id} — 한 블록에 같은 이미지가 두 번 들지 않는다(Processor 가 먼저 {@code PRODUCT_006} 로 거절한다).</li>
 *   <li>{@code idx_product_content_block_image_image_id} — 정지 이미지 교체가 갤러리에서 빠진 이미지의 참조를 이미지 아이디로 지운다.</li>
 * </ul>
 * 이 스키마는 테이블 FK 를 두지 않는다(연관관계 없이 raw FK) — 그래서 이미지 삭제의 참조 정리는 DB cascade 가 아니라 같은 트랜잭션의 삭제 문장이 한다.
 */
@Entity
@Table(
    name = "product_content_block_image",
    comment = "콘텐츠 블록 이미지 참조 (상품 갤러리 이미지)",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_product_content_block_image_block_id_display_order", columnNames = {"block_id", "display_order"}),
        @UniqueConstraint(name = "uk_product_content_block_image_block_id_image_id", columnNames = {"block_id", "image_id"})
    },
    indexes = @Index(name = "idx_product_content_block_image_image_id", columnList = "image_id"),
    check = @CheckConstraint(name = "ck_product_content_block_image_display_order_positive", constraint = "display_order >= 1")
)
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ProductContentBlockImageEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(name = "id", comment = "블록 이미지 참조 아이디 (Snowflake). 블록 교체마다 새로 발급한다")
    private Long id;

    @Column(name = "block_id", nullable = false, comment = "콘텐츠 블록 아이디 (FK: product_content_block.id)")
    private Long blockId;

    @Column(name = "image_id", nullable = false, comment = "상품 갤러리 이미지 아이디 (FK: product_image.id)")
    private Long imageId;

    @Column(name = "display_order", nullable = false, comment = "블록 안의 이미지 순서 (1 부터, 오름차순)")
    private int displayOrder;

    /** 생성 시각은 최초 INSERT 때 감사 리스너가 채운다 — 비어 있으면 아직 저장하지 않은 행이다(새 행은 persist). */
    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
