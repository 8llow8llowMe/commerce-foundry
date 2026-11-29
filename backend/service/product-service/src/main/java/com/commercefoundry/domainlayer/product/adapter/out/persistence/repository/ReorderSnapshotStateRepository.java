package com.commercefoundry.domainlayer.product.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ReorderSnapshotStateEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

public interface ReorderSnapshotStateRepository extends JpaRepository<ReorderSnapshotStateEntity, String> {

    /** 기다리지 않는다(NOWAIT) — 다른 인스턴스가 재계산 중이면 바로 실패해 이번 주기를 건너뛴다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "0"))
    @Query("select state from ReorderSnapshotStateEntity state where state.name = :name")
    Optional<ReorderSnapshotStateEntity> findByNameForUpdate(String name);

    /** 잠금 안에서만 호출한다. 생성 시각을 보존하고 계산 기준 칸만 바꾼다. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ReorderSnapshotStateEntity state set state.calculatedAt = :calculatedAt, state.salesWindowDays = :salesWindowDays, "
        + "state.defaultLeadTimeDays = :defaultLeadTimeDays, state.safetyDays = :safetyDays, state.coverDays = :coverDays, "
        + "state.skuCount = :skuCount, state.updatedAt = :updatedAt where state.name = :name")
    int updateState(String name, Instant calculatedAt, int salesWindowDays, Integer defaultLeadTimeDays, int safetyDays, int coverDays, int skuCount,
        Instant updatedAt);
}
