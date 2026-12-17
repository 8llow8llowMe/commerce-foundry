package com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.entity.AssistantFindingScanEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;

public interface AssistantFindingScanRepository extends JpaRepository<AssistantFindingScanEntity, String> {

    /** 종류별 스캔 행 NOWAIT 잠금. 다른 저장이 쥐고 있으면 기다리지 않고 실패한다(PostgreSQL 55P03). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "0"))
    @Query("select s from AssistantFindingScanEntity s where s.type = :type")
    Optional<AssistantFindingScanEntity> findByIdForUpdate(String type);
}
