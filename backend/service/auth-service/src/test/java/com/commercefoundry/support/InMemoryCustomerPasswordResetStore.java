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
import java.util.Comparator;
import java.util.EnumMap;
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

    /** Lua({@code CustomerPasswordResetRedisScripts#ADMIT})와 같다 — 모두 남았을 때만 모두 더하고, 막히면 찬 창 중 가장 긴 남은 시간이다. */
    @Override
    public synchronized Optional<Duration> admitRequest(String email, String clientSubject) {
        failIfUnavailable();
        Map<CustomerPasswordResetAttempt, String> subjects = new EnumMap<>(CustomerPasswordResetAttempt.class);
        if (clientSubject != null) {
            subjects.put(CustomerPasswordResetAttempt.REQUEST_CLIENT, clientSubject);
        }
        subjects.put(CustomerPasswordResetAttempt.REQUEST_EMAIL, Member.canonicalEmail(email));
        subjects.put(CustomerPasswordResetAttempt.REQUEST_GLOBAL, "all");
        Instant now = clock.instant();
        Optional<Duration> wait = subjects.entrySet().stream()
            .filter(entry -> countOf(entry.getKey(), entry.getValue()) >= entry.getKey().maxAttempts())
            .map(entry -> Duration.between(now, windows.get(key(entry.getKey(), entry.getValue())).expiresAt()))
            .max(Comparator.naturalOrder());
        if (wait.isEmpty()) {
            subjects.forEach(this::increment);
        }
        return wait;
    }

    @Override
    public synchronized void releaseRequestEmail(String email) {
        failIfUnavailable();
        windows.computeIfPresent(key(CustomerPasswordResetAttempt.REQUEST_EMAIL, Member.canonicalEmail(email)),
            (key, current) -> current.count() <= 1 ? null : new Window(current.count() - 1, current.expiresAt()));
    }

    @Override
    public synchronized LoginAttemptOutcome recordUse(String clientSubject) {
        failIfUnavailable();
        Window updated = increment(CustomerPasswordResetAttempt.USE_CLIENT, clientSubject);
        return new LoginAttemptOutcome(updated.count(), Duration.between(clock.instant(), updated.expiresAt()));
    }

    /** 살아 있는 창의 시도 수. 창이 없거나 끝났으면 0 이다. */
    private long countOf(CustomerPasswordResetAttempt attempt, String subject) {
        Window window = windows.get(key(attempt, subject));
        return window == null || clock.instant().isAfter(window.expiresAt()) ? 0 : window.count();
    }

    private Window increment(CustomerPasswordResetAttempt attempt, String subject) {
        Instant now = clock.instant();
        return windows.compute(key(attempt, subject), (key, current) -> current == null || now.isAfter(current.expiresAt())
            ? new Window(1, now.plus(attempt.window()))
            : new Window(current.count() + 1, current.expiresAt()));
    }

    private static String key(CustomerPasswordResetAttempt attempt, String subject) {
        return attempt + ":" + subject;
    }

    /** 이메일 창의 시도 수 — 메일을 받지 못한 요청이 이메일 한도를 쓰지 않는지 본다. */
    public synchronized long emailAttempts(String email) {
        return countOf(CustomerPasswordResetAttempt.REQUEST_EMAIL, Member.canonicalEmail(email));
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
