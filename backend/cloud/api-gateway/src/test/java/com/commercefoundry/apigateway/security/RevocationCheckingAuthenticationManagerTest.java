package com.commercefoundry.apigateway.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.apigateway.security.RevocationCheckingAuthenticationManager.FailurePolicy;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.error.SecurityErrorResolver;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.authentication.ReactiveAuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class RevocationCheckingAuthenticationManagerTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String JTI = "0b7c7f5e-4c1f-4a3e-9d55-0d2a7d3f1c11";
    private static final MockServerWebExchange EXCHANGE = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/orders/4611686018427387904"));
    private static final String CORRUPTED_MESSAGE = "simulated corrupted value";
    private static final String BEARER_VALUE = "customer-bearer-value";
    private static final Instant REVOKED_AT = Instant.parse("2026-12-01T00:00:10.500Z");
    /** {@code iat} 는 초 단위다 — 폐기와 같은 초와 다음 초. */
    private static final Instant SAME_SECOND = Instant.parse("2026-12-01T00:00:10Z");
    private static final Instant NEXT_SECOND = Instant.parse("2026-12-01T00:00:11Z");

    @Test
    @DisplayName("차단되지 않은 토큰은 위임 매니저의 인증을 그대로 돌려준다")
    void passesWhenNotRevoked() {
        Authentication result = manager(jti -> Mono.just(false), FailurePolicy.FAIL_CLOSED).authenticate(bearer()).block(TIMEOUT);

        assertThat(result.getPrincipal()).isInstanceOf(MemberPrincipal.class);
    }

    @Test
    @DisplayName("차단된 토큰은 리졸버가 004 로 판정하는 예외다")
    void revokedIs004() {
        assertThat(resolve(manager(jti -> Mono.just(true), FailurePolicy.FAIL_OPEN))).isEqualTo(SecurityErrorCode.TOKEN_REVOKED);
    }

    @Test
    @DisplayName("저장소 장애는 fail-closed 면 006, fail-open 이면 통과다")
    void storageFailureFollowsPolicy() {
        AccessTokenRevocationChecker down = jti -> Mono.error(new RedisConnectionFailureException("simulated outage"));

        assertThat(resolve(manager(down, FailurePolicy.FAIL_CLOSED))).isEqualTo(SecurityErrorCode.TOKEN_VERIFICATION_UNAVAILABLE);
        assertThat(manager(down, FailurePolicy.FAIL_OPEN).authenticate(bearer()).block(TIMEOUT)).isNotNull();
    }

    @Test
    @DisplayName("조회가 멈추면 상한(CHECK_TIMEOUT) 뒤 fail-open 은 통과, fail-closed 는 006 이다 — 가상 시간")
    void hangingLookupTimesOutPerPolicy() {
        StepVerifier.withVirtualTime(() -> manager(jti -> Mono.never(), FailurePolicy.FAIL_OPEN).authenticate(bearer()))
            .expectSubscription()
            .expectNoEvent(RevocationCheckingAuthenticationManager.CHECK_TIMEOUT.minusMillis(1))
            .thenAwait(Duration.ofMillis(1))
            .assertNext(result -> assertThat(result.getPrincipal()).isInstanceOf(MemberPrincipal.class))
            .expectComplete()
            .verify(TIMEOUT);

        StepVerifier.withVirtualTime(() -> manager(jti -> Mono.never(), FailurePolicy.FAIL_CLOSED).authenticate(bearer()))
            .expectSubscription()
            .thenAwait(RevocationCheckingAuthenticationManager.CHECK_TIMEOUT)
            .expectErrorSatisfies(error -> assertThat(SecurityErrorResolver.resolve((AuthenticationException) error))
                .isEqualTo(SecurityErrorCode.TOKEN_VERIFICATION_UNAVAILABLE))
            .verify(TIMEOUT);
    }

    @Test
    @DisplayName("빈 응답도 저장소 장애로 본다 — 차단 여부를 모르면 통과로 단정하지 않는다")
    void emptyLookupIsStorageFailure() {
        assertThat(resolve(manager(jti -> Mono.empty(), FailurePolicy.FAIL_CLOSED))).isEqualTo(SecurityErrorCode.TOKEN_VERIFICATION_UNAVAILABLE);
    }

    @Test
    @DisplayName("키 규칙에 맞지 않는 jti 는 저장소 장애가 아니라 003 이다 — fail-open 이어도 통과시키지 않는다")
    void malformedJtiIs003EvenWhenFailOpen() {
        AccessTokenRevocationChecker rejectsKey = jti -> {
            throw new IllegalArgumentException("bad key");
        };

        assertThatThrownBy(() -> manager(rejectsKey, FailurePolicy.FAIL_OPEN).authenticate(bearer()).block(TIMEOUT))
            .isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    @DisplayName("관리자 토큰의 iat 가 컷오프보다 이르면 004 다 (#193)")
    void adminIssuedBeforeCutoffIs004() {
        Instant issuedAt = Instant.parse("2026-10-26T01:00:00Z");

        assertThat(resolve(adminManager(issuedAt, memberId -> Mono.just(issuedAt.plusSeconds(1)), FailurePolicy.FAIL_CLOSED)))
            .isEqualTo(SecurityErrorCode.TOKEN_REVOKED);
    }

    @Test
    @DisplayName("관리자 토큰의 iat 가 컷오프와 같거나 컷오프가 없으면 통과다")
    void adminAtOrWithoutCutoffPasses() {
        Instant issuedAt = Instant.parse("2026-10-26T01:00:01Z");

        assertThat(adminManager(issuedAt, memberId -> Mono.just(issuedAt), FailurePolicy.FAIL_CLOSED).authenticate(bearer()).block(TIMEOUT)).isNotNull();
        assertThat(adminManager(issuedAt, memberId -> Mono.empty(), FailurePolicy.FAIL_CLOSED).authenticate(bearer()).block(TIMEOUT)).isNotNull();
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"OWNER", "MANAGER", "STAFF"})
    @DisplayName("새 운영자 역할(OWNER · MANAGER · STAFF) 토큰도 iat 가 컷오프보다 이르면 004 다 — ADMIN 만 보면 로그아웃 · 비활성화 컷오프를 우회한다 (#236)")
    void operatorIssuedBeforeCutoffIs004(MemberRole role) {
        Instant issuedAt = Instant.parse("2026-10-26T01:00:00Z");
        ReactiveAuthenticationManager manager = new RevocationCheckingAuthenticationManager(
            operatorDelegate(role, issuedAt), notRevoked(memberId -> Mono.just(issuedAt.plusSeconds(1))), FailurePolicy.FAIL_CLOSED, Clock.systemUTC()
        ).forExchange(EXCHANGE);

        assertThat(resolve(manager)).isEqualTo(SecurityErrorCode.TOKEN_REVOKED);
    }

    @Test
    @DisplayName("고객 토큰은 컷오프를 조회하지 않는다")
    void customerSkipsAdminCutoff() {
        AccessTokenRevocationChecker checker = new AccessTokenRevocationChecker() {
            @Override
            public Mono<Boolean> isRevoked(String jti) {
                return Mono.just(false);
            }

            @Override
            public Mono<Instant> adminAccessCutoff(long memberId) {
                return Mono.error(new AssertionError("고객 요청이 컷오프를 조회했다"));
            }
        };

        assertThat(manager(checker, FailurePolicy.FAIL_CLOSED).authenticate(bearer()).block(TIMEOUT)).isNotNull();
    }

    @Test
    @DisplayName("관리자 토큰에 iat 가 없으면 003 이다 — fail-open 이어도 통과시키지 않는다")
    void adminWithoutIssuedAtIs003() {
        ReactiveAuthenticationManager manager = new RevocationCheckingAuthenticationManager(
            adminDelegate(null), notRevoked(memberId -> Mono.empty()), FailurePolicy.FAIL_OPEN, Clock.systemUTC()).forExchange(EXCHANGE);

        assertThatThrownBy(() -> manager.authenticate(bearer()).block(TIMEOUT)).isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    @DisplayName("관리자 컷오프 저장소 장애는 fail-closed 면 006 이다")
    void adminCutoffStorageFailureIs006() {
        AccessTokenRevocationChecker down = new AccessTokenRevocationChecker() {
            @Override
            public Mono<Boolean> isRevoked(String jti) {
                return Mono.just(false);
            }

            @Override
            public Mono<Instant> adminAccessCutoff(long memberId) {
                return Mono.error(new RedisConnectionFailureException("simulated outage"));
            }
        };

        assertThat(resolve(new RevocationCheckingAuthenticationManager(
            adminDelegate(Instant.parse("2026-10-26T01:00:00Z")), down, FailurePolicy.FAIL_CLOSED, Clock.systemUTC()).forExchange(EXCHANGE)))
            .isEqualTo(SecurityErrorCode.TOKEN_VERIFICATION_UNAVAILABLE);
    }

    @Test
    @DisplayName("fail-open warn 은 간격마다 한 번이다 — 간격 안의 나머지는 debug")
    void failOpenWarnIsRateLimited() {
        MutableClock clock = new MutableClock(Instant.parse("2026-10-18T00:00:00Z"));
        RevocationCheckingAuthenticationManager manager =
            new RevocationCheckingAuthenticationManager(delegate(), jti -> Mono.just(false), FailurePolicy.FAIL_OPEN, clock);

        assertThat(manager.claimWarnSlot()).isTrue();
        assertThat(manager.claimWarnSlot()).isFalse();
        clock.advance(RevocationCheckingAuthenticationManager.FAIL_OPEN_WARN_INTERVAL.minusMillis(1));
        assertThat(manager.claimWarnSlot()).isFalse();
        clock.advance(Duration.ofMillis(1));
        assertThat(manager.claimWarnSlot()).isTrue();
    }

    // ── 고객 폐기 시각 (#1939) ─────────────────────────────────────

    @ParameterizedTest
    @EnumSource(FailurePolicy.class)
    @DisplayName("스위치가 꺼져 있으면 고객 폐기 시각을 조회하지 않는다 — 폐기 전 토큰도 지금처럼 통과한다")
    void disabledCustomerCutoffIsNotRead(FailurePolicy policy) {
        CustomerChecker checker = new CustomerChecker(() -> Mono.just(false), memberId -> Mono.just(REVOKED_AT));

        assertThat(new RevocationCheckingAuthenticationManager(customerDelegate(SAME_SECOND), checker, policy, Clock.systemUTC(), false)
            .forExchange(EXCHANGE).authenticate(bearer()).block(TIMEOUT)).isNotNull();
        assertThat(new RevocationCheckingAuthenticationManager(customerDelegate(SAME_SECOND), checker, policy, Clock.systemUTC())
            .forExchange(EXCHANGE).authenticate(bearer()).block(TIMEOUT)).as("4인자 생성자는 꺼진 것과 같다").isNotNull();
        assertThat(checker.cutoffMemberIds).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = "CUSTOMER", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("운영자 토큰은 스위치를 켜도 고객 폐기 시각을 보지 않고 운영자 컷오프를 그대로 본다 — 같은 시각은 통과, 이르면 004")
    void operatorsKeepAdminCutoffOnly(MemberRole role) {
        CustomerChecker checker = new CustomerChecker(() -> Mono.just(false), memberId -> Mono.just(REVOKED_AT)) {
            @Override
            public Mono<Instant> adminAccessCutoff(long memberId) {
                return Mono.just(NEXT_SECOND);
            }
        };

        assertThat(enabledManager(operatorDelegate(role, NEXT_SECOND), checker, FailurePolicy.FAIL_CLOSED).authenticate(bearer()).block(TIMEOUT)).isNotNull();
        assertThat(resolve(enabledManager(operatorDelegate(role, SAME_SECOND), checker, FailurePolicy.FAIL_CLOSED))).isEqualTo(SecurityErrorCode.TOKEN_REVOKED);
        assertThat(checker.cutoffMemberIds).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {
        "2026-12-01T00:00:09Z, 2026-12-01T00:00:10.500Z, false",
        "2026-12-01T00:00:10Z, 2026-12-01T00:00:10.500Z, false",
        "2026-12-01T00:00:10Z, 2026-12-01T00:00:10Z, false",
        "2026-12-01T00:00:11Z, 2026-12-01T00:00:10.500Z, true",
        "null, 2026-12-01T00:00:10.500Z, false",
        "2026-12-01T00:00:09Z, null, true",
        "null, null, true"
    })
    @DisplayName("고객 토큰은 iat 가 폐기 시각보다 늦거나 폐기한 적이 없을 때만 통과한다 — 같은 초 · iat 없음은 004, 두 정책이 같다")
    void customerCutoffDecision(Instant issuedAt, Instant revokedAt, boolean passes) {
        for (FailurePolicy policy : FailurePolicy.values()) {
            CustomerChecker checker = new CustomerChecker(() -> Mono.just(false), memberId -> Mono.justOrEmpty(revokedAt));
            ReactiveAuthenticationManager manager = enabledManager(customerDelegate(issuedAt), checker, policy);

            if (passes) {
                assertThat(manager.authenticate(bearer()).block(TIMEOUT)).as(policy.name()).isNotNull();
            } else {
                assertThat(resolve(manager)).as(policy.name()).isEqualTo(SecurityErrorCode.TOKEN_REVOKED);
            }
        }
    }

    @Test
    @DisplayName("토큰 주인의 폐기 시각만 본다 — 다른 회원을 폐기해도 통과한다")
    void otherMembersCutoffIsIgnored() {
        CustomerChecker checker = new CustomerChecker(
            () -> Mono.just(false), memberId -> memberId == TestTokens.MEMBER_ID ? Mono.empty() : Mono.just(REVOKED_AT));

        assertThat(enabledManager(customerDelegate(SAME_SECOND), checker, FailurePolicy.FAIL_CLOSED).authenticate(bearer()).block(TIMEOUT)).isNotNull();
        assertThat(checker.cutoffMemberIds).containsExactly(TestTokens.MEMBER_ID);
    }

    @ParameterizedTest
    @EnumSource(FailurePolicy.class)
    @DisplayName("차단 목록에 있으면 폐기 시각이 없든 손상됐든 004 다")
    void denylistedWinsOverCutoffResult(FailurePolicy policy) {
        for (LongFunction<Mono<Instant>> cutoff : List.<LongFunction<Mono<Instant>>>of(memberId -> Mono.empty(), memberId -> corrupted())) {
            CustomerChecker checker = new CustomerChecker(() -> Mono.just(true), cutoff);

            assertThat(resolve(enabledManager(customerDelegate(NEXT_SECOND), checker, policy))).isEqualTo(SecurityErrorCode.TOKEN_REVOKED);
        }
    }

    @Test
    @DisplayName("폐기 시각 조회가 먼저 실패해도 차단 목록 조회를 취소하지 않는다 — 늦게 온 차단(004)을 그대로 따른다")
    void cutoffFailureDoesNotCancelDenylistLookup() {
        StepVerifier.withVirtualTime(() -> enabledManager(
                customerDelegate(NEXT_SECOND), new CustomerChecker(() -> Mono.delay(Duration.ofSeconds(1)).thenReturn(true), memberId -> corrupted()), FailurePolicy.FAIL_OPEN)
                .authenticate(bearer()))
            .expectSubscription()
            .thenAwait(Duration.ofSeconds(1))
            .expectErrorSatisfies(error -> assertThat(SecurityErrorResolver.resolve((AuthenticationException) error)).isEqualTo(SecurityErrorCode.TOKEN_REVOKED))
            .verify(TIMEOUT);
    }

    @Test
    @DisplayName("키 규칙에 맞지 않는 jti 는 폐기 시각과 상관없이 003 이다")
    void malformedJtiIs003WithCustomerCutoff() {
        CustomerChecker checker = new CustomerChecker(() -> {
            throw new IllegalArgumentException("bad key");
        }, memberId -> Mono.just(REVOKED_AT));

        assertThatThrownBy(() -> enabledManager(customerDelegate(SAME_SECOND), checker, FailurePolicy.FAIL_OPEN).authenticate(bearer()).block(TIMEOUT))
            .isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    @DisplayName("차단 목록을 못 읽으면 fail-closed 는 006 이고, fail-open 은 폐기 시각을 이어서 본다 — 폐기 전 토큰은 004")
    void denylistFailureStillChecksCutoffWhenFailOpen() {
        for (Supplier<Mono<Boolean>> down : List.<Supplier<Mono<Boolean>>>of(() -> Mono.error(new RedisConnectionFailureException("simulated outage")), Mono::empty)) {
            CustomerChecker checker = new CustomerChecker(down, memberId -> Mono.just(REVOKED_AT));

            assertThat(resolve(enabledManager(customerDelegate(SAME_SECOND), checker, FailurePolicy.FAIL_CLOSED)))
                .isEqualTo(SecurityErrorCode.TOKEN_VERIFICATION_UNAVAILABLE);
            assertThat(resolve(enabledManager(customerDelegate(SAME_SECOND), checker, FailurePolicy.FAIL_OPEN))).isEqualTo(SecurityErrorCode.TOKEN_REVOKED);
            assertThat(enabledManager(customerDelegate(NEXT_SECOND), checker, FailurePolicy.FAIL_OPEN).authenticate(bearer()).block(TIMEOUT)).isNotNull();
        }
    }

    @Test
    @DisplayName("폐기 시각을 못 읽으면(손상 · Redis 오류 · 동기 예외) fail-open 은 통과, fail-closed 는 006 이다")
    void cutoffFailureFollowsPolicy() {
        for (LongFunction<Mono<Instant>> failing : List.<LongFunction<Mono<Instant>>>of(
            memberId -> corrupted(),
            memberId -> Mono.error(new RedisConnectionFailureException("simulated outage")),
            memberId -> {
                throw new IllegalStateException("simulated synchronous failure");
            }
        )) {
            CustomerChecker checker = new CustomerChecker(() -> Mono.just(false), failing);

            assertThat(enabledManager(customerDelegate(SAME_SECOND), checker, FailurePolicy.FAIL_OPEN).authenticate(bearer()).block(TIMEOUT)).isNotNull();
            assertThat(resolve(enabledManager(customerDelegate(SAME_SECOND), checker, FailurePolicy.FAIL_CLOSED)))
                .isEqualTo(SecurityErrorCode.TOKEN_VERIFICATION_UNAVAILABLE);
        }
    }

    @Test
    @DisplayName("차단 목록 조회가 끝나기 전에 폐기 시각 조회를 시작한다 — 이어서 하지 않는다")
    void bothLookupsStartTogether() {
        List<String> subscribed = new CopyOnWriteArrayList<>();
        CustomerChecker checker = new CustomerChecker(
            () -> Mono.<Boolean>never().doOnSubscribe(ignored -> subscribed.add("denylist")),
            memberId -> Mono.<Instant>never().doOnSubscribe(ignored -> subscribed.add("cutoff")));

        enabledManager(customerDelegate(NEXT_SECOND), checker, FailurePolicy.FAIL_OPEN).authenticate(bearer()).subscribe().dispose();

        assertThat(subscribed).containsExactly("denylist", "cutoff");
    }

    @Test
    @DisplayName("두 조회가 모두 멈춰도 상한(CHECK_TIMEOUT)은 한 번이다 — fail-open 은 통과, fail-closed 는 006, 가상 시간")
    void bothHangingLookupsShareOneTimeout() {
        StepVerifier.withVirtualTime(() -> enabledManager(customerDelegate(NEXT_SECOND), hanging(), FailurePolicy.FAIL_OPEN).authenticate(bearer()))
            .expectSubscription()
            .expectNoEvent(RevocationCheckingAuthenticationManager.CHECK_TIMEOUT.minusMillis(1))
            .thenAwait(Duration.ofMillis(1))
            .assertNext(result -> assertThat(result.getPrincipal()).isInstanceOf(MemberPrincipal.class))
            .expectComplete()
            .verify(TIMEOUT);

        StepVerifier.withVirtualTime(() -> enabledManager(customerDelegate(NEXT_SECOND), hanging(), FailurePolicy.FAIL_CLOSED).authenticate(bearer()))
            .expectSubscription()
            .thenAwait(RevocationCheckingAuthenticationManager.CHECK_TIMEOUT)
            .expectErrorSatisfies(error -> assertThat(SecurityErrorResolver.resolve((AuthenticationException) error))
                .isEqualTo(SecurityErrorCode.TOKEN_VERIFICATION_UNAVAILABLE))
            .verify(TIMEOUT);
    }

    @Test
    @DisplayName("손상된 폐기 시각으로 통과시키면 memberId 를 warn 으로 남기고 간격 안에서는 debug 다 — 토큰 · 예외 메시지(저장된 값)는 남기지 않는다")
    void corruptedCutoffWarnIsRateLimited() {
        CustomerChecker checker = new CustomerChecker(() -> Mono.just(false), memberId -> corrupted());
        ReactiveAuthenticationManager manager = enabledManager(customerDelegate(SAME_SECOND), checker, FailurePolicy.FAIL_OPEN);

        List<ILoggingEvent> events = captureLogs(() -> {
            manager.authenticate(new BearerTokenAuthenticationToken(BEARER_VALUE)).block(TIMEOUT);
            manager.authenticate(new BearerTokenAuthenticationToken(BEARER_VALUE)).block(TIMEOUT);
        });

        assertThat(events).extracting(ILoggingEvent::getLevel).containsExactly(Level.WARN, Level.DEBUG);
        assertThat(events).allSatisfy(event -> assertThat(event.getFormattedMessage())
            .contains("customer access cutoff unavailable", "memberId=" + TestTokens.MEMBER_ID, "path=/api/v1/orders/…", "reason=IllegalArgumentException")
            .doesNotContain(CORRUPTED_MESSAGE, BEARER_VALUE));
        assertThat(events).allSatisfy(event -> assertThat(event.getThrowableProxy()).isNull());
    }

    @Test
    @DisplayName("한 요청에서 두 조회가 모두 실패해도 warn 은 하나다. 폐기 전으로 거절한 요청은 통과 로그를 남기지 않는다")
    void bothFailuresShareOneWarn() {
        Supplier<Mono<Boolean>> down = () -> Mono.error(new RedisConnectionFailureException("simulated outage"));
        ReactiveAuthenticationManager bothDown = enabledManager(customerDelegate(NEXT_SECOND),
            new CustomerChecker(down, memberId -> Mono.error(new RedisConnectionFailureException("simulated outage"))), FailurePolicy.FAIL_OPEN);
        ReactiveAuthenticationManager rejected = enabledManager(
            customerDelegate(SAME_SECOND), new CustomerChecker(down, memberId -> Mono.just(REVOKED_AT)), FailurePolicy.FAIL_OPEN);

        assertThat(captureLogs(() -> bothDown.authenticate(bearer()).block(TIMEOUT)))
            .extracting(ILoggingEvent::getLevel).containsExactly(Level.WARN, Level.DEBUG);
        assertThat(captureLogs(() -> assertThat(resolve(rejected)).isEqualTo(SecurityErrorCode.TOKEN_REVOKED))).isEmpty();
    }

    private static ReactiveAuthenticationManager enabledManager(ReactiveAuthenticationManager delegate, AccessTokenRevocationChecker checker, FailurePolicy policy) {
        return new RevocationCheckingAuthenticationManager(delegate, checker, policy, Clock.systemUTC(), true).forExchange(EXCHANGE);
    }

    private static ReactiveAuthenticationManager customerDelegate(Instant issuedAt) {
        return operatorDelegate(MemberRole.CUSTOMER, issuedAt);
    }

    private static CustomerChecker hanging() {
        return new CustomerChecker(Mono::never, memberId -> Mono.never());
    }

    private static Mono<Instant> corrupted() {
        return Mono.error(new IllegalArgumentException(CORRUPTED_MESSAGE));
    }

    private static List<ILoggingEvent> captureLogs(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(RevocationCheckingAuthenticationManager.class);
        Level before = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.setLevel(Level.DEBUG);
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(before);
        }
        return List.copyOf(appender.list);
    }

    /** 고객 토큰의 두 조회를 따로 정하고, 폐기 시각을 물은 회원을 기록하는 조회기. */
    private static class CustomerChecker implements AccessTokenRevocationChecker {

        private final Supplier<Mono<Boolean>> denylist;
        private final LongFunction<Mono<Instant>> cutoff;
        private final List<Long> cutoffMemberIds = new CopyOnWriteArrayList<>();

        CustomerChecker(Supplier<Mono<Boolean>> denylist, LongFunction<Mono<Instant>> cutoff) {
            this.denylist = denylist;
            this.cutoff = cutoff;
        }

        @Override
        public Mono<Boolean> isRevoked(String jti) {
            return denylist.get();
        }

        @Override
        public Mono<Instant> customerAccessCutoff(long memberId) {
            cutoffMemberIds.add(memberId);
            return cutoff.apply(memberId);
        }
    }

    private static ReactiveAuthenticationManager manager(AccessTokenRevocationChecker checker, FailurePolicy policy) {
        return new RevocationCheckingAuthenticationManager(delegate(), checker, policy, Clock.systemUTC()).forExchange(EXCHANGE);
    }

    private static ReactiveAuthenticationManager adminManager(Instant issuedAt, java.util.function.LongFunction<Mono<Instant>> cutoff, FailurePolicy policy) {
        return new RevocationCheckingAuthenticationManager(adminDelegate(issuedAt), notRevoked(cutoff), policy, Clock.systemUTC()).forExchange(EXCHANGE);
    }

    private static AccessTokenRevocationChecker notRevoked(java.util.function.LongFunction<Mono<Instant>> cutoff) {
        return new AccessTokenRevocationChecker() {
            @Override
            public Mono<Boolean> isRevoked(String jti) {
                return Mono.just(false);
            }

            @Override
            public Mono<Instant> adminAccessCutoff(long memberId) {
                return cutoff.apply(memberId);
            }
        };
    }

    private static ReactiveAuthenticationManager adminDelegate(Instant issuedAt) {
        return operatorDelegate(MemberRole.ADMIN, issuedAt);
    }

    private static ReactiveAuthenticationManager operatorDelegate(MemberRole role, Instant issuedAt) {
        MemberPrincipal principal = new MemberPrincipal(TestTokens.MEMBER_ID, role, JTI, issuedAt);
        return authentication -> Mono.just(UsernamePasswordAuthenticationToken.authenticated(
            principal, null, List.of(new SimpleGrantedAuthority(role.authority()))));
    }

    /** 서명 · 만료 검증을 통과했다고 치는 위임 매니저. */
    private static ReactiveAuthenticationManager delegate() {
        MemberPrincipal principal = new MemberPrincipal(4611686018427387904L, MemberRole.CUSTOMER, JTI, null);
        return authentication -> Mono.just(UsernamePasswordAuthenticationToken.authenticated(
            principal, null, List.of(new SimpleGrantedAuthority(MemberRole.CUSTOMER.authority()))));
    }

    private static Authentication bearer() {
        return new BearerTokenAuthenticationToken("token");
    }

    private static SecurityErrorCode resolve(ReactiveAuthenticationManager manager) {
        try {
            manager.authenticate(bearer()).block(TIMEOUT);
        } catch (AuthenticationException rejected) {
            return SecurityErrorResolver.resolve(rejected);
        }
        throw new AssertionError("인증이 거부되지 않았다");
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
