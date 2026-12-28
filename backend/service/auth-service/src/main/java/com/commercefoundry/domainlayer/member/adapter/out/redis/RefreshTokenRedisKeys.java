package com.commercefoundry.domainlayer.member.adapter.out.redis;

import com.commercefoundry.redis.key.RedisKey;
import com.commercefoundry.security.token.revocation.RefreshMemberCutoffKeys;

/**
 * refresh 토큰 키 ({@code coding-conventions.md} §9-7). 토큰 · family 는 auth 안에서만 읽고 쓰는 키라 auth 의 이 함수 하나로만 만든다.
 *
 * <ul>
 *   <li>{@code auth:refresh-token:{fingerprint}} — HASH {@code {memberId, familyId, rotatedAt?, siblings?}}. 원문이 아니라 SHA-256 지문(base64url 43자)이다.</li>
 *   <li>{@code auth:refresh-family:{familyId}} — STRING 최초 로그인 시각(epoch ms). 있으면 그 family 의 토큰이 살아 있다. 지우면 모두 무효다.
 *       회전해도 값은 그대로다 — 절대 수명을 재는 기준이다.</li>
 *   <li>{@code auth:refresh-member-cutoff:{memberId}} — STRING 회원 전체 폐기 시각(epoch ms, #1879). 로그인 시각이 이 값 이하인 family 는 회전하지 못한다.
 *       TTL 은 절대 수명 + 허용 시계 오차다.</li>
 * </ul>
 *
 * <p>토큰 · family 의 TTL 은 둘 다 {@code min(refresh 토큰 TTL, family 절대 수명까지 남은 시간)} 이고 쓰는 스크립트 안에서 함께 준다 ({@link RefreshTokenRedisScripts}).
 */
final class RefreshTokenRedisKeys {

    private static final String OWNER = "auth";

    private RefreshTokenRedisKeys() {
    }

    static RedisKey token(String fingerprint) {
        return RedisKey.of(OWNER, "refresh-token", fingerprint);
    }

    static RedisKey family(String familyId) {
        return RedisKey.of(OWNER, "refresh-family", familyId);
    }

    /** api-gateway 도 읽는 키라(#1939) 형식은 security-core 의 키 함수가 정한다. */
    static RedisKey memberCutoff(long memberId) {
        return RefreshMemberCutoffKeys.of(memberId);
    }
}
