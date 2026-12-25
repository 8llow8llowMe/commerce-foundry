package com.commercefoundry.domainlayer.member.adapter.out.redis;

import com.commercefoundry.domainlayer.member.domain.model.CustomerPasswordResetAttempt;
import com.commercefoundry.redis.key.RedisKey;

/**
 * 고객 비밀번호 재설정 키 ({@code coding-conventions.md} §9-7, #1879). auth 의 이 함수로만 만든다.
 *
 * <ul>
 *   <li>{@code auth:customer-password-reset:{fingerprint}} — STRING {@code {memberId}:{비밀번호 해시의 SHA-256}}. 키는 토큰 원문이 아니라 SHA-256 지문이다.
 *       운영자 링크({@code auth:admin-password-reset:*})와 접두어가 달라 서로의 토큰으로 권한을 찾지 못한다</li>
 *   <li>{@code auth:customer-password-reset-request-client:{clientSubject}} · {@code ...-request-email:{emailHmac}} · {@code ...-request-global:all} ·
 *       {@code auth:customer-password-reset-use-client:{clientSubject}} — STRING 창 안의 시도 수</li>
 * </ul>
 */
final class CustomerPasswordResetRedisKeys {

    private static final String OWNER = "auth";
    private static final String GLOBAL = "all";

    private CustomerPasswordResetRedisKeys() {
    }

    static RedisKey grant(String fingerprint) {
        return RedisKey.of(OWNER, "customer-password-reset", fingerprint);
    }

    /** @param keySubject 이메일 차원이면 이메일의 HMAC 이다. 원문을 넘기지 않는다. 전체 차원은 보지 않는다 */
    static RedisKey attempt(CustomerPasswordResetAttempt attempt, String keySubject) {
        return switch (attempt) {
            case REQUEST_CLIENT -> RedisKey.of(OWNER, "customer-password-reset-request-client", keySubject);
            case REQUEST_EMAIL -> RedisKey.of(OWNER, "customer-password-reset-request-email", keySubject);
            case REQUEST_GLOBAL -> RedisKey.of(OWNER, "customer-password-reset-request-global", GLOBAL);
            case USE_CLIENT -> RedisKey.of(OWNER, "customer-password-reset-use-client", keySubject);
        };
    }
}
