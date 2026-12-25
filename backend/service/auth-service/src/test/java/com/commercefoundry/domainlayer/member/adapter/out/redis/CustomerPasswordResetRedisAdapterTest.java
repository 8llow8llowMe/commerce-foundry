package com.commercefoundry.domainlayer.member.adapter.out.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetAttempt;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.global.properties.CustomerPasswordResetPropertiesTest;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Redis 컨테이너에서 TTL · 한 번만 읽히는 권한 · 고정 창을 실제로 돌린다 (#1879). */
@Testcontainers
@EnabledWithDockerOrOnCi
class CustomerPasswordResetRedisAdapterTest {

    private static final CustomerPasswordResetGrant GRANT = new CustomerPasswordResetGrant(7L, "P".repeat(43));
    private static final String GLOBAL_KEY = "auth:customer-password-reset-request-global:all";

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private static CustomerPasswordResetRedisAdapter adapter;

    @BeforeAll
    static void connect() {
        factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        factory.afterPropertiesSet();
        factory.start();
        redis = new StringRedisTemplate(factory);
        adapter = new CustomerPasswordResetRedisAdapter(redis, new TokenStoreRedisSupport(Clock.systemUTC()), CustomerPasswordResetPropertiesTest.enabled());
    }

    @AfterAll
    static void disconnect() {
        factory.destroy();
    }

    @Test
    @DisplayName("권한은 TTL 과 함께 저장되고, 만료되면 없다")
    void grantExpires() {
        String fingerprint = UUID.randomUUID().toString();
        String key = "auth:customer-password-reset:" + fingerprint;
        adapter.save(fingerprint, GRANT, Duration.ofMinutes(30));

        assertThat(redis.opsForValue().get(key)).isEqualTo("7:" + GRANT.passwordFingerprint());
        assertThat(redis.getExpire(key)).isBetween(1795L, 1800L);
        redis.expire(key, Duration.ZERO);
        assertThat(adapter.consume(fingerprint)).isEmpty();
    }

    @Test
    @DisplayName("같은 링크를 동시에 써도 하나만 권한을 받는다")
    void concurrentConsumeHasOneWinner() throws Exception {
        String fingerprint = UUID.randomUUID().toString();
        adapter.save(fingerprint, GRANT, Duration.ofMinutes(30));
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    return adapter.consume(fingerprint).isPresent();
                }));
            }
            start.countDown();
            int winners = 0;
            for (Future<Boolean> result : results) {
                winners += result.get(10, TimeUnit.SECONDS) ? 1 : 0;
            }
            assertThat(winners).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("시도 창은 첫 시도에만 TTL 을 걸고 이어지는 시도가 늘리지 않는다")
    void fixedWindow() {
        String client = client();
        String key = "auth:customer-password-reset-use-client:" + client;

        assertThat(adapter.recordUse(client).count()).isEqualTo(1);
        redis.expire(key, Duration.ofSeconds(30));
        assertThat(adapter.recordUse(client).count()).isEqualTo(2);
        assertThat(redis.getExpire(key)).isBetween(1L, 30L);
    }

    @Test
    @DisplayName("요청 한도 — 이메일 한도까지 통과하고, 막힌 요청은 클라이언트 · 전체 계수를 늘리지 않는다. 첫 시도에만 TTL 을 건다")
    void requestLimitCountsAllOrNothing() {
        redis.delete(GLOBAL_KEY);
        String email = email();
        String client = client();
        String clientKey = "auth:customer-password-reset-request-client:" + client;
        for (int i = 0; i < CustomerPasswordResetAttempt.REQUEST_EMAIL.maxAttempts(); i++) {
            assertThat(adapter.admitRequest(email, client)).isEmpty();
        }
        assertThat(redis.getExpire(clientKey)).isBetween(590L, 600L);
        redis.expire(clientKey, Duration.ofSeconds(30));

        assertThat(adapter.admitRequest(email, client)).hasValueSatisfying(wait -> assertThat(wait).isBetween(Duration.ofSeconds(890), Duration.ofSeconds(900)));

        assertThat(redis.opsForValue().get(clientKey)).isEqualTo("3");
        assertThat(redis.opsForValue().get(GLOBAL_KEY)).isEqualTo("3");
        assertThat(redis.getExpire(clientKey)).isBetween(1L, 30L);
        assertThat(adapter.admitRequest(email(), client)).as("다른 이메일은 막지 않는다").isEmpty();
    }

    @Test
    @DisplayName("전체 한도에 걸린 요청은 이메일 한도를 쓰지 않는다 — 풀린 뒤 이메일 한도가 그대로다. 영구 키는 창을 다시 건다")
    void globalLimitKeepsEmailAttempts() {
        String email = email();
        redis.opsForValue().set(GLOBAL_KEY, String.valueOf(CustomerPasswordResetAttempt.REQUEST_GLOBAL.maxAttempts()));

        for (int i = 0; i < 5; i++) {
            assertThat(adapter.admitRequest(email, null)).hasValueSatisfying(wait -> assertThat(wait).isPositive().isLessThanOrEqualTo(Duration.ofMinutes(1)));
        }
        assertThat(redis.getExpire(GLOBAL_KEY)).isBetween(1L, 60L);

        redis.delete(GLOBAL_KEY);
        for (int i = 0; i < CustomerPasswordResetAttempt.REQUEST_EMAIL.maxAttempts(); i++) {
            assertThat(adapter.admitRequest(email, null)).isEmpty();
        }
        assertThat(adapter.admitRequest(email, null)).isPresent();
    }

    @Test
    @DisplayName("동시에 요청해도 이메일 한도만큼만 통과한다")
    void concurrentRequestsRespectLimit() throws Exception {
        redis.delete(GLOBAL_KEY);
        String email = email();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    return adapter.admitRequest(email, null).isEmpty();
                }));
            }
            start.countDown();
            int admitted = 0;
            for (Future<Boolean> result : results) {
                admitted += result.get(10, TimeUnit.SECONDS) ? 1 : 0;
            }
            assertThat(admitted).isEqualTo(CustomerPasswordResetAttempt.REQUEST_EMAIL.maxAttempts());
        }
    }

    @Test
    @DisplayName("이메일 1회 되돌리기 — 되돌린 만큼 다시 통과하고, 없는 창에 음수 · 영구 키를 만들지 않는다")
    void releaseRequestEmail() {
        redis.delete(GLOBAL_KEY);
        String email = email();
        adapter.releaseRequestEmail(email);
        for (int i = 0; i < CustomerPasswordResetAttempt.REQUEST_EMAIL.maxAttempts(); i++) {
            assertThat(adapter.admitRequest(email, null)).isEmpty();
        }
        assertThat(adapter.admitRequest(email, null)).isPresent();

        adapter.releaseRequestEmail(email);

        assertThat(adapter.admitRequest(email, null)).isEmpty();
        assertThat(adapter.admitRequest(email, null)).hasValueSatisfying(wait -> assertThat(wait).isPositive());
    }

    @Test
    @DisplayName("계수가 정수가 아니면 어느 키도 더하지 않고 AUTH_013 이다")
    void corruptedCountIsUnavailable() {
        redis.delete(GLOBAL_KEY);
        String client = client();
        redis.opsForValue().set(GLOBAL_KEY, "nan", Duration.ofMinutes(1));
        try {
            assertThatThrownBy(() -> adapter.admitRequest(email(), client)).isInstanceOfSatisfying(MemberException.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.TOKEN_STORE_UNAVAILABLE));
            assertThat(redis.hasKey("auth:customer-password-reset-request-client:" + client)).isFalse();
        } finally {
            redis.delete(GLOBAL_KEY);
        }
    }

    private static String client() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 22);
    }

    private static String email() {
        return UUID.randomUUID() + "@example.com";
    }
}
