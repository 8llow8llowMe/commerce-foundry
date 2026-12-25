package com.commercefoundry.support;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetStorePort;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetAttempt;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.LoginAttemptOutcome;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 컨텍스트 흐름 테스트용 고객 재설정 저장소 (#1879) — 한 번만 읽히는 권한과 고정 창 시도 수를 메모리로 흉내 낸다. 만료는 주입된 {@link Clock} 으로 넘긴다.
 * 실제 키 · 명령은 {@code CustomerPasswordResetRedisAdapterArgumentsTest} · {@code CustomerPasswordResetRedisAdapterTest}(Testcontainers)가 본다.
 */
public class InMemoryCustomerPasswordResetStore implements CustomerPasswordResetStorePort {

    private record StoredGrant(CustomerPasswordResetGrant grant, Instant expiresAt) {
    }

    private record Window(long count, Instant expiresAt) {
    }

    private final Map<String, StoredGrant> grants = new HashMap<>();
    private final Map<String, Window> windows = new HashMap<>();
    private final Clock clock;

    public volatile boolean unavailable;

    public InMemoryCustomerPasswordResetStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized void save(String fingerprint, CustomerPasswordResetGrant grant, Duration ttl) {
        failIfUnavailable();
        grants.put(fingerprint, new StoredGrant(grant, clock.instant().plus(ttl)));
    }

    @Override
    public synchronized Optional<CustomerPasswordResetGrant> consume(String fingerprint) {
        failIfUnavailable();
        return Optional.ofNullable(grants.remove(fingerprint)).filter(stored -> clock.instant().isBefore(stored.expiresAt())).map(StoredGrant::grant);
    }

    @Override
    public synchronized void discard(String fingerprint) {
        failIfUnavailable();
        grants.remove(fingerprint);
    }

    @Override
    public synchronized LoginAttemptOutcome record(CustomerPasswordResetAttempt attempt, String subject) {
        failIfUnavailable();
        Instant now = clock.instant();
        String keySubject = switch (attempt) {
            case REQUEST_EMAIL -> Member.canonicalEmail(subject);
            case REQUEST_GLOBAL -> "all";
            case REQUEST_CLIENT, USE_CLIENT -> subject;
        };
        Window updated = windows.compute(attempt + ":" + keySubject, (key, current) -> current == null || now.isAfter(current.expiresAt())
            ? new Window(1, now.plus(attempt.window()))
            : new Window(current.count() + 1, current.expiresAt()));
        return new LoginAttemptOutcome(updated.count(), Duration.between(now, updated.expiresAt()));
    }

    public synchronized int grantCount() {
        return grants.size();
    }

    public synchronized void clear() {
        grants.clear();
        windows.clear();
        unavailable = false;
    }

    private void failIfUnavailable() {
        if (unavailable) {
            throw new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE);
        }
    }
}
