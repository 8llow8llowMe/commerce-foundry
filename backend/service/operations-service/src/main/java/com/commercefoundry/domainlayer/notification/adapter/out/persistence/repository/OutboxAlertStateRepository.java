package com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.OutboxAlertStateEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

public interface OutboxAlertStateRepository extends JpaRepository<OutboxAlertStateEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "0"))
    @Query("select s from OutboxAlertStateEntity s where s.source = :source")
    Optional<OutboxAlertStateEntity> findLocked(String source);

    /** 결제 outbox 원천(#477 A3b) — 기존 호출부 호환. */
    default Optional<OutboxAlertStateEntity> findLocked() {
        return findLocked("PAYMENT");
    }
}
