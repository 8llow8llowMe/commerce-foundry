package com.commercefoundry.security.token.revocation;

import com.commercefoundry.redis.key.RedisKey;
import java.time.Instant;
import java.util.regex.Pattern;

/**
 * 회원의 로그인을 모두 폐기한 시각 키 ({@code auth:refresh-member-cutoff:{memberId}}, #1879 · #1939).
 *
 * <p>auth-service 가 비밀번호 재설정 · 소셜 연결 해제 · 탈퇴 때 쓰고 refresh 회전에서 읽는다. api-gateway 는 고객 access 토큰을 볼 때 읽는다
 * ({@code gateway.customer-access-cutoff.enabled}, 기본 끔). 값은 폐기 시각의 epoch milli 다.
 *
 * <p>읽는 규칙(1~18자리 숫자)과 판정({@link #isIssuedBeforeRevocation})은 auth 가 소셜 연결 · 해제와 탈퇴 앞에서 보는 것과 같다. 운영자 컷오프
 * ({@link AdminAccessCutoffKeys})는 숫자 규칙이 느슨하고 같은 시각에 발급한 토큰을 통과시키므로 합치지 않는다.
 */
public final class RefreshMemberCutoffKeys {

    private static final String OWNER = "auth";
    private static final String DOMAIN = "refresh-member-cutoff";
    private static final Pattern EPOCH_MILLI = Pattern.compile("[0-9]{1,18}");

    private RefreshMemberCutoffKeys() {
    }

    public static RedisKey of(long memberId) {
        return RedisKey.of(OWNER, DOMAIN, Long.toString(memberId));
    }

    /** Redis 값(epoch milli)을 시각으로 읽는다. 1~18자리 숫자가 아니면 {@link IllegalArgumentException} — 메시지에 값을 싣지 않는다. */
    public static Instant parseEpochMilli(String epochMilli) {
        if (epochMilli == null || !EPOCH_MILLI.matcher(epochMilli).matches()) {
            throw new IllegalArgumentException("refresh member cutoff 값이 epoch milli 가 아닙니다");
        }
        return Instant.ofEpochMilli(Long.parseLong(epochMilli));
    }

    /**
     * 폐기 전에 발급한 access 토큰으로 볼지. {@code iat} 는 초 단위로 버린 값이라 폐기와 <b>같은 초</b>에 발급한 토큰은 앞뒤를 가릴 수 없다 — 폐기 전으로 본다.
     *
     * @param accessIssuedAt access 토큰의 {@code iat}. 없으면 언제 발급했는지 몰라 폐기 전으로 본다
     */
    public static boolean isIssuedBeforeRevocation(Instant accessIssuedAt, Instant revokedAt) {
        return accessIssuedAt == null || !accessIssuedAt.isAfter(revokedAt);
    }
}
