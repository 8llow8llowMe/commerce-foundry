package com.commercefoundry.domainlayer.guestsession.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.guestsession.adapter.out.persistence.entity.GuestSessionEntity;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GuestSessionRepository extends JpaRepository<GuestSessionEntity, Long> {
    Optional<GuestSessionEntity> findByTokenHash(String tokenHash);
    @Query("select session.id from GuestSessionEntity session where session.tokenHash = :tokenHash")
    Optional<Long> findIdByTokenHash(String tokenHash);

    @Query("""
        select session.id as sessionId, session.expiresAt as expiresAt, session.revokedAt as revokedAt
        from GuestSessionEntity session
        where session.id in :sessionIds
        """)
    List<ObservationWindow> findObservationWindows(Set<Long> sessionIds);

    interface ObservationWindow {
        long getSessionId();

        Instant getExpiresAt();

        Instant getRevokedAt();
    }
}
