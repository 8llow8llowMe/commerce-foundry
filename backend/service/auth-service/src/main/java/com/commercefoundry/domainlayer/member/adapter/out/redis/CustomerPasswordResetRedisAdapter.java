package com.commercefoundry.domainlayer.member.adapter.out.redis;

import com.commercefoundry.domainlayer.member.application.port.out.CustomerPasswordResetStorePort;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetAttempt;
import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetGrant;
import com.commercefoundry.domainlayer.member.domain.model.LoginAttemptOutcome;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 고객 비밀번호 재설정 저장소(Redis, #1879). 키는 {@link CustomerPasswordResetRedisKeys}, 시도 계수는 로그인 시도 제한과 같은 고정 창 스크립트
 * ({@link LoginAttemptRedisScripts#RECORD})다. Redis 오류는 {@link TokenStoreRedisSupport} 가 {@code AUTH_013} 으로 바꾼다.
 *
 * <p>이메일은 정규화({@link Member#canonicalEmail})한 뒤 HMAC 으로만 키에 넣는다. 로그인 시도 제한과 같은 비밀을 쓰되 용도 접두어를 붙여 해시한다 —
 * 두 창의 키를 비교해 같은 이메일임을 알아낼 수 없게. 로그인 시도 제한이 꺼져 있어도 세므로 {@link LoginAttemptKeyHasher} 빈을 쓰지 않는다.
 */
@Component
public class CustomerPasswordResetRedisAdapter implements CustomerPasswordResetStorePort {

    private static final String EMAIL_HASH_PURPOSE = "customer-password-reset:";

    private final StringRedisTemplate redisTemplate;
    private final TokenStoreRedisSupport tokenStore;

    /** 기능이 꺼져 있으면 {@code null} — 꺼진 기능은 Processor 가 먼저 거절해 여기까지 오지 않는다. */
    private final SecretKeySpec emailHashKey;

    CustomerPasswordResetRedisAdapter(StringRedisTemplate redisTemplate, TokenStoreRedisSupport tokenStore, CustomerPasswordResetProperties properties) {
        this.redisTemplate = redisTemplate;
        this.tokenStore = tokenStore;
        this.emailHashKey = properties.enabled() ? LoginAttemptKeyHasher.keyOf(properties.emailHashKeyBytes()) : null;
    }

    @Override
    public void save(String fingerprint, CustomerPasswordResetGrant grant, Duration ttl) {
        String key = CustomerPasswordResetRedisKeys.grant(fingerprint).value();
        tokenStore.execute(() -> {
            redisTemplate.opsForValue().set(key, grant.memberId() + ":" + grant.memberVersion(), ttl);
            return null;
        });
    }

    /** GETDEL 한 문장이다. 저장된 값이 규칙 밖이면 없는 링크와 같다. */
    @Override
    public Optional<CustomerPasswordResetGrant> consume(String fingerprint) {
        String key = CustomerPasswordResetRedisKeys.grant(fingerprint).value();
        String value = tokenStore.execute(() -> redisTemplate.opsForValue().getAndDelete(key));
        if (value == null) {
            return Optional.empty();
        }
        String[] parts = value.split(":", -1);
        if (parts.length != 2) {
            return Optional.empty();
        }
        try {
            return Optional.of(new CustomerPasswordResetGrant(Long.parseLong(parts[0]), Long.parseLong(parts[1])));
        } catch (NumberFormatException outOfRule) {
            return Optional.empty();
        }
    }

    @Override
    public void discard(String fingerprint) {
        String key = CustomerPasswordResetRedisKeys.grant(fingerprint).value();
        tokenStore.execute(() -> redisTemplate.delete(key));
    }

    @Override
    public LoginAttemptOutcome record(CustomerPasswordResetAttempt attempt, String subject) {
        String keySubject = attempt == CustomerPasswordResetAttempt.REQUEST_EMAIL ? emailHmac(subject) : subject;
        List<String> keys = List.of(CustomerPasswordResetRedisKeys.attempt(attempt, keySubject).value());
        List<Object> result = tokenStore.execute(
            () -> redisTemplate.execute(LoginAttemptRedisScripts.RECORD, keys, String.valueOf(attempt.window().toMillis())));
        return LoginAttemptRedisAdapter.toOutcome(result);
    }

    private String emailHmac(String email) {
        if (emailHashKey == null) {
            throw new IllegalStateException("customer password reset is disabled (auth.customer-password-reset.enabled=false)");
        }
        return LoginAttemptKeyHasher.hash(emailHashKey, EMAIL_HASH_PURPOSE + Member.canonicalEmail(email));
    }
}
