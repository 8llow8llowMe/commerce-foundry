package com.commercefoundry.apigateway.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 회원의 로그인을 모두 폐기한 시각보다 먼저 발급한 고객 access 토큰을 게이트웨이가 막을지 ({@code security-guide.md} §7-1-1, #1939).
 *
 * <p>끄면(기본) 폐기 시각을 읽지 않고, 폐기 전에 발급한 고객 access 토큰은 만료까지 통과한다. 켜면 고객 요청마다 Redis 를 한 번 더 읽는다(차단 목록 조회와 동시에).
 * 운영자 토큰은 이 값과 상관없이 운영자 컷오프(#193)를 본다. 불리언이 아니거나 빈 값이면 기동하지 않는다.
 *
 * @param enabled 고객 access 토큰을 회원 폐기 시각으로 막을지. 기본 끔
 */
@ConfigurationProperties(prefix = "gateway.customer-access-cutoff")
public record GatewayCustomerAccessCutoffProperties(
    @DefaultValue("false") boolean enabled
) {
}
