package com.commercefoundry.domainlayer.member.adapter.out.redis;

import static org.assertj.core.api.Assertions.assertThat;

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
        adapter.save(fingerprint, new CustomerPasswordResetGrant(7L, 2L), Duration.ofMinutes(30));

        assertThat(redis.opsForValue().get(key)).isEqualTo("7:2");
        assertThat(redis.getExpire(key)).isBetween(1795L, 1800L);
        redis.expire(key, Duration.ZERO);
        assertThat(adapter.consume(fingerprint)).isEmpty();
    }

    @Test
    @DisplayName("같은 링크를 동시에 써도 하나만 권한을 받는다")
    void concurrentConsumeHasOneWinner() throws Exception {
        String fingerprint = UUID.randomUUID().toString();
        adapter.save(fingerprint, new CustomerPasswordResetGrant(7L, 2L), Duration.ofMinutes(30));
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
        String client = UUID.randomUUID().toString().replace("-", "").substring(0, 22);
        String key = "auth:customer-password-reset-use-client:" + client;

        assertThat(adapter.record(CustomerPasswordResetAttempt.USE_CLIENT, client).count()).isEqualTo(1);
        redis.expire(key, Duration.ofSeconds(30));
        assertThat(adapter.record(CustomerPasswordResetAttempt.USE_CLIENT, client).count()).isEqualTo(2);
        assertThat(redis.getExpire(key)).isBetween(1L, 30L);
    }
}
