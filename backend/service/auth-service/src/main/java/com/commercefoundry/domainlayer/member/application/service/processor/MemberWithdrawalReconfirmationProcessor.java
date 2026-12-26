package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.RefreshTokenStorePort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenFormat;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 탈퇴(#884) 전 본인 재확인. withdrawal 컨텍스트의 Facade 가 <b>트랜잭션 밖에서</b> 부른다 — Redis 와 BCrypt 가 섞여 있어 DB 커넥션을 쥔 채 기다리지 않게 한다.
 * 통과한 뒤 바뀐 것은 회원 행을 잠근 {@link MemberWithdrawalProcessor#lockForWithdrawal} 이 다시 본다.
 */
@Component
@RequiredArgsConstructor
public class MemberWithdrawalReconfirmationProcessor {

    private final MemberSessionRevocationProcessor memberSessionRevocationProcessor;
    private final MemberLoginProcessor memberLoginProcessor;
    private final SocialAccountReauthenticationProcessor socialAccountReauthenticationProcessor;
    private final RefreshTokenStorePort refreshTokenStorePort;
    private final OpaqueTokenGenerator opaqueTokenGenerator;
    private final Clock clock;

    /**
     * 비밀번호를 쓰는 회원은 현재 비밀번호로, 소셜 전용 회원은 최근 로그인으로 확인한다. 소셜 전용 회원은 시도 계수기와 BCrypt 를 쓰지 않는다.
     *
     * <p>최근 로그인을 증명하지 못한 것만 예외가 아니라 빈 값이다. 탈퇴에만 있는 거절이라 오류 코드를 부르는 컨텍스트가 정하고, 다른 컨텍스트의 Facade 는 이 컨텍스트의
     * 예외를 받아 번역할 수 없다({@code architecture-guide.md} §3).
     *
     * @param accessIssuedAt access 토큰의 {@code iat}
     * @param currentPassword 소셜 전용 회원이면 보지 않는다
     * @param refreshToken 비밀번호를 쓰는 회원이면 보지 않는다
     * @param recentLoginWindow 최근 로그인으로 보는 기간. 딱 이만큼 지난 로그인까지 받는다
     * @return 재확인한 회원 — {@link MemberWithdrawalProcessor#lockForWithdrawal} 에 그대로 넘긴다. 빈 값은 소셜 전용 회원이 최근 로그인을 증명하지 못했다는 뜻이다
     * @throws MemberException {@link MemberErrorCode#REFRESH_TOKEN_INVALID} — 회원 전체 폐기 전의 access 다. {@link MemberErrorCode#NOT_FOUND_MEMBER} — 회원이 없거나 활성 고객이 아니다.
     *                         {@link MemberErrorCode#SOCIAL_REAUTH_FAILED} — 비밀번호가 비었거나(시도로 세지 않는다) 틀렸다. {@link MemberErrorCode#SOCIAL_REAUTH_LIMITED} — 시도 한도 초과.
     *                         {@link MemberErrorCode#SOCIAL_REAUTH_UNAVAILABLE} — 시도 제한이 꺼진 환경이다. {@link MemberErrorCode#TOKEN_STORE_UNAVAILABLE} — 저장소 장애
     */
    public Optional<Member> reconfirm(long memberId, Instant accessIssuedAt, String currentPassword, String refreshToken, Duration recentLoginWindow) {
        memberSessionRevocationProcessor.requireIssuedAfterRevocation(memberId, accessIssuedAt);
        Member member = memberLoginProcessor.findCustomer(memberId).orElseThrow(() -> new MemberException(MemberErrorCode.NOT_FOUND_MEMBER));
        if (member.isSocialOnly()) {
            return loggedInRecently(memberId, refreshToken, recentLoginWindow) ? Optional.of(member) : Optional.empty();
        }
        if (currentPassword == null || currentPassword.isBlank()) {
            throw new MemberException(MemberErrorCode.SOCIAL_REAUTH_FAILED);
        }
        return Optional.of(socialAccountReauthenticationProcessor.authenticate(memberId, currentPassword));
    }

    /**
     * refresh 토큰이 이 회원의 최근 로그인에서 나왔는가. access 의 {@code iat} 는 재발급 때마다 새로워져 쓸 수 없고, family 의 로그인 시각은 회전해도 그대로다.
     * 소셜 전용 회원의 family 는 모두 소셜 로그인으로 생긴다 — 비밀번호 로그인이 거절되기 때문이다.
     */
    private boolean loggedInRecently(long memberId, String refreshToken, Duration window) {
        if (!RefreshTokenFormat.isWellFormed(refreshToken)) {
            return false;
        }
        Instant now = clock.instant();
        return refreshTokenStorePort.findSession(opaqueTokenGenerator.fingerprint(refreshToken))
            .filter(session -> session.memberId() == memberId)
            .flatMap(refreshTokenStorePort::findLoginAt)
            .filter(loginAt -> !loginAt.isBefore(now.minus(window)) && !loginAt.isAfter(now.plus(RefreshTokenRotationPolicy.CLOCK_SKEW)))
            .filter(loginAt -> refreshTokenStorePort.findMemberRevokedAt(memberId).filter(revokedAt -> !loginAt.isAfter(revokedAt)).isEmpty())
            .isPresent();
    }
}
