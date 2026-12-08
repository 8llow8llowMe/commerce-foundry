package com.commercefoundry.domainlayer.guestsession.application.port.out;

import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSession;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface GuestSessionStorePort {
    Optional<GuestSession> findByTokenHash(String tokenHash);
    Optional<GuestSession> findByTokenHashForUpdate(String tokenHash);
    Optional<GuestSession> findByIdForUpdate(long id);
    Optional<GuestSession> findById(long id);
    List<ObservationWindowQueryResult> findObservationWindows(Set<Long> sessionIds);

    GuestSession saveAndFlush(GuestSession session);

    record ObservationWindowQueryResult(long sessionId, Instant expiresAt, Instant revokedAt) {
    }
}
