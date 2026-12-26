package com.commercefoundry.domainlayer.member.adapter.out.redis;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.RefreshTokenStorePort;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotation;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationResult;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenSession;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * refresh 토큰 저장소(Redis). 키는 {@link RefreshTokenRedisKeys}, 원자 처리는 {@link RefreshTokenRedisScripts} 다.
 * Boot 가 만드는 {@link StringRedisTemplate} 만 쓴다 ({@code coding-conventions.md} §9-7). Redis 오류는 {@link TokenStoreRedisSupport} 가 {@code AUTH_013} 으로 바꾼다.
 */
@Component
@RequiredArgsConstructor
public class RefreshTokenRedisAdapter implements RefreshTokenStorePort {

    private final StringRedisTemplate redisTemplate;
    private final TokenStoreRedisSupport tokenStore;

    @Override
    public void saveNewFamily(String fingerprint, long memberId, String familyId, Instant loginAt, Duration ttl) {
        List<String> keys = List.of(RefreshTokenRedisKeys.token(fingerprint).value(), RefreshTokenRedisKeys.family(familyId).value());
        tokenStore.execute(() -> redisTemplate.execute(
            RefreshTokenRedisScripts.SAVE_NEW_FAMILY, keys, String.valueOf(memberId), familyId, millis(ttl), String.valueOf(loginAt.toEpochMilli())
        ));
    }

    /**
     * HMGET 으로 주인 · family 를 읽고 family 가 살아 있는지 본다. 두 명령 사이에 바뀌어도 괜찮다 — 회전 스크립트가 다시 확인한다.
     * 저장된 값이 규칙 밖(숫자 아닌 memberId · 키 규칙 밖 familyId)이면 없는 토큰과 같다.
     */
    @Override
    public Optional<RefreshTokenSession> findSession(String fingerprint) {
        String tokenKey = RefreshTokenRedisKeys.token(fingerprint).value();
        return tokenStore.execute(() -> {
            List<Object> stored = redisTemplate.opsForHash().multiGet(tokenKey, List.<Object>of(RefreshTokenRedisScripts.MEMBER_ID, RefreshTokenRedisScripts.FAMILY_ID));
            Optional<RefreshTokenSession> session = toSession(fingerprint, stored);
            if (session.isEmpty() || !Boolean.TRUE.equals(redisTemplate.hasKey(RefreshTokenRedisKeys.family(session.get().familyId()).value()))) {
                return Optional.empty();
            }
            return session;
        });
    }

    /** 두 명령 사이에 회전 · 폐기돼도 괜찮다 — 읽은 시각은 회전으로 바뀌지 않고, 폐기는 회원 전체 폐기 시각이 따로 막는다. */
    @Override
    public Optional<Instant> findLoginAt(RefreshTokenSession session) {
        String tokenKey = RefreshTokenRedisKeys.token(session.fingerprint()).value();
        String familyKey = RefreshTokenRedisKeys.family(session.familyId()).value();
        return tokenStore.execute(() -> {
            List<Object> stored = redisTemplate.opsForHash().multiGet(
                tokenKey, List.<Object>of(RefreshTokenRedisScripts.MEMBER_ID, RefreshTokenRedisScripts.FAMILY_ID, RefreshTokenRedisScripts.ROTATED_AT));
            if (!Arrays.asList(String.valueOf(session.memberId()), session.familyId(), null).equals(stored)) {
                return Optional.empty();
            }
            return epochMillis(redisTemplate.opsForValue().get(familyKey));
        });
    }

    @Override
    public RefreshTokenRotationResult rotate(RefreshTokenSession session, String newFingerprint, Instant now, RefreshTokenRotationPolicy policy) {
        List<String> keys = List.of(
            RefreshTokenRedisKeys.token(session.fingerprint()).value(),
            RefreshTokenRedisKeys.family(session.familyId()).value(),
            RefreshTokenRedisKeys.token(newFingerprint).value(),
            RefreshTokenRedisKeys.memberCutoff(session.memberId()).value()
        );
        List<Object> result = tokenStore.execute(() -> redisTemplate.execute(
            RefreshTokenRedisScripts.ROTATE, keys,
            String.valueOf(session.memberId()), session.familyId(), String.valueOf(now.toEpochMilli()),
            millis(policy.reuseGrace()), millis(policy.ttl()), String.valueOf(policy.maxSiblings()), millis(policy.familyMaxLifetime())
        ));
        return toRotationResult(result);
    }

    @Override
    public void revokeFamily(String familyId) {
        String familyKey = RefreshTokenRedisKeys.family(familyId).value();
        tokenStore.execute(() -> redisTemplate.delete(familyKey));
    }

    /** "최댓값으로만 올린다" 는 관리자 컷오프 스크립트와 같은 일이라 그 스크립트를 쓴다 — 키는 다르다. 이미 더 늦은 기준이 있으면(반환 0) 그것이 이 폐기도 덮는다. */
    @Override
    public void revokeMemberFamilies(long memberId, Instant revokedAt, Duration ttl) {
        List<String> keys = List.of(RefreshTokenRedisKeys.memberCutoff(memberId).value());
        tokenStore.execute(() -> redisTemplate.execute(AdminAccessCutoffRedisScripts.ADVANCE, keys, String.valueOf(revokedAt.toEpochMilli()), millis(ttl)));
    }

    /** 값 · 키는 예외에 싣지 않는다. 손상 판정은 회전 스크립트와 같은 규칙(정수 문자열)이다. */
    @Override
    public Optional<Instant> findMemberRevokedAt(long memberId) {
        String key = RefreshTokenRedisKeys.memberCutoff(memberId).value();
        String value = tokenStore.execute(() -> redisTemplate.opsForValue().get(key));
        if (value == null) {
            return Optional.empty();
        }
        return Optional.of(epochMillis(value).orElseThrow(() -> new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE)));
    }

    /** 없거나 정수 문자열이 아니면 빈 값. */
    private static Optional<Instant> epochMillis(String value) {
        return value != null && value.matches("[0-9]{1,18}") ? Optional.of(Instant.ofEpochMilli(Long.parseLong(value))) : Optional.empty();
    }

    /** 스크립트 반환 {@code {이름, TTL(ms)}} — 이름은 문자열, TTL 은 정수 응답(Long)이다. 모양이 다르면 스크립트와 코드가 어긋난 것이라 그대로 실패한다. */
    static RefreshTokenRotationResult toRotationResult(List<Object> result) {
        if (result == null || result.size() != 2 || !(result.get(0) instanceof String name) || !(result.get(1) instanceof Number ttlMillis)) {
            throw new IllegalStateException("refresh 토큰 회전 스크립트의 결과 모양이 다릅니다: " + result);
        }
        return new RefreshTokenRotationResult(RefreshTokenRotation.valueOf(name), Duration.ofMillis(ttlMillis.longValue()));
    }

    private static Optional<RefreshTokenSession> toSession(String fingerprint, List<Object> stored) {
        if (stored == null || stored.size() != 2 || !(stored.get(0) instanceof String memberId) || !(stored.get(1) instanceof String familyId)) {
            return Optional.empty();
        }
        try {
            RefreshTokenRedisKeys.family(familyId);
            return Optional.of(new RefreshTokenSession(fingerprint, Long.parseLong(memberId), familyId));
        } catch (IllegalArgumentException outOfRule) {
            return Optional.empty();
        }
    }

    private static String millis(Duration duration) {
        return String.valueOf(duration.toMillis());
    }
}
