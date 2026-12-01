package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.ReorderExplanationInputEntity.StorageKey;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution.Result;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "reorder_explanation_execution", comment = "재주문 설명 입력별 전송 예약과 검증된 결과",
    check = {
        @CheckConstraint(name = "ck_reorder_explanation_execution_ids", constraint = "sku_id > 0 and job_id > 0"),
        @CheckConstraint(name = "ck_reorder_explanation_execution_result",
            constraint = "(explanation is null and generated_at is null) or (explanation is not null and generated_at is not null)")
    })
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ReorderExplanationExecutionEntity {

    @EmbeddedId
    private StorageKey key;

    @Column(name = "job_id", nullable = false, updatable = false, comment = "예약한 작업 식별자 (FK: operations.job.id)")
    private Long jobId;

    @Column(name = "dispatch_token", nullable = false, updatable = false, comment = "최초 실행자만 결과를 저장할 수 있는 예약 토큰")
    private UUID dispatchToken;

    @Column(name = "explanation", length = 400, comment = "검증된 재주문 설명 평문")
    private String explanation;

    @Column(name = "generated_at", comment = "설명 생성 시각")
    private Instant generatedAt;

    public ReorderExplanationExecutionEntity(ReorderExplanationExecution execution) {
        key = new StorageKey(execution.key());
        jobId = execution.jobId();
        dispatchToken = execution.dispatchToken();
    }

    public ReorderExplanationExecution toDomain() {
        Result result = generatedAt == null ? null : new Result(explanation, generatedAt);
        return new ReorderExplanationExecution(new Key(key.skuId(), key.calculatedAt(), key.recipeVersion()), jobId, dispatchToken, result);
    }

    public boolean complete(long ownerJobId, UUID token, Result result) {
        if (jobId != ownerJobId || !dispatchToken.equals(token) || generatedAt != null) {
            return false;
        }
        explanation = result.explanation();
        generatedAt = result.generatedAt();
        return true;
    }
}
