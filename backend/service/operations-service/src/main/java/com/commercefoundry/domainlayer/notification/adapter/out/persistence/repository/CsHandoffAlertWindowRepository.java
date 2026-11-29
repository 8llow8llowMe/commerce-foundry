package com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.CsHandoffAlertWindowEntity;
import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/**
 * 억제 판정은 조건부 UPDATE 한 문장이다 ({@code coding-conventions.md} §9-5). bulk UPDATE 는 감사 리스너를 거치지 않아 {@code updatedAt} 을 직접 세팅한다.
 */
public interface CsHandoffAlertWindowRepository extends JpaRepository<CsHandoffAlertWindowEntity, Long> {

    /** 마지막 알림이 cutoff 이전일 때만 지금으로 바꾼다 — 바뀐 행 수가 1 이면 이번 이관을 알린다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update CsHandoffAlertWindowEntity w
           set w.lastNotifiedAt = :now, w.updatedAt = :now
         where w.conversationId = :conversationId and w.lastNotifiedAt <= :cutoff
        """)
    int claimIfOlder(Long conversationId, Instant now, Instant cutoff);
}
