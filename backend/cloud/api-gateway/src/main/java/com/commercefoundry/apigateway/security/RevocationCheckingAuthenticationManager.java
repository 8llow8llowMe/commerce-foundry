package com.commercefoundry.apigateway.security;

import com.commercefoundry.common.log.LogPathMask;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.token.revocation.RefreshMemberCutoffKeys;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.ReactiveAuthenticationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 서명 · 만료 검증(위임 매니저)을 통과한 토큰이 로그아웃으로 차단됐는지 본다 ({@code security-guide.md} §7).
 *
 * <ul>
 *   <li>차단됨 → {@code OAuth2AuthenticationException(SECURITY_004)} — 리졸버가 원인 사슬의 004 를 따른다 (§4-1)</li>
 *   <li>차단 목록 저장소 오류 · 타임아웃 → {@link FailurePolicy} 대로. 어드민 경로는 fail-closed(006, 503),
 *       그 밖은 fail-open(통과) — 사용자 확정 결정 (#4 결정 2)</li>
 *   <li>고객 토큰은 스위치({@code gateway.customer-access-cutoff.enabled}, 기본 끔)를 켰을 때만 회원 폐기 시각도 본다 (#1939). 폐기 전에 발급했으면 004,
 *       읽지 못하면 같은 {@link FailurePolicy} 대로다</li>
 * </ul>
 *
 * <p>validator 에 넣지 않는다 — validator 의 오류는 {@code JwtValidationException} 안에 들어가 003 이 된다.
 * 디코더 · 변환기는 두 정책이 같은 인스턴스를 나눠 쓴다. 요청마다 새로 만드는 것은 경로 로그용 람다 하나뿐이다.
 */
@Slf4j
public final class RevocationCheckingAuthenticationManager {

    /**
     * 차단 목록 조회의 상한. Lettuce 명령 타임아웃({@code spring.data.redis.timeout}, 1s)이 먼저 끊는다.
     * 이 값은 그 설정이 빠지거나 커졌을 때 요청이 붙잡히지 않게 하는 뒤쪽 방어다.
     */
    static final Duration CHECK_TIMEOUT = Duration.ofSeconds(2);

    /**
     * fail-open 통과 로그의 warn 간격. 장애 동안 토큰이 붙은 요청마다 warn 을 쓰면 로그가 폭주한다 —
     * 간격마다 한 번만 warn 으로 알리고 나머지는 debug 로 둔다. 장애가 계속된다는 신호는 warn 이 간격마다 이어지는 것으로 충분하다.
     */
    static final Duration FAIL_OPEN_WARN_INTERVAL = Duration.ofMinutes(1);

    public enum FailurePolicy {
        /** 저장소 장애 시 통과시킨다. 장애 동안 로그아웃하거나 폐기한 access 토큰은 만료까지 유효하다 — {@code access-token-ttl} + {@code clock-skew} (기본 31분, 상한 61분). */
        FAIL_OPEN,
        /** 저장소 장애 시 503({@code SECURITY_006})으로 끊는다. */
        FAIL_CLOSED
    }

    private final ReactiveAuthenticationManager tokenAuthenticationManager;
    private final AccessTokenRevocationChecker revocationChecker;
    private final FailurePolicy failurePolicy;
    private final Clock clock;
    private final boolean customerCutoffEnabled;
    private final AtomicLong nextWarnAtMillis = new AtomicLong(Long.MIN_VALUE);

    /** 고객 폐기 시각을 보지 않는 매니저 — 스위치가 꺼진 기본값과 같다. */
    public RevocationCheckingAuthenticationManager(
        ReactiveAuthenticationManager tokenAuthenticationManager, AccessTokenRevocationChecker revocationChecker, FailurePolicy failurePolicy, Clock clock
    ) {
        this(tokenAuthenticationManager, revocationChecker, failurePolicy, clock, false);
    }

    /** @param customerCutoffEnabled 고객 토큰을 회원 폐기 시각으로도 막을지 (#1939) */
    public RevocationCheckingAuthenticationManager(
        ReactiveAuthenticationManager tokenAuthenticationManager, AccessTokenRevocationChecker revocationChecker, FailurePolicy failurePolicy, Clock clock,
        boolean customerCutoffEnabled
    ) {
        this.tokenAuthenticationManager = tokenAuthenticationManager;
        this.revocationChecker = revocationChecker;
        this.failurePolicy = failurePolicy;
        this.clock = clock;
        this.customerCutoffEnabled = customerCutoffEnabled;
    }

    /** 이 요청의 매니저. 거부 · 통과 로그에 이 요청의 메서드 · 마스킹 경로를 남긴다. */
    public ReactiveAuthenticationManager forExchange(ServerWebExchange exchange) {
        return authentication -> tokenAuthenticationManager.authenticate(authentication)
            .flatMap(authenticated -> rejectIfRevoked(authenticated, exchange));
    }

    private Mono<Authentication> rejectIfRevoked(Authentication authenticated, ServerWebExchange exchange) {
        if (!(authenticated.getPrincipal() instanceof MemberPrincipal member)) {
            // MemberJwtAuthenticationConverter 가 항상 MemberPrincipal 을 만든다. 어긋나면 통과시키지 않는다
            return Mono.error(new InvalidBearerTokenException("access token principal is not a member"));
        }
        // 꺼져 있거나 운영자면 아래 흐름 그대로다 — Redis 명령이 늘지 않는다
        if (customerCutoffEnabled && !member.role().isOperator()) {
            return rejectIfCustomerRevoked(authenticated, member, exchange);
        }
        String jti = member.tokenId();
        return lookup(jti)
            .single()
            .timeout(CHECK_TIMEOUT)
            .onErrorResume(failure -> !(failure instanceof AuthenticationException), failure -> onStorageFailure(jti, exchange, failure))
            .flatMap(revoked -> revoked
                ? Mono.error(revokedToken())
                : rejectIfAdminCutoff(authenticated, member, exchange));
    }

    /**
     * 운영자 역할({@link MemberRole#isOperator()} — ADMIN · OWNER · MANAGER · STAFF)만 컷오프를 본다 (#193 · #236). 고객 요청에 Redis 를 한 번 더 치지 않는다.
     * ADMIN 만 보면 새 운영자 역할 토큰이 로그아웃 · 비활성화 컷오프를 우회한다. 발급 시각이 없으면 잘못된 토큰(003)이다.
     */
    private Mono<Authentication> rejectIfAdminCutoff(Authentication authenticated, MemberPrincipal member, ServerWebExchange exchange) {
        if (!member.role().isOperator()) {
            return Mono.just(authenticated);
        }
        if (member.issuedAt() == null) {
            return Mono.error(new InvalidBearerTokenException("admin access token has no issued-at"));
        }
        return revocationChecker.adminAccessCutoff(member.memberId())
            .timeout(CHECK_TIMEOUT)
            .map(cutoff -> member.issuedAt().isBefore(cutoff))
            .defaultIfEmpty(false)
            .onErrorResume(failure -> !(failure instanceof AuthenticationException), failure -> onStorageFailure(member.tokenId(), exchange, failure))
            .flatMap(revoked -> revoked ? Mono.error(revokedToken()) : Mono.just(authenticated));
    }

    /**
     * 고객 토큰을 차단 목록과 회원 폐기 시각으로 함께 본다 (#1939). 고객 요청 전부가 지나는 길이라 두 조회를 동시에 내보낸다 — 이어서 하면 저장소가 멈췄을 때
     * 기다리는 상한({@link #CHECK_TIMEOUT})이 두 번 쌓인다. 두 조회의 실패는 값으로 받아 한쪽 실패가 다른 쪽 조회를 취소하거나 결과를 덮지 않게 한다.
     */
    private Mono<Authentication> rejectIfCustomerRevoked(Authentication authenticated, MemberPrincipal member, ServerWebExchange exchange) {
        // 형식이 틀린 jti(003)만 오류로 남겨 바로 끝낸다
        Mono<Lookup<Boolean>> denylist = lookup(member.tokenId())
            .single()
            .timeout(CHECK_TIMEOUT)
            .map(Lookup::found)
            .onErrorResume(failure -> !(failure instanceof AuthenticationException), failure -> Mono.just(Lookup.failed(failure)));
        // 폐기한 적 없음(empty)도 값으로 바꾼다 — 한쪽이 비면 zip 전체가 빈다
        Mono<Lookup<Optional<Instant>>> cutoff = Mono.defer(() -> revocationChecker.customerAccessCutoff(member.memberId()))
            .map(Optional::of)
            .defaultIfEmpty(Optional.empty())
            .timeout(CHECK_TIMEOUT)
            .map(Lookup::found)
            .onErrorResume(failure -> Mono.just(Lookup.failed(failure)));
        return Mono.zip(denylist, cutoff)
            .flatMap(lookups -> decideCustomer(authenticated, member, exchange, lookups.getT1(), lookups.getT2()));
    }

    /** 확인된 차단(004)이 장애보다 앞선다. 다만 fail-closed 에서 차단 목록을 못 읽었으면 폐기 시각을 보지 않고 006 이다 — 스위치를 끈 것과 같은 응답이다. */
    private Mono<Authentication> decideCustomer(
        Authentication authenticated, MemberPrincipal member, ServerWebExchange exchange, Lookup<Boolean> denylist, Lookup<Optional<Instant>> cutoff
    ) {
        if (denylist.isFailed() && failurePolicy == FailurePolicy.FAIL_CLOSED) {
            return Mono.error(verificationUnavailable(denylist.failure()));
        }
        boolean denylisted = !denylist.isFailed() && denylist.value();
        boolean issuedBeforeRevocation = !cutoff.isFailed()
            && cutoff.value().filter(revokedAt -> RefreshMemberCutoffKeys.isIssuedBeforeRevocation(member.issuedAt(), revokedAt)).isPresent();
        if (denylisted || issuedBeforeRevocation) {
            return Mono.error(revokedToken());
        }
        if (cutoff.isFailed() && failurePolicy == FailurePolicy.FAIL_CLOSED) {
            return Mono.error(verificationUnavailable(cutoff.failure()));
        }
        // 통과가 정해진 뒤에 남긴다. 둘 다 실패해도 warn 자리는 하나라 나머지는 debug 다
        if (denylist.isFailed()) {
            logFailOpen(member.tokenId(), exchange, denylist.failure());
        }
        if (cutoff.isFailed()) {
            logCutoffFailOpen(member, exchange, cutoff.failure());
        }
        return Mono.just(authenticated);
    }

    private static OAuth2AuthenticationException revokedToken() {
        return new OAuth2AuthenticationException(new OAuth2Error(SecurityErrorCode.TOKEN_REVOKED.getCode()));
    }

    private static OAuth2AuthenticationException verificationUnavailable(Throwable failure) {
        return new OAuth2AuthenticationException(new OAuth2Error(SecurityErrorCode.TOKEN_VERIFICATION_UNAVAILABLE.getCode()), failure);
    }

    /** 키 규칙에 맞지 않는 jti 는 저장소 장애가 아니라 잘못된 토큰(003)이다 — fail-open 으로 통과시키지 않는다. */
    private Mono<Boolean> lookup(String jti) {
        try {
            return revocationChecker.isRevoked(jti);
        } catch (IllegalArgumentException malformed) {
            return Mono.error(new InvalidBearerTokenException("access token id is malformed", malformed));
        } catch (RuntimeException failure) {
            return Mono.error(failure);
        }
    }

    private Mono<Boolean> onStorageFailure(String jti, ServerWebExchange exchange, Throwable failure) {
        if (failurePolicy == FailurePolicy.FAIL_CLOSED) {
            // 응답 로그(006, warn)는 진입점이 남긴다
            return Mono.error(verificationUnavailable(failure));
        }
        logFailOpen(jti, exchange, failure);
        return Mono.just(false);
    }

    /** 토큰 원문 · 예외 메시지는 남기지 않는다 — jti · 마스킹 경로 · 예외 타입만. */
    private void logFailOpen(String jti, ServerWebExchange exchange, Throwable failure) {
        String method = exchange.getRequest().getMethod().name();
        String path = LogPathMask.mask(exchange.getRequest().getPath().value());
        String reason = failure.getClass().getSimpleName();
        if (claimWarnSlot()) {
            log.warn("revocation list unavailable, token passed (fail-open). jti={}, method={}, path={}, reason={}, nextWarnIn={}",
                jti, method, path, reason, FAIL_OPEN_WARN_INTERVAL);
        } else {
            log.debug("revocation list unavailable, token passed (fail-open). jti={}, method={}, path={}, reason={}", jti, method, path, reason);
        }
    }

    /**
     * 폐기 시각을 읽지 못해 통과시킨 고객 요청. 값이 손상된 것(reason=IllegalArgumentException)이면 운영자가 키를 찾을 수 있게 memberId 를 남긴다 — 저장된 값은 남기지 않는다.
     */
    private void logCutoffFailOpen(MemberPrincipal member, ServerWebExchange exchange, Throwable failure) {
        String method = exchange.getRequest().getMethod().name();
        String path = LogPathMask.mask(exchange.getRequest().getPath().value());
        String reason = failure.getClass().getSimpleName();
        if (claimWarnSlot()) {
            log.warn("customer access cutoff unavailable, token passed (fail-open). memberId={}, jti={}, method={}, path={}, reason={}, nextWarnIn={}",
                member.memberId(), member.tokenId(), method, path, reason, FAIL_OPEN_WARN_INTERVAL);
        } else {
            log.debug("customer access cutoff unavailable, token passed (fail-open). memberId={}, jti={}, method={}, path={}, reason={}",
                member.memberId(), member.tokenId(), method, path, reason);
        }
    }

    /** 간격마다 한 요청만 warn 자리를 얻는다. 동시에 들어온 요청은 CAS 로 하나만 이긴다. */
    boolean claimWarnSlot() {
        long now = clock.millis();
        long next = nextWarnAtMillis.get();
        return now >= next && nextWarnAtMillis.compareAndSet(next, now + FAIL_OPEN_WARN_INTERVAL.toMillis());
    }

    /** 조회 하나의 결과 — 값이거나 실패다. */
    private record Lookup<T>(T value, Throwable failure) {

        static <T> Lookup<T> found(T value) {
            return new Lookup<>(value, null);
        }

        static <T> Lookup<T> failed(Throwable failure) {
            return new Lookup<>(null, failure);
        }

        boolean isFailed() {
            return failure != null;
        }
    }
}
