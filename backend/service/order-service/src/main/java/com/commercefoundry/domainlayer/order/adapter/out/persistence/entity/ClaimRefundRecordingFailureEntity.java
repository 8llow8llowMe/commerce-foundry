package com.commercefoundry.domainlayer.order.adapter.out.persistence.entity;

import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

/**
 * 클레임 환불 기록의 연속 503 {@code ORDER_036} 관측 (#727) — 클레임당 한 행. 재시도 스케줄러가 같은 클레임을 다시 보냈는데 환불 기록(tx2)이
 * 또 반영되지 못하면 횟수를 하나 올리고, 성공하거나 다른 결과가 나면 행을 지운다. 클레임 상태 · 실패 횟수 · lease 와 무관한 관측 전용 기록이다.
 *
 * <p>클레임이 다른 경로(운영자 · 고객)로 종결돼 남은 행은 관측 조회가 클레임의 다음 시각(null 이면 종결)으로 걸러 세지 않는다.
 */
@Entity
@Table(name = "claim_refund_recording_failure", comment = "클레임 환불 기록 연속 실패 관측 (503 ORDER_036, 클레임당 1행)",
    check = @CheckConstraint(name = "ck_claim_refund_recording_failure_count_positive",
        constraint = "consecutive_count >= 1 and first_failed_at <= last_failed_at"))
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ClaimRefundRecordingFailureEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(name = "claim_id", comment = "클레임 아이디 (FK: claim.id)")
    private Long claimId;

    @Column(name = "consecutive_count", nullable = false, comment = "잇단 환불 기록 실패(ORDER_036) 횟수")
    private int consecutiveCount;

    @Column(name = "first_failed_at", nullable = false, comment = "이번 연속 실패의 첫 시각")
    private Instant firstFailedAt;

    @Column(name = "last_failed_at", nullable = false, comment = "이번 연속 실패의 마지막 시각")
    private Instant lastFailedAt;

    /** 한 번 더 실패했다. 시각이 거꾸로 가면 마지막 시각은 그대로 둔다(check 를 지킨다). */
    public int increment(Instant failedAt) {
        consecutiveCount++;
        if (failedAt.isAfter(lastFailedAt)) {
            lastFailedAt = failedAt;
        }
        return consecutiveCount;
    }

    @Override
    public Long getId() {
        return claimId;
    }

    /** 생성 시각은 최초 INSERT 때 감사 리스너가 채운다 — 비어 있으면 아직 저장하지 않은 행이다. */
    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
