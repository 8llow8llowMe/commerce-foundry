package com.commercefoundry.apigateway.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import reactor.core.publisher.Mono;

class RedisAccessTokenRevocationCheckerTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final ReactiveStringRedisTemplate redisTemplate = mock(ReactiveStringRedisTemplate.class);
    private final RedisAccessTokenRevocationChecker checker = new RedisAccessTokenRevocationChecker(redisTemplate);

    @Test
    @DisplayName("auth:revoked-access-token:{jti} 키가 있으면 차단이다 — auth 가 쓰는 키와 같은 형식")
    void revokedWhenKeyExists() {
        String jti = UUID.randomUUID().toString();
        given(redisTemplate.hasKey("auth:revoked-access-token:" + jti)).willReturn(Mono.just(true));

        assertThat(checker.isRevoked(jti).block(TIMEOUT)).isTrue();
    }

    @Test
    @DisplayName("키가 없으면 차단이 아니다")
    void notRevokedWhenKeyIsAbsent() {
        String jti = UUID.randomUUID().toString();
        given(redisTemplate.hasKey("auth:revoked-access-token:" + jti)).willReturn(Mono.just(false));

        assertThat(checker.isRevoked(jti).block(TIMEOUT)).isFalse();
    }

    @Test
    @DisplayName("키 규칙에 맞지 않는 jti 는 Redis 를 부르지 않고 그 자리에서 IllegalArgumentException 이다 — 저장소 장애와 섞이지 않게")
    void malformedJtiFailsBeforeRedis() {
        assertThatThrownBy(() -> checker.isRevoked("a:b")).isInstanceOf(IllegalArgumentException.class);
        verify(redisTemplate, never()).hasKey(anyString());
    }

    @Test
    @DisplayName("고객 폐기 시각은 auth:refresh-member-cutoff:{memberId} 를 GET 해 epoch milli 로 읽는다 — auth 가 쓰는 키와 같은 형식 (#1939)")
    void customerCutoffReadsAuthKey() {
        givenValue("auth:refresh-member-cutoff:4611686018427387904", Mono.just("1760745600123"));

        assertThat(checker.customerAccessCutoff(4611686018427387904L).block(TIMEOUT)).isEqualTo(Instant.ofEpochMilli(1_760_745_600_123L));
    }

    @Test
    @DisplayName("폐기한 적 없는 회원은 empty 다")
    void customerCutoffIsEmptyWhenKeyIsAbsent() {
        givenValue("auth:refresh-member-cutoff:42", Mono.empty());

        assertThat(checker.customerAccessCutoff(42L).blockOptional(TIMEOUT)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "nan", "-1", "1e3", "1000000000000000000"})
    @DisplayName("손상된 폐기 시각은 empty 가 아니라 오류 신호다 — 값은 싣지 않는다")
    void corruptedCustomerCutoffIsError(String value) {
        givenValue("auth:refresh-member-cutoff:42", Mono.just(value));

        assertThatThrownBy(() -> checker.customerAccessCutoff(42L).block(TIMEOUT))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("refresh member cutoff 값이 epoch milli 가 아닙니다");
    }

    @SuppressWarnings("unchecked")
    private void givenValue(String key, Mono<String> value) {
        ReactiveValueOperations<String, String> values = mock(ReactiveValueOperations.class);
        given(redisTemplate.opsForValue()).willReturn(values);
        given(values.get(key)).willReturn(value);
    }
}
