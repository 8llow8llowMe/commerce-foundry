package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.ReorderExplanationInputEntity.StorageKey;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationRegistration;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "reorder_explanation_registration", comment = "세대·레시피별 재주문 설명 작업 등록 영수증",
    uniqueConstraints = @UniqueConstraint(name = "uk_reorder_explanation_registration_job_id", columnNames = "job_id"),
    check = @CheckConstraint(name = "ck_reorder_explanation_registration_ids", constraint = "sku_id > 0 and requested_by_member_id > 0 and job_id > 0"))
public class ReorderExplanationRegistrationEntity {

    @EmbeddedId
    private StorageKey key;

    @Column(name = "requested_by_member_id", nullable = false, updatable = false, comment = "최초 운영자 식별자 (외부 FK: auth-service member.id)")
    private long requestedByMemberId;

    @Column(name = "job_id", nullable = false, updatable = false, comment = "등록된 작업 식별자 (FK: operations.job.id)")
    private long jobId;

    public ReorderExplanationRegistrationEntity(ReorderExplanationRegistration registration) {
        key = new StorageKey(registration.key());
        requestedByMemberId = registration.requestedByMemberId();
        jobId = registration.jobId();
    }

    public ReorderExplanationRegistration toDomain() {
        return new ReorderExplanationRegistration(new Key(key.skuId(), key.calculatedAt(), key.recipeVersion()), requestedByMemberId, jobId);
    }
}
