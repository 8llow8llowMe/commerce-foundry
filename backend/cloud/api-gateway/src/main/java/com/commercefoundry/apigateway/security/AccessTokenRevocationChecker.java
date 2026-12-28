package com.commercefoundry.apigateway.security;

import java.time.Instant;
import reactor.core.publisher.Mono;

/**
 * 로그아웃한 access 토큰(차단 목록)인지, 폐기 시각보다 먼저 발급했는지 확인한다. 차단 목록은 auth-service 가 로그아웃 때 쓰고 게이트웨이만 읽는다
 * ({@code security-guide.md} §7). 서비스는 전부 차단 목록을 보지 않는다.
 *
 * <p>저장소 장애는 오류 신호로 알린다. 통과시킬지(fail-open) 503 으로 끊을지(fail-closed)는 호출하는 쪽
 * ({@link RevocationCheckingAuthenticationManager})이 경로로 정한다.
 */
public interface AccessTokenRevocationChecker {

    /** @param jti access 토큰의 {@code jti}. 차단돼 있으면 {@code true}. */
    Mono<Boolean> isRevoked(String jti);

    /**
     * 관리자 access 컷오프 (#193). 키가 없으면 empty. 토큰 {@code iat} 가 이 시각보다 이르면 차단한다.
     * 기본은 컷오프 없음 — 로그아웃 차단만 보는 스텁이 그대로 컴파일되게.
     */
    default Mono<Instant> adminAccessCutoff(long memberId) {
        return Mono.empty();
    }

    /**
     * 회원의 로그인을 모두 폐기한 시각 (#1939). 폐기한 적이 없으면 empty. 고객 토큰 {@code iat} 가 이 시각과 같은 초이거나 이르면 차단한다.
     * 저장된 값이 손상됐으면 empty 가 아니라 오류 신호다 — 폐기한 적 없는 회원과 섞이지 않게. 기본은 폐기 없음이다.
     */
    default Mono<Instant> customerAccessCutoff(long memberId) {
        return Mono.empty();
    }
}
