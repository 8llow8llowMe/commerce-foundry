package com.commercefoundry.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.apigateway.GatewayIntegrationTest;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 회원 · 클라이언트 IP 단위 제한을 실제 Redis 에서 Spring Cloud Gateway 의 토큰 버킷 Lua 스크립트로 돌려 본다 — 스텁으로는 키 형식 · 한도 변환 · TTL 이 검증되지 않는다.
 * 게이트웨이 컨텍스트를 그대로 띄우고 Redis 접속만 컨테이너로 바꾼다. Docker 없는 로컬은 건너뛰고, CI 에서는 Docker 가 없으면 실패한다.
 * 비로그인 버킷 키를 만들려면 IP 를 해시해야 하므로 비로그인 IP 계수(기본 끔)를 켠다.
 */
@GatewayIntegrationTest
@TestPropertySource(properties = {
    GatewayIntegrationTest.CLIENT_IP_ENABLED,
    GatewayIntegrationTest.CLIENT_IP_HASH_KEY,
    "gateway.client-ip.trusted-proxies=127.0.0.1",
    "gateway.rate-limit.support-write.requests-per-minute=1",
    "gateway.rate-limit.support-write.burst=3"
})
@Testcontainers
@EnabledWithDockerOrOnCi
class RedisBucketRateLimiterTest {

