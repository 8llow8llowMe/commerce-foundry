package com.commercefoundry.apigateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.apigateway.GatewayIntegrationTest;
import com.commercefoundry.apigateway.ratelimit.UpstreamHeaderRecorder;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestKeys;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * auth 가 쓰는 모양 그대로({@code auth:refresh-member-cutoff:{memberId}}, epoch ms)의 값을 실제 Redis 에 넣고 게이트웨이가 읽어 막는지 본다 (#1939).
 * 스텁으로는 키 형식 · 직렬화가 검증되지 않는다. Docker 없는 로컬은 건너뛰고, CI 에서는 Docker 가 없으면 실패한다.
 */
@GatewayIntegrationTest
@TestPropertySource(properties = "gateway.customer-access-cutoff.enabled=true")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CustomerAccessCutoffRedisTest {

    private static final String PASSWORD = "gateway-test-only";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String PATH = "/api/v1/orders/1";
    private static final UpstreamHeaderRecorder UPSTREAM = new UpstreamHeaderRecorder();

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
        .withCommand("redis-server", "--requirepass", PASSWORD)
        .withExposedPorts(6379);

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> PASSWORD);
        UPSTREAM.register(registry);
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop();
    }

    @Autowired
    private WebTestClient webTestClient;

    @Autowired
    private ReactiveStringRedisTemplate redisTemplate;

    @Test
    @DisplayName("auth 가 쓴 폐기 시각 전에 발급한 토큰은 401 + SECURITY_004, 뒤에 발급한 토큰과 폐기한 적 없는 회원은 통과한다")
    void readsCutoffWrittenByAuth() {
        long memberId = randomMemberId();
        Instant now = Instant.now();
        String before = token(memberId, now.minusSeconds(120));

        get(before).expectStatus().isOk();

        assertThat(redisTemplate.opsForValue()
            .set("auth:refresh-member-cutoff:" + memberId, String.valueOf(now.minusSeconds(60).toEpochMilli()), Duration.ofMinutes(5)).block(TIMEOUT)).isTrue();

        get(before).expectStatus().isUnauthorized().expectBody().jsonPath("$.dataHeader.resultCode").isEqualTo(SecurityErrorCode.TOKEN_REVOKED.getCode());
        get(token(memberId, now)).expectStatus().isOk();
        get(token(randomMemberId(), now.minusSeconds(120))).expectStatus().isOk();
    }

    private WebTestClient.ResponseSpec get(String token) {
        return webTestClient.get().uri(PATH).headers(headers -> headers.setBearerAuth(token)).exchange();
    }

    private static long randomMemberId() {
        return ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    }

    private static String token(long memberId, Instant issuedAt) {
        return TestTokens.sign(TestKeys.CURRENT, TestTokens.claims()
            .subject(String.valueOf(memberId))
            .claim(MemberRole.CLAIM_NAME, MemberRole.CUSTOMER.name())
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(issuedAt.plus(TestTokens.ACCESS_TOKEN_TTL)))
            .build());
    }
}
