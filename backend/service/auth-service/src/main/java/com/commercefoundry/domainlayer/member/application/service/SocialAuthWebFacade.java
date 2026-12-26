package com.commercefoundry.domainlayer.member.application.service;

import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.AuthTokenResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.dto.response.SocialAuthorizationResponse;
import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.AuthWebPresenter;
import com.commercefoundry.domainlayer.member.adapter.in.web.presenter.SocialWebPresenter;
import com.commercefoundry.domainlayer.member.application.command.SocialLoginCommand;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.port.in.SocialAuthWebUseCase;
import com.commercefoundry.domainlayer.member.application.service.processor.AuthTokenProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.SocialMemberProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.SocialAuthorizationProcessor;
import com.commercefoundry.domainlayer.member.domain.model.SocialProfile;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionTimedOutException;

@Service
@RequiredArgsConstructor
public class SocialAuthWebFacade implements SocialAuthWebUseCase {
    private final SocialAuthorizationProcessor authorization;
    private final SocialMemberProcessor members;
    private final AuthTokenProcessor tokens;
    private final AuthWebPresenter tokenPresenter;
    private final SocialWebPresenter socialPresenter;
    private final Clock clock;

    @Override
    public SocialAuthorizationResponse authorize(String provider) {
        return socialPresenter.toResponse(authorization.authorize(provider));
    }

    /**
     * provider HTTP · Redis · BCrypt는 트랜잭션 밖, 조회와 등록만 Processor 트랜잭션으로 좁힌다.
     * 로그인 시각은 비밀번호 로그인과 같이 회원을 조회하기 전에 잰다 — 조회와 저장 사이에 끝난 비밀번호 재설정(#1879)이 이 로그인도 끊게.
     * 토큰 발급 직전에 회원 행을 잠가 연결을 다시 본다 — 재설정이나 연결 해제(#1895)가 지우는 중인 연결로는 로그인되지 않는다(#1894). 가입 · 경합 뒤 재조회도 같은 길을 지난다.
     */
    @Override
    public AuthTokenResponse login(String provider, SocialLoginCommand command) {
        SocialProfile profile = authorization.authenticate(provider, command.code(), command.state(), command.verifier());
        Instant loginStartedAt = clock.instant();
        Member member = members.find(profile).orElseGet(() -> register(profile, command));
        return tokenPresenter.toTokenResponse(tokens.issueForLogin(revalidate(member, profile), loginStartedAt));
    }

    private Member revalidate(Member member, SocialProfile profile) {
        try {
            return members.revalidate(member.id(), profile);
        } catch (QueryTimeoutException | TransactionTimedOutException | PessimisticLockingFailureException contention) {
            throw new MemberException(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT, contention);
        }
    }

    private Member register(SocialProfile profile, SocialLoginCommand command) {
        try {
            return members.register(profile, command.agreements(), members.hashRandomPassword());
        } catch (MemberException conflict) {
            if (conflict.getErrorCode() != MemberErrorCode.DUPLICATE_EMAIL
                && conflict.getErrorCode() != MemberErrorCode.SOCIAL_IDENTITY_CONFLICT) {
                throw conflict;
            }
            // 실패한 등록 트랜잭션이 프록시 밖에서 끝난 뒤 새 트랜잭션으로 동일 subject만 재조회한다.
            return members.find(profile).orElseThrow(() -> conflict);
        }
    }
}