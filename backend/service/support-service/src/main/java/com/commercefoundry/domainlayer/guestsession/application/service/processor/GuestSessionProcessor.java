package com.commercefoundry.domainlayer.guestsession.application.service.processor;

import com.commercefoundry.domainlayer.guestsession.application.exception.GuestSessionErrorCode;
import com.commercefoundry.domainlayer.guestsession.application.exception.GuestSessionException;
import com.commercefoundry.domainlayer.guestsession.application.info.GuestSessionIssuedInfo;
import com.commercefoundry.domainlayer.guestsession.application.info.GuestSessionResolvedInfo;
import com.commercefoundry.domainlayer.guestsession.application.port.out.GuestSessionCryptoPort;
import com.commercefoundry.domainlayer.guestsession.application.port.out.GuestSessionStorePort;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSession;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionToken;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import org.springframework.transaction.annotation.Propagation;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional
public class GuestSessionProcessor {
    // Fixed credential protocol, not a store-specific policy. No sliding renewal.
    private static final Duration LIFETIME = Duration.ofDays(7);
    private final GuestSessionStorePort store;
    private final GuestSessionCryptoPort crypto;
    private final SnowflakeIdGenerator ids;
    private final Clock clock;

    public GuestSessionIssuedInfo issue() {
        Instant now = now();
        String token = crypto.generate();
        if (!GuestSessionToken.isCanonical(token)) {
            throw new IllegalStateException("Guest credential generator violated its format contract");
        }
        GuestSession saved = store.saveAndFlush(new GuestSession(ids.generateId(), crypto.fingerprint(token), now.plus(LIFETIME), null, null));
        return new GuestSessionIssuedInfo(saved.id(), token, saved.expiresAt());
    }

    /** Valid only at this authentication instant; a read version does not fence concurrent revoke. */
    @Transactional(readOnly = true)
    public GuestSessionResolvedInfo resolve(String token) {
        Instant now = now();
        if (!GuestSessionToken.isCanonical(token)) {
            throw unavailable();
        }
        GuestSession session = store.findByTokenHash(crypto.fingerprint(token)).orElseThrow(GuestSessionProcessor::unavailable);
        if (!session.isActive(now)) {
            throw unavailable();
        }
        return new GuestSessionResolvedInfo(session.id(), session.expiresAt());
    }

    /** Clock is read only after lock acquisition and persistence-context refresh. */
    @Transactional(propagation = Propagation.MANDATORY)
    public GuestSessionIdentity resolveForUpdate(String token) {
        if (!GuestSessionToken.isCanonical(token)) {
            throw unavailable();
        }
        GuestSession session = store.findByTokenHashForUpdate(crypto.fingerprint(token)).orElseThrow(GuestSessionProcessor::unavailable);
        if (!session.isActive(now())) {
            throw unavailable();
        }
        return new GuestSessionIdentity(session.id(), session.expiresAt());
    }

    /** 세션 행의 짧은 NOWAIT 잠금 경합인가 — 만료 · 폐기와 달리 다시 시도할 수 있다. 다른 컨텍스트의 Facade 가 예외 타입을 알지 않게 여기서 답한다. */
    public static boolean isLockUnavailable(RuntimeException failure) {
        return failure instanceof GuestSessionException guest && guest.getErrorCode() == GuestSessionErrorCode.LOCK_UNAVAILABLE;
    }

    /** Rechecks the session bound to a trusted stream ticket while fencing concurrent revocation. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean isActiveForUpdate(long id) {
        return store.findByIdForUpdate(id).filter(session -> session.isActive(now())).isPresent();
    }

    /** 재문의 관측에 사용할 세션별 만료 또는 폐기 시각 중 이른 값을 읽는다. */
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public Map<Long, Instant> observationUntil(Set<Long> sessionIds) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        return store.findObservationWindows(sessionIds).stream().collect(Collectors.toMap(
            row -> row.sessionId(),
            row -> row.revokedAt() != null && row.revokedAt().isBefore(row.expiresAt()) ? row.revokedAt() : row.expiresAt()
        ));
    }

    /** Privileged internal operation; public authorization belongs to a future entry point. */
    public void revoke(long sessionId) {
        Instant now = now();
        GuestSession session = store.findById(sessionId).orElseThrow(GuestSessionProcessor::unavailable);
        GuestSession changed = session.revoke(now);
        if (changed != session) {
            store.saveAndFlush(changed);
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static GuestSessionException unavailable() {
        return new GuestSessionException(GuestSessionErrorCode.UNAVAILABLE);
    }
}
