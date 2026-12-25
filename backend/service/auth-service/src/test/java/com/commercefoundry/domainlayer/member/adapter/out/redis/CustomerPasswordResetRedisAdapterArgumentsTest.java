package com.commercefoundry.domainlayer.member.adapter.out.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.domain.model.AdminPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetAttempt;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.LoginAttemptOutcome;
import com.commercefoundry.global.properties.CustomerPasswordResetPropertiesTest;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** Docker 없이 고정하는 부분 — 키 접두어, 이메일 HMAC, 값 해석, Redis 오류 변환. 실제 TTL · 원자성은 {@link CustomerPasswordResetRedisAdapterTest} 가 본다. */
class CustomerPasswordResetRedisAdapterArgumentsTest {

    private static final String EMAIL = "customer@example.com";
    private static final String FINGERPRINT = "n4bQgYhMfWWaL-qgxVrQFaO_TxsrC4Is0V1sFbDwCgg";
    private static final String CLIENT = "A".repeat(22);

    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    private final Map<String, String> stored = new HashMap<>();
    private final TokenStoreRedisSupport support = new TokenStoreRedisSupport(Clock.systemUTC());
    private final CustomerPasswordResetRedisAdapter adapter =
        new CustomerPasswordResetRedisAdapter(redisTemplate, support, CustomerPasswordResetPropertiesTest.enabled());

