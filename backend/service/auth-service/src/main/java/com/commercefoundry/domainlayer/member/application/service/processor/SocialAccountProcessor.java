package com.commercefoundry.domainlayer.member.application.service.processor;

import com.commercefoundry.domainlayer.member.application.exception.*;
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
     * <p>비밀번호 재설정(#1879)은 같은 회원 행을 잠근 채 폐기 시각을 쓴다. 잠근 뒤에 읽으므로 먼저 끝난 재설정은 반드시 보이고, 재설정 전 access 토큰의 연결은 남지 않는다.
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

    // A withdrawn customer (#884) is answered like a missing member, so a still-valid access token cannot list or attach identities.
    private Member requireCustomer(java.util.Optional<Member> member) {
        return member.filter(Member::isActiveCustomer).orElseThrow(() -> new MemberException(MemberErrorCode.NOT_FOUND_MEMBER));
    }
}
