package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.RefreshTokenStorePort;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 고객 세션을 한꺼번에 끊는 시각의 쓰기와 확인 (#1879, {@code security-guide.md} §13-2). refresh 는 회전할 때 저장소가 이 시각을 보고 거절한다.
 * access 는 게이트웨이가 {@code gateway.customer-access-cutoff.enabled}(기본 끔, #1939)를 켰을 때만 이 시각으로 막는다. 꺼져 있으면 만료까지 유효하다.
 * 스위치와 상관없이 인증 수단을 바꾸는 일(소셜 연결 · 해제)과 탈퇴(#884)는 {@link #requireIssuedAfterRevocation} 으로 막는다.
 */
@Component
@RequiredArgsConstructor
public class MemberSessionRevocationProcessor {

    private final RefreshTokenStorePort refreshTokenStorePort;
    private final RefreshTokenRotationPolicy rotationPolicy;
    private final Clock clock;

    /**
     * 지금까지의 로그인을 모두 폐기한다. 회원 행을 잠근 트랜잭션 안에서 부른다.
     *
     * <p>두 번 쓴다. 첫 쓰기부터 회전이 거절된다. 그 직전에 회전을 마친 재발급의 access 는 발급 시각이 첫 기준보다 늦을 수 있어, 첫 쓰기가 끝난 뒤의 시각으로
     * 한 번 더 올려 덮는다. 시각은 뒤로 돌아가지 않으므로 같은 값이어도 괜찮다.
     *
     * <p>폐기한 family 는 다시 회전하지 못해 refresh TTL(절대 수명 이하) 안에 사라진다. 그때까지 기준 시각을 남긴다.
     *
     * @throws MemberException {@link MemberErrorCode#TOKEN_STORE_UNAVAILABLE} — 부르는 쪽은 비밀번호 변경 · 연결 삭제 · 탈퇴도 롤백한다
     */
    public void revokeAll(long memberId) {
        Duration ttl = rotationPolicy.familyMaxLifetime().plus(RefreshTokenRotationPolicy.CLOCK_SKEW);
        refreshTokenStorePort.revokeMemberFamilies(memberId, clock.instant(), ttl);
        refreshTokenStorePort.revokeMemberFamilies(memberId, clock.instant(), ttl);
    }

    /**
     * 폐기 시각 뒤에 발급한 access 토큰인지 본다. {@code iat} 는 초 단위로 버린 값이라 폐기와 <b>같은 초</b>에 발급한 토큰은 앞뒤를 가릴 수 없고, 모두 거절한다 —
     * 옛 토큰을 통과시키지 않는 쪽이다. 폐기 직후 1초 안에 로그인한 고객은 재발급(BFF 가 401 에 한 번 한다)하면 통과한다.
     *
     * @param accessIssuedAt access 토큰의 {@code iat}. 없으면 폐기 기록이 있는 회원은 거절한다
     * @throws MemberException {@link MemberErrorCode#REFRESH_TOKEN_INVALID} — 폐기 전 토큰이다. 401 이라 BFF 가 재발급하고, 옛 refresh 도 거절돼 로그인 화면으로 간다.
     *                         {@link MemberErrorCode#TOKEN_STORE_UNAVAILABLE} — 폐기 시각을 읽지 못했다. 통과시키지 않는다
     */
    public void requireIssuedAfterRevocation(long memberId, Instant accessIssuedAt) {
        refreshTokenStorePort.findMemberRevokedAt(memberId).ifPresent(revokedAt -> {
            if (accessIssuedAt == null || !accessIssuedAt.isAfter(revokedAt)) {
                throw new MemberException(MemberErrorCode.REFRESH_TOKEN_INVALID);
            }
        });
    }
}
