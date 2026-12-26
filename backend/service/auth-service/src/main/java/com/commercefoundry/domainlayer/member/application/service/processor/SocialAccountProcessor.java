package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.*;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountDisconnectionInfo;
import com.commercefoundry.domainlayer.member.application.info.SocialAccountsInfo;
import com.commercefoundry.domainlayer.member.application.port.out.*;
import com.commercefoundry.domainlayer.member.domain.model.*;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class SocialAccountProcessor {
    private final MemberRepositoryPort members;
    private final SocialIdentityRepositoryPort identities;
    private final SnowflakeIdGenerator ids;
    private final MemberSessionRevocationProcessor revocation;

    @Transactional(readOnly = true)
    public SocialAccountsInfo list(long memberId) {
        Member member = requireCustomer(members.findById(memberId));
        return new SocialAccountsInfo(member.passwordEnabled(), identities.findProviders(memberId));
    }

    /**
     * Member lock serializes same-member retries; unique keys arbitrate different-member races.
     *
     * <p>비밀번호 재설정(#1879)과 연결 해제(#1895)는 같은 회원 행을 잠근 채 폐기 시각을 쓴다. 잠근 뒤에 읽으므로 먼저 끝난 쪽은 반드시 보이고, 그 전 access 토큰의 연결은 남지 않는다.
     * 그래서 이 Redis 읽기는 트랜잭션 안에 둔다(명시적 보안 예외, {@code security-guide.md} §13-1). 읽지 못하면 연결하지 않는다.
     *
     * <p>소셜 전용 계정(#1894)은 가입한 소셜 하나만 쓴다. 시작에서 거절하지만 잠근 행에서 다시 본다 — 같은 소셜의 재연결도 거절한다.
     */
    @Transactional(timeout = 5)
    public SocialAccountsInfo link(long memberId, Instant accessIssuedAt, SocialProfile profile) {
        Member member = requireCustomer(members.findByIdForUpdate(memberId));
        if (member.isSocialOnly()) {
            throw new MemberException(MemberErrorCode.SOCIAL_ONLY_ACCOUNT);
        }
        revocation.requireIssuedAfterRevocation(memberId, accessIssuedAt);
        var owner = identities.findMemberId(profile.provider(), profile.subject());
        if (owner.isPresent()) {
            if (owner.get() != memberId) {
                throw new MemberException(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT);
            }
            return new SocialAccountsInfo(member.passwordEnabled(), identities.findProviders(memberId));
        }
        if (identities.findSubject(memberId, profile.provider()).isPresent()) {
            throw new MemberException(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT);
        }
        identities.append(ids.generateId(), memberId, profile.provider(), profile.subject());
        return new SocialAccountsInfo(member.passwordEnabled(), identities.findProviders(memberId));
    }

    /**
     * 연결을 지우고 그 회원의 refresh 토큰을 모두 폐기한다 (#1895). 지울 연결이 없으면 폐기하지 않는다. 잠금 순서와 경합은 {@code security-guide.md} §13-1.
     *
     * <p>폐기 시각을 해시보다 먼저 본다 — 재설정과 겹쳤으면 "비밀번호가 틀렸다" 가 아니라 다시 로그인하는 것이 맞다.
     * 폐기는 <b>마지막</b>이다 — 뒤에 질의가 남으면 Redis 지연으로 5초를 넘겨 폐기만 되고 롤백될 수 있다.
     *
     * @param authenticated 이 요청이 비밀번호를 비교한 회원
     * @throws MemberException {@link MemberErrorCode#NOT_FOUND_MEMBER} — 회원이 없거나 활성 고객이 아니다. {@link MemberErrorCode#SOCIAL_ONLY_ACCOUNT} — 유일한 로그인 수단이다.
     *                         {@link MemberErrorCode#REFRESH_TOKEN_INVALID} — 폐기 전 access 다. {@link MemberErrorCode#SOCIAL_REAUTH_FAILED} — 비교한 뒤 비밀번호가 바뀌었다.
     *                         {@link MemberErrorCode#TOKEN_STORE_UNAVAILABLE} — 폐기 시각을 읽거나 쓰지 못했다. 연결은 그대로다
     */
    @Transactional(timeout = 5)
    public SocialAccountDisconnectionInfo disconnect(Member authenticated, Instant accessIssuedAt, SocialProvider provider) {
        Member member = requireCustomer(members.findByIdForUpdate(authenticated.id()));
        if (member.isSocialOnly()) {
            throw new MemberException(MemberErrorCode.SOCIAL_ONLY_ACCOUNT);
        }
        revocation.requireIssuedAfterRevocation(member.id(), accessIssuedAt);
        if (!member.passwordHash().equals(authenticated.passwordHash())) {
            throw new MemberException(MemberErrorCode.SOCIAL_REAUTH_FAILED);
        }
        boolean disconnected = identities.deleteByMemberIdAndProvider(member.id(), provider) > 0;
        var remaining = new SocialAccountsInfo(member.passwordEnabled(), identities.findProviders(member.id()));
        if (disconnected) {
            revocation.revokeAll(member.id());
        }
        return new SocialAccountDisconnectionInfo(remaining, disconnected);
    }

    // A withdrawn customer (#884) is answered like a missing member, so a still-valid access token cannot list, attach or remove identities.
    private Member requireCustomer(java.util.Optional<Member> member) {
        return member.filter(Member::isActiveCustomer).orElseThrow(() -> new MemberException(MemberErrorCode.NOT_FOUND_MEMBER));
    }
}
