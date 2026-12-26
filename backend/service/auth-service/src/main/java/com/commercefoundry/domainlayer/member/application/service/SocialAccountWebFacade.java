package com.commercefoundry.domainlayer.member.application.service;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.*;
import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.*;
import com.commercefoundry.domainlayer.member.application.port.in.SocialAccountWebUseCase;
import com.commercefoundry.domainlayer.member.application.service.processor.*;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.TransactionTimedOutException;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;

@Slf4j
@Service
@RequiredArgsConstructor
public class SocialAccountWebFacade implements SocialAccountWebUseCase {
    private final MemberSessionRevocationProcessor revocation;
    private final SocialAccountReauthenticationProcessor reauthentication;
    private final SocialAuthorizationProcessor authorization;
    private final SocialAccountProcessor accounts;
    private final SocialAccountWebPresenter presenter;
    private final SocialWebPresenter authorizationPresenter;

    @Override
    public SocialAccountsResponse list(long memberId) { return presenter.toResponse(accounts.list(memberId)); }

    /** 비밀번호 재설정(#1879)이나 연결 해제(#1895) 전에 받은 access 토큰이면 재인증도 하지 않는다. */
    @Override
    public SocialAuthorizationResponse authorize(long memberId, Instant accessIssuedAt, String provider, String currentPassword) {
        revocation.requireIssuedAfterRevocation(memberId, accessIssuedAt);
        reauthentication.authenticate(memberId, currentPassword);
        return authorizationPresenter.toResponse(authorization.authorizeLink(memberId, provider));
    }

    /**
     * state 저장소와 provider HTTP 는 짧은 {@code accounts.link} 트랜잭션 밖에서 끝난다. 폐기 시각은 두 번 본다 — 여기서는 state 를 소비하기 전에 거절해
     * 재발급한 토큰으로 같은 state 를 다시 쓸 수 있게 하고, {@code accounts.link} 는 회원 행을 잠근 뒤 다시 본다(그 사이 끝난 재설정까지 잡는 판정).
     */
    @Override
    public SocialAccountsResponse link(long memberId, Instant accessIssuedAt, String provider, String code, String state, String verifier) {
        revocation.requireIssuedAfterRevocation(memberId, accessIssuedAt);
        var profile = authorization.authenticateLink(memberId, provider, code, state, verifier);
        try {
            return presenter.toResponse(accounts.link(memberId, accessIssuedAt, profile));
        } catch (QueryTimeoutException | TransactionTimedOutException | PessimisticLockingFailureException conflict) {
            // The processor proxy has rolled back before translating lock failures.
            throw new MemberException(MemberErrorCode.MEMBER_UPDATE_CONFLICT);
        }
    }

    /**
     * 재인증(HMAC 계수 · BCrypt)은 짧은 {@code accounts.disconnect} 트랜잭션 밖이다. 제공자 이름은 계수 전에 해석만 한다 — 소셜 로그인 기능을 꺼도 해제할 수 있어야 한다.
     * 폐기 시각은 계수 전에 한 번, 회원 행을 잠근 뒤 다시 본다 — 뒤의 확인이 그 사이 끝난 재설정 · 다른 해제까지 잡는 판정이다.
     */
    @Override
    public SocialAccountDisconnectionResponse disconnect(long memberId, Instant accessIssuedAt, String provider, String currentPassword) {
        revocation.requireIssuedAfterRevocation(memberId, accessIssuedAt);
        SocialProvider target = authorization.resolve(provider);
        Member authenticated = reauthentication.authenticate(memberId, currentPassword);
        try {
            var result = accounts.disconnect(authenticated, accessIssuedAt, target);
            log.info("social account disconnected: memberId={}, provider={}, sessionsRevoked={}", memberId, target, result.sessionsRevoked());
            return presenter.toResponse(result);
        } catch (QueryTimeoutException | TransactionTimedOutException | PessimisticLockingFailureException conflict) {
            throw new MemberException(MemberErrorCode.MEMBER_UPDATE_CONFLICT);
        }
    }
}
