package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "reorder_explanation_input", comment = "세대·레시피별 최초 재주문 설명 입력",
    check = @CheckConstraint(name = "ck_reorder_explanation_input_ids", constraint = "sku_id > 0 and requested_by_member_id > 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ReorderExplanationInputEntity {

    @EmbeddedId
    private StorageKey key;

    @Column(name = "requested_by_member_id", nullable = false, updatable = false, comment = "최초 운영자 식별자 (외부 FK: auth-service member.id)")
    private long requestedByMemberId;

    @Column(name = "facts_json", nullable = false, updatable = false, columnDefinition = "text", comment = "정제한 설명 사실의 정규 JSON")
    private String factsJson;

    @Column(name = "input_hash", nullable = false, updatable = false, length = 64, comment = "정규 JSON UTF-8 SHA-256")
    private String inputHash;

    @Column(name = "created_at", nullable = false, updatable = false, comment = "입력을 최초 저장한 시각")
    private Instant createdAt;

    public ReorderExplanationInputEntity(ReorderExplanationInput input) {
        key = new StorageKey(input.key());
        requestedByMemberId = input.requestedByMemberId();
        factsJson = input.factsJson();
        inputHash = input.inputHash();
        createdAt = input.createdAt();
    }

    public ReorderExplanationInput toDomain() {
        return new ReorderExplanationInput(new ReorderExplanationInput.Key(key.skuId(), key.calculatedAt(), key.recipeVersion()),
            requestedByMemberId, factsJson, inputHash, createdAt);
    }

    @Embeddable
    public record StorageKey(
        @Column(name = "sku_id", nullable = false, updatable = false, comment = "상품 스냅숏의 SKU 식별자 (외부 FK: product-service sku.id)")
        long skuId,
        @Column(name = "calculated_at", nullable = false, updatable = false, comment = "상품 추천 스냅숏의 계산 시각")
        Instant calculatedAt,
        @Column(name = "recipe_version", nullable = false, updatable = false, length = 64, comment = "서버가 지정한 설명 레시피 버전")
        String recipeVersion
    ) {

        public StorageKey(ReorderExplanationInput.Key key) {
            this(key.skuId(), key.calculatedAt(), key.recipeVersion());
        }
    }
}