    private static final String PASSWORD = "gateway-test-only";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String CONVERSATIONS = "/api/v1/support/conversations";
    private static final String MESSAGES = CONVERSATIONS + "/123/messages";
    private static final String TICKETS = CONVERSATIONS + "/123/stream-tickets";
    private static final UpstreamHeaderRecorder SUPPORT_UPSTREAM = new UpstreamHeaderRecorder();

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
        .withCommand("redis-server", "--requirepass", PASSWORD)
        .withExposedPorts(6379);

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> PASSWORD);
        SUPPORT_UPSTREAM.registerService(registry, "support-service");
    }

    @AfterAll
    static void stopSupportUpstream() {
        SUPPORT_UPSTREAM.stop();
    }

    @Autowired
    private WebTestClient webTestClient;

    @Autowired
    private RedisBucketRateLimiter rateLimiter;

    @Autowired
    private ReactiveStringRedisTemplate redisTemplate;

    @Autowired
    private ClientIpHasher clientIpHasher;

    @Test
    @DisplayName("병합은 순간 3회까지 허용하고 4번째를 거절한다 — 분당 6회 · 순간 3회 기본 한도")
    void cartMergeBurstIsEnforced() {
        long memberId = randomMemberId();

        for (int attempt = 1; attempt <= 3; attempt++) {
            assertThat(rateLimiter.tryAcquire(RateLimitPolicy.CART_MERGE, RateLimitSubject.member(memberId)).block(TIMEOUT)).as("%d 번째", attempt).isTrue();
        }
        assertThat(rateLimiter.tryAcquire(RateLimitPolicy.CART_MERGE, RateLimitSubject.member(memberId)).block(TIMEOUT)).as("4 번째").isFalse();
    }

    @Test
    @DisplayName("정책 · 회원마다 버킷이 따로다 — 병합 한도를 다 써도 일반 장바구니 쓰기와 다른 회원은 허용된다")
    void bucketsAreSeparatedByPolicyAndMember() {
        long memberId = randomMemberId();
        for (int attempt = 0; attempt < 4; attempt++) {
            rateLimiter.tryAcquire(RateLimitPolicy.CART_MERGE, RateLimitSubject.member(memberId)).block(TIMEOUT);
        }

        assertThat(rateLimiter.tryAcquire(RateLimitPolicy.CART_WRITE, RateLimitSubject.member(memberId)).block(TIMEOUT)).isTrue();
        assertThat(rateLimiter.tryAcquire(RateLimitPolicy.CART_MERGE, RateLimitSubject.member(randomMemberId())).block(TIMEOUT)).isTrue();
    }

    @Test
    @DisplayName("키는 request_rate_limiter.{<policy>.<policy>:member:<memberId>}.tokens 이고 TTL 이 걸린다 — 개인정보 원문이 없다")
    void keyFormatAndTtl() {
        long memberId = randomMemberId();

        rateLimiter.tryAcquire(RateLimitPolicy.ORDER_WRITE, RateLimitSubject.member(memberId)).block(TIMEOUT);

        // 프레임워크 키는 {<routeId>.<id>} 다 — routeId 자리에 정책 id 가 한 번 더 들어간다
        String key = "request_rate_limiter.{order-write.order-write:member:" + memberId + "}.tokens";
        assertThat(redisTemplate.hasKey(key).block(TIMEOUT)).isTrue();
        assertThat(redisTemplate.getExpire(key).block(TIMEOUT)).isPositive();
    }

    @Test
    @DisplayName("비로그인 버킷 키는 request_rate_limiter.{<policy>.<policy>:ip:<HMAC>}.tokens 다 — Redis 어디에도 IP 원문이 없다")
    void clientKeyHasNoRawIp() {
        String ip = "203.0.113." + ThreadLocalRandom.current().nextInt(1, 255);

        rateLimiter.tryAcquire(RateLimitPolicy.CART_WRITE, RateLimitSubject.client(clientIpHasher.hash(ip))).block(TIMEOUT);

        assertThat(redisTemplate.hasKey("request_rate_limiter.{cart-write.cart-write:ip:" + clientIpHasher.hash(ip) + "}.tokens").block(TIMEOUT)).isTrue();
        assertThat(redisTemplate.keys("*" + ip + "*").collectList().block(TIMEOUT)).as("IP 원문이 든 키").isEmpty();
    }

    @Test
    void paymentBurstAndMemberIsolationUseRealTokenBucket() {
        long memberId = randomMemberId();
        for (int attempt = 0; attempt < 3; attempt++) {
            assertThat(rateLimiter.tryAcquire(RateLimitPolicy.PAYMENT_WRITE, RateLimitSubject.member(memberId)).block(TIMEOUT)).isTrue();
        }
        assertThat(rateLimiter.tryAcquire(RateLimitPolicy.PAYMENT_WRITE, RateLimitSubject.member(memberId)).block(TIMEOUT)).isFalse();
        assertThat(rateLimiter.tryAcquire(RateLimitPolicy.PAYMENT_WRITE, RateLimitSubject.member(randomMemberId())).block(TIMEOUT)).isTrue();
        assertThat(rateLimiter.tryAcquire(RateLimitPolicy.ORDER_WRITE, RateLimitSubject.member(memberId)).block(TIMEOUT)).isTrue();
    }

    @Test
    @DisplayName("실제 Redis에서 대화 생성·메시지·티켓은 회원 한도를 공유하고 다른 회원과 서로 다른 IP는 분리한다")
    void supportWritesShareMemberBucketAndSeparateClientIps() {
        long memberId = randomMemberId();
        String member = bearer(memberId);
        String firstIp = "198.51.100.7";
        String secondIp = "198.51.100.8";
        List<String> writes = List.of(CONVERSATIONS, MESSAGES, TICKETS);

        // 충전 경계의 영향을 줄이려고 테스트에서만 분당 1회·순간 3회로 설정한다.
        supportPost(TICKETS, "Bearer invalid", firstIp).expectStatus().isUnauthorized()
            .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(SUPPORT_UPSTREAM.requestCount()).isZero();

        for (String path : writes) {
            supportPost(path, member, firstIp).expectStatus().isOk();
        }
        for (String path : writes) {
            expectSupportLimit(supportPost(path, member, firstIp));
        }
        assertThat(SUPPORT_UPSTREAM.requestCount()).isEqualTo(3);

        webTestClient.get().uri(MESSAGES).header(HttpHeaders.AUTHORIZATION, member).header("X-Forwarded-For", firstIp)
            .exchange().expectStatus().isOk()
            .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store");
        supportPost(TICKETS, bearer(randomMemberId()), firstIp).expectStatus().isOk();

        // 같은 IP에서 JWT가 없는 요청은 회원과 별도인 HMAC 버킷으로 센다. 하류의 자격 판정은 서비스 시험이 맡는다.
        for (String path : writes) {
            supportPost(path, null, firstIp).expectStatus().isOk();
        }
        expectSupportLimit(supportPost(TICKETS, null, firstIp));
        supportPost(TICKETS, null, secondIp).expectStatus().isOk();
        assertThat(SUPPORT_UPSTREAM.requestCount()).isEqualTo(9);

        String prefix = "request_rate_limiter.{support-write.support-write:";
        assertThat(redisTemplate.hasKey(prefix + "member:" + memberId + "}.tokens").block(TIMEOUT)).isTrue();
        assertThat(redisTemplate.hasKey(prefix + "ip:" + clientIpHasher.hash(firstIp) + "}.tokens").block(TIMEOUT)).isTrue();
        assertThat(redisTemplate.hasKey(prefix + "ip:" + clientIpHasher.hash(secondIp) + "}.tokens").block(TIMEOUT)).isTrue();
    }

    private WebTestClient.ResponseSpec supportPost(String path, String bearer, String clientIp) {
        WebTestClient.RequestBodySpec request = webTestClient.post().uri(path).header("X-Forwarded-For", clientIp);
        if (bearer != null) {
            request.header(HttpHeaders.AUTHORIZATION, bearer);
        }
        return request.contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange();
    }

    private static void expectSupportLimit(WebTestClient.ResponseSpec response) {
        response.expectStatus().isEqualTo(429)
            .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
            .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "60")
            .expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo("GATEWAY_006");
    }

    private static String bearer(long memberId) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, MemberRole.CUSTOMER).tokenValue();
    }

    private static long randomMemberId() {
        return ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    }
}
