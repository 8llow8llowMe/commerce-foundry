package com.commercefoundry.apigateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.apigateway.GatewayIntegrationTest;
import com.commercefoundry.apigateway.properties.GatewayCustomerAccessCutoffProperties;
import com.commercefoundry.apigateway.ratelimit.UpstreamHeaderRecorder;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.error.SecurityErrorEnvelope;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestKeys;
import com.commercefoundry.security.support.TestTokens;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * 고객 폐기 시각 스위치를 켠 게이트웨이 (#1939, {@code security-guide.md} §7) — 실제 서버 + 실제 디코더로 상태 · 봉투 · 하류 도달을 본다.
 * 판정 표는 {@link RevocationCheckingAuthenticationManagerTest}, 꺼진 기본값의 체인은 {@link GatewaySecurityTest} 가 본다.
 */
@GatewayIntegrationTest
@TestPropertySource(properties = "gateway.customer-access-cutoff.enabled=true")
@Import(GatewayCustomerAccessCutoffTest.StubCutoffConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GatewayCustomerAccessCutoffTest {

    private static final String PUBLIC_PATH = "/api/v1/products/1";
    private static final String CUSTOMER_PATH = "/api/v1/orders/1";
    private static final String ADMIN_PATH = "/api/v1/admin/orders/1";
    private static final String INVALID_TOKEN = "Bearer error=\"invalid_token\"";
    private static final long OTHER_MEMBER_ID = TestTokens.MEMBER_ID + 1;
    private static final UpstreamHeaderRecorder UPSTREAM = new UpstreamHeaderRecorder();

    @Autowired
    private WebTestClient webTestClient;

    @Autowired
    private StubCutoffChecker cutoffChecker;

    @Autowired
    private JsonMapper jsonMapper;

    @DynamicPropertySource
    static void registerServiceInstances(DynamicPropertyRegistry registry) {
        UPSTREAM.register(registry);
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop();
    }

    @BeforeEach
    void reset() {
        UPSTREAM.clear();
        cutoffChecker.reset();
    }

    @ParameterizedTest
    @ValueSource(strings = {PUBLIC_PATH, CUSTOMER_PATH, ADMIN_PATH})
    @DisplayName("폐기 전에 발급한 고객 토큰은 공개 경로에서도 401 + SECURITY_004 이고 하류에 닿지 않는다")
    void tokenIssuedBeforeRevocationIsRejected(String path) {
        Instant now = Instant.now();
        cutoffChecker.revokeAll(TestTokens.MEMBER_ID, now.minusSeconds(60));

        assertRejected(get(path, token(MemberRole.CUSTOMER, TestTokens.MEMBER_ID, now.minusSeconds(120))), SecurityErrorCode.TOKEN_REVOKED, INVALID_TOKEN);
    }

    @Test
    @DisplayName("폐기한 뒤 다시 로그인한 토큰과 다른 회원의 토큰은 통과한다")
    void newLoginAndOtherMemberPass() {
        Instant now = Instant.now();
        cutoffChecker.revokeAll(TestTokens.MEMBER_ID, now.minusSeconds(60));

        get(CUSTOMER_PATH, token(MemberRole.CUSTOMER, TestTokens.MEMBER_ID, now)).expectStatus().isOk();
        get(CUSTOMER_PATH, token(MemberRole.CUSTOMER, OTHER_MEMBER_ID, now.minusSeconds(120))).expectStatus().isOk();

        assertThat(UPSTREAM.requestCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("폐기 시각 장애 시 고객 경로는 통과하고(fail-open) 어드민 경로는 503 + SECURITY_006 봉투다(fail-closed)")
    void cutoffFailureFollowsPath() {
        cutoffChecker.failWith(new RedisConnectionFailureException("simulated outage"));
        String customerToken = token(MemberRole.CUSTOMER, TestTokens.MEMBER_ID, Instant.now());

        assertRejected(get(ADMIN_PATH, customerToken), SecurityErrorCode.TOKEN_VERIFICATION_UNAVAILABLE, null);
        get(CUSTOMER_PATH, customerToken).expectStatus().isOk();

        assertThat(UPSTREAM.requestCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("운영자 토큰은 고객 폐기 시각을 묻지 않는다 — 장애여도 어드민 경로를 지난다")
    void operatorIsNotAffected() {
        cutoffChecker.failWith(new RedisConnectionFailureException("simulated outage"));

        get(ADMIN_PATH, token(MemberRole.ADMIN, TestTokens.MEMBER_ID, Instant.now())).expectStatus().isOk();

        assertThat(cutoffChecker.askedMemberIds()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("프로퍼티 값이 두 정책의 매니저까지 전해진다 — 꺼져 있으면 묻지 않고 통과, 켜져 있으면 묻고 거절한다")
    void switchReachesBothManagers(boolean enabled) {
        StubCutoffChecker checker = new StubCutoffChecker();
        checker.revokeAll(TestTokens.MEMBER_ID, Instant.now());
        GatewayAuthenticationManagerResolver resolver = new GatewaySecurityConfig()
            .gatewayAuthenticationManagerResolver(TestTokens.verification(), checker, new GatewayCustomerAccessCutoffProperties(enabled));
        String issuedBefore = token(MemberRole.CUSTOMER, TestTokens.MEMBER_ID, Instant.now().minusSeconds(60));

        for (String path : List.of(CUSTOMER_PATH, ADMIN_PATH)) {
            Mono<Boolean> authenticated = resolver.resolve(MockServerWebExchange.from(MockServerHttpRequest.get(path)))
                .flatMap(manager -> manager.authenticate(new BearerTokenAuthenticationToken(issuedBefore)))
                .map(Authentication::isAuthenticated)
                .onErrorReturn(false);

            assertThat(authenticated.block(Duration.ofSeconds(5))).as(path).isEqualTo(!enabled);
        }
        assertThat(checker.askedMemberIds()).hasSize(enabled ? 2 : 0);
    }

    private WebTestClient.ResponseSpec get(String path, String token) {
        return webTestClient.get().uri(path).headers(headers -> headers.setBearerAuth(token)).exchange();
    }

    private void assertRejected(WebTestClient.ResponseSpec response, SecurityErrorCode errorCode, String wwwAuthenticate) {
        EntityExchangeResult<byte[]> result = response
            .expectStatus().isEqualTo(errorCode.getHttpStatus())
            .expectHeader().contentType(MediaType.APPLICATION_JSON)
            .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
            .expectBody().returnResult();

        assertThat(result.getResponseBody()).as("서비스와 같은 봉투 바이트").isEqualTo(new SecurityErrorEnvelope(jsonMapper).body(errorCode));
        assertThat(result.getResponseHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).as(HttpHeaders.WWW_AUTHENTICATE).isEqualTo(wwwAuthenticate);
        assertThat(UPSTREAM.requestCount()).as("하류에 닿지 않는다").isZero();
    }

    private static String token(MemberRole role, long memberId, Instant issuedAt) {
        return TestTokens.sign(TestKeys.CURRENT, TestTokens.claims()
            .subject(String.valueOf(memberId))
            .claim(MemberRole.CLAIM_NAME, role.name())
            .jwtID(UUID.randomUUID().toString())
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(issuedAt.plus(TestTokens.ACCESS_TOKEN_TTL)))
            .build());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StubCutoffConfig {

        @Bean
        @Primary
        StubCutoffChecker stubCutoffChecker() {
            return new StubCutoffChecker();
        }
    }

    /** 차단 목록은 비어 있고, 회원 폐기 시각과 그 장애만 흉내 내는 조회기. 물은 회원을 기록한다. */
    static final class StubCutoffChecker implements AccessTokenRevocationChecker {

        private final Map<Long, Instant> revokedAt = new ConcurrentHashMap<>();
        private final Queue<Long> asked = new ConcurrentLinkedQueue<>();
        private volatile RuntimeException failure;

        @Override
        public Mono<Boolean> isRevoked(String jti) {
            return Mono.just(false);
        }

        @Override
        public Mono<Instant> customerAccessCutoff(long memberId) {
            asked.add(memberId);
            RuntimeException current = failure;
            return current != null ? Mono.error(current) : Mono.justOrEmpty(revokedAt.get(memberId));
        }

        void revokeAll(long memberId, Instant at) {
            revokedAt.put(memberId, at);
        }

        void failWith(RuntimeException current) {
            failure = current;
        }

        List<Long> askedMemberIds() {
            return List.copyOf(asked);
        }

        void reset() {
            revokedAt.clear();
            asked.clear();
            failure = null;
        }
    }
}