    @BeforeEach
    @SuppressWarnings("unchecked")
    void redis() {
        ValueOperations<String, String> values = mock(ValueOperations.class);
        given(redisTemplate.opsForValue()).willReturn(values);
        given(values.getAndDelete(anyString())).willAnswer(call -> stored.remove(call.<String>getArgument(0)));
        org.mockito.Mockito.doAnswer(call -> stored.put(call.getArgument(0), call.getArgument(1))).when(values).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("권한은 auth:customer-password-reset:{지문} 에 memberId:version 으로 저장하고 한 번만 읽힌다")
    void grantIsReadOnce() {
        CustomerPasswordResetGrant grant = new CustomerPasswordResetGrant(7L, 3L);
        adapter.save(FINGERPRINT, grant, Duration.ofMinutes(30));

        assertThat(stored).containsExactly(Map.entry("auth:customer-password-reset:" + FINGERPRINT, "7:3"));
        assertThat(adapter.consume(FINGERPRINT)).contains(grant);
        assertThat(adapter.consume(FINGERPRINT)).isEmpty();
    }

    @Test
    @DisplayName("운영자 링크와 고객 링크는 같은 지문이어도 서로의 저장소에서 읽히지 않는다")
    void grantsDoNotCross() {
        AdminPasswordResetRedisAdapter admin = new AdminPasswordResetRedisAdapter(redisTemplate, support);
        admin.save(FINGERPRINT, new AdminPasswordResetGrant(1L, 0L), Duration.ofMinutes(15));
        assertThat(adapter.consume(FINGERPRINT)).isEmpty();
        assertThat(admin.consume(FINGERPRINT)).isPresent();

        adapter.save(FINGERPRINT, new CustomerPasswordResetGrant(7L, 3L), Duration.ofMinutes(30));
        assertThat(admin.consume(FINGERPRINT)).isEmpty();
        assertThat(adapter.consume(FINGERPRINT)).isPresent();
    }

    @Test
    @DisplayName("저장된 값이 규칙 밖이면 없는 링크다")
    void corruptGrantIsAbsent() {
        for (String value : List.of("", "7", "7:3:1", "x:3", "7:y")) {
            stored.put("auth:customer-password-reset:" + FINGERPRINT, value);
            assertThat(adapter.consume(FINGERPRINT)).as(value).isEmpty();
        }
    }

    @Test
    @DisplayName("이메일 차원의 키는 정규화한 이메일의 HMAC 22자다 — 원문이 없고, 로그인 시도 제한의 해시와도 다르다")
    void emailKeyIsHashed() {
        given(redisTemplate.execute(eq(LoginAttemptRedisScripts.RECORD), anyList(), any(Object[].class))).willReturn(List.of(2L, 60_000L));

        assertThat(adapter.record(CustomerPasswordResetAttempt.REQUEST_EMAIL, EMAIL)).isEqualTo(new LoginAttemptOutcome(2, Duration.ofMinutes(1)));
        adapter.record(CustomerPasswordResetAttempt.REQUEST_EMAIL, "  Customer@Example.COM ");

        List<String> keys = recordedKeys(2, CustomerPasswordResetAttempt.REQUEST_EMAIL);
        assertThat(keys.get(0)).matches("auth:customer-password-reset-request-email:[A-Za-z0-9_-]{22}").isEqualTo(keys.get(1));
        String loginHash = LoginAttemptKeyHasher.hash(LoginAttemptKeyHasher.keyOf(CustomerPasswordResetPropertiesTest.enabled().emailHashKeyBytes()), EMAIL);
        assertThat(keys.get(0)).doesNotContain(loginHash, "customer@", "example.com");
    }

    @Test
    @DisplayName("클라이언트 · 전체 차원의 키")
    void clientAndGlobalKeys() {
        given(redisTemplate.execute(eq(LoginAttemptRedisScripts.RECORD), anyList(), any(Object[].class))).willReturn(List.of(1L, 60_000L));

        adapter.record(CustomerPasswordResetAttempt.REQUEST_CLIENT, CLIENT);
        adapter.record(CustomerPasswordResetAttempt.REQUEST_GLOBAL, null);
        adapter.record(CustomerPasswordResetAttempt.USE_CLIENT, CLIENT);

        assertThat(recordedKeys(1, CustomerPasswordResetAttempt.REQUEST_CLIENT)).containsExactly("auth:customer-password-reset-request-client:" + CLIENT);
        verify(redisTemplate).execute(LoginAttemptRedisScripts.RECORD, List.of("auth:customer-password-reset-request-global:all"), "60000");
        verify(redisTemplate).execute(LoginAttemptRedisScripts.RECORD, List.of("auth:customer-password-reset-use-client:" + CLIENT), "60000");
    }

    @Test
    @DisplayName("기능이 꺼져 있으면 HMAC 키 없이 만들어진다")
    void disabledNeedsNoKey() {
        CustomerPasswordResetRedisAdapter disabled = new CustomerPasswordResetRedisAdapter(redisTemplate, support, CustomerPasswordResetPropertiesTest.disabled());

        assertThatThrownBy(() -> disabled.record(CustomerPasswordResetAttempt.REQUEST_EMAIL, EMAIL)).isInstanceOf(IllegalStateException.class)
            .hasMessageNotContaining(EMAIL);
    }

    @Test
    @DisplayName("Redis 오류는 AUTH_013 이다")
    void redisFailure() {
        given(redisTemplate.execute(eq(LoginAttemptRedisScripts.RECORD), anyList(), any(Object[].class))).willThrow(new RedisConnectionFailureException("refused"));

        assertThatThrownBy(() -> adapter.record(CustomerPasswordResetAttempt.REQUEST_GLOBAL, null)).isInstanceOfSatisfying(MemberException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(MemberErrorCode.TOKEN_STORE_UNAVAILABLE));
    }

    @SuppressWarnings("unchecked")
    private List<String> recordedKeys(int times, CustomerPasswordResetAttempt attempt) {
        ArgumentCaptor<List<String>> keys = ArgumentCaptor.forClass(List.class);
        verify(redisTemplate, org.mockito.Mockito.times(times))
            .execute(eq(LoginAttemptRedisScripts.RECORD), keys.capture(), eq(String.valueOf(attempt.window().toMillis())));
        return keys.getAllValues().stream().map(List::getFirst).toList();
    }
}
