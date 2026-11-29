package com.commercefoundry.domainlayer.order.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.ClaimRefundRecordingFailureEntity;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ClaimRefundRecordingFailureRepository extends JpaRepository<ClaimRefundRecordingFailureEntity, Long> {

    /** 횟수를 올리기 전에 잠근다 — 클레임 선점(@Version)으로 이미 한 워커뿐이지만 lease 가 지나 겹쳐도 횟수를 잃지 않게. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from ClaimRefundRecordingFailureEntity f where f.claimId = :claimId")
    Optional<ClaimRefundRecordingFailureEntity> findForUpdate(long claimId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ClaimRefundRecordingFailureEntity f where f.claimId = :claimId")
    int deleteByClaim(long claimId);

    /**
     * 운영 관측(#727) — 관측 시각까지 기준 횟수 이상 잇달아 실패했고 아직 재시도 중(다음 시각이 있는)인 클레임 수와 그 가운데 가장 이른 첫 실패 시각.
     * 한 문장이라 같은 스냅숏이다. 없으면 수 0, 시각 null.
     */
    @Query("""
        select count(f) as stuckCount, min(f.firstFailedAt) as oldestFirstFailedAt
        from ClaimRefundRecordingFailureEntity f, ClaimEntity c
        where c.id = f.claimId and c.nextAttemptAt is not null
          and f.consecutiveCount >= :threshold and f.firstFailedAt <= :observedAt
        """)
    ObservationRow observe(int threshold, Instant observedAt);

    /** {@link #observe} 결과 — 인터페이스 프로젝션. */
    interface ObservationRow {
        long getStuckCount();

        Instant getOldestFirstFailedAt();
    }
}
