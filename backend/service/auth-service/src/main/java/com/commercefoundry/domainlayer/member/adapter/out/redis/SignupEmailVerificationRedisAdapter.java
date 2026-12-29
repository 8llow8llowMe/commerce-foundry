package com.commercefoundry.domainlayer.member.adapter.out.redis;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.SignupEmailVerificationStorePort;
import com.commercefoundry.domainlayer.member.domain.model.SignupEmailPolicy;
import com.commercefoundry.domainlayer.member.domain.model.SignupEmailPolicy.Operation;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import com.commercefoundry.global.properties.SignupEmailVerificationProperties;
import com.commercefoundry.redis.key.RedisKey;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
public class SignupEmailVerificationRedisAdapter implements SignupEmailVerificationStorePort {

    private static final String PREFIX = "signup-email-verification";

    private final StringRedisTemplate redis;
    private final TokenStoreRedisSupport tokenStore;
    private final SecretKeySpec hashKey;

    SignupEmailVerificationRedisAdapter(StringRedisTemplate redis, TokenStoreRedisSupport tokenStore,
        SignupEmailVerificationProperties properties, CustomerPasswordResetProperties sharedMailProperties) {
        this.redis = redis;
        this.tokenStore = tokenStore;
        this.hashKey = properties.enabled() ? LoginAttemptKeyHasher.keyOf(sharedMailProperties.emailHashKeyBytes()) : null;
    }

    @Override
    public Optional<Duration> admit(Operation operation, String email, String clientSubject) {
        String scope = operation.key;
        String window = millis(SignupEmailPolicy.LIMIT_WINDOW);
        List<String> keys = List.of(key(scope + "-email", emailHmac(email)), key(scope + "-subject", clientSubject), key(scope + "-global", "all"));
        long result = execute(CustomerPasswordResetRedisScripts.ADMIT, keys,
            Integer.toString(operation.emailLimit), window, Integer.toString(operation.subjectLimit), window,
            Integer.toString(operation.globalLimit), window);
        return result == SignupEmailVerificationScripts.ALLOWED ? Optional.empty() : Optional.of(Duration.ofMillis(result));
    }

    @Override
    public Decision reserve(String email, String issuance, String code) {
        String id = emailHmac(email);
        return decision(execute(SignupEmailVerificationScripts.RESERVE, List.of(key("code", id), key("cooldown", id), key("recent", id)),
            issuance, codeHmac(id, code), millis(SignupEmailPolicy.CODE_TTL), millis(SignupEmailPolicy.RESEND_DELAY)));
    }

    @Override
    public void activate(String email, String issuance) {
        execute(SignupEmailVerificationScripts.ACTIVATE, List.of(key("code", emailHmac(email))), issuance);
    }

    @Override
    public Decision verify(String email, String code, String proofFingerprint) {
        String id = emailHmac(email);
        return decision(execute(SignupEmailVerificationScripts.VERIFY, List.of(key("code", id), key("proof", id)), codeHmac(id, code),
            proofFingerprint, millis(SignupEmailPolicy.PROOF_TTL), Integer.toString(SignupEmailPolicy.CODE_ATTEMPTS)));
    }

    @Override
    public boolean consume(String email, String proofFingerprint) {
        return execute(SignupEmailVerificationScripts.CONSUME, List.of(key("proof", emailHmac(email))), proofFingerprint) == 1;
    }

    private long execute(RedisScript<Long> script, List<String> keys, Object... arguments) {
        Long result = tokenStore.execute(() -> redis.execute(script, keys, arguments));
        if (result == null) {
            throw new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE);
        }
        return result;
    }

    private static Decision decision(long result) {
        if (result == SignupEmailVerificationScripts.ALLOWED) {
            return new Decision(Outcome.ALLOWED, null);
        }
        if (result == SignupEmailVerificationScripts.INVALID) {
            return new Decision(Outcome.INVALID, null);
        }
        if (result == SignupEmailVerificationScripts.CODE_COLLISION) {
            return new Decision(Outcome.CODE_COLLISION, null);
        }
        if (result >= 0) {
            return new Decision(Outcome.LIMITED, Duration.ofMillis(result));
        }
        throw new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE);
    }

    private static String key(String dimension, String id) {
        return RedisKey.of("auth", PREFIX + "-" + dimension, id).value();
    }

    private String emailHmac(String email) {
        if (hashKey == null) {
            throw new MemberException(MemberErrorCode.SIGNUP_EMAIL_VERIFICATION_UNAVAILABLE);
        }
        return LoginAttemptKeyHasher.hash(hashKey, PREFIX + ":email:" + email);
    }

    private String codeHmac(String id, String code) {
        return LoginAttemptKeyHasher.hash(hashKey, PREFIX + ":code:" + id + ":" + code);
    }

    private static String millis(Duration duration) {
        return Long.toString(duration.toMillis());
    }
}
