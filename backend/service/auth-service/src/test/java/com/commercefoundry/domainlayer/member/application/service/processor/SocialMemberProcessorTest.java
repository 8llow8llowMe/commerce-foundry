package com.commercefoundry.domainlayer.member.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProfile;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** 토큰 발급 직전 재확인의 거절 분기 (#1894). 실제 잠금과 겹침은 {@code SocialOnlyAccountPersistenceTest} 가 본다. */
class SocialMemberProcessorTest {

    private static final long MEMBER_ID = 101L;
    private static final SocialProfile PROFILE = new SocialProfile(SocialProvider.KAKAO, "subject", "customer@example.com", true, "홍길동");
    private static final Member CUSTOMER = Member.socialSignUp(MEMBER_ID, "customer@example.com", "hash", "홍길동");

    private final SocialIdentityRepositoryPort identities = mock(SocialIdentityRepositoryPort.class);
    private final MemberRepositoryPort members = mock(MemberRepositoryPort.class);
    private final SocialMemberProcessor processor = new SocialMemberProcessor(identities, members, null, null, null, null, null);

    @Test
    @DisplayName("회원을 잠근 뒤에 연결을 읽고, 그대로면 잠근 행의 회원을 돌려준다")
    void readsTheLinkAfterLocking() {
        given(members.findByIdForUpdate(MEMBER_ID)).willReturn(Optional.of(CUSTOMER));
        given(identities.findMemberId(PROFILE.provider(), PROFILE.subject())).willReturn(Optional.of(MEMBER_ID));

        assertThat(processor.revalidate(MEMBER_ID, PROFILE)).isSameAs(CUSTOMER);

        InOrder order = inOrder(members, identities);
        order.verify(members).findByIdForUpdate(MEMBER_ID);
        order.verify(identities).findMemberId(PROFILE.provider(), PROFILE.subject());
    }

    @Test
    @DisplayName("연결이 사라졌거나 그 사이 다른 회원 것이 됐으면 AUTH_057")
    void rejectsWhenTheLinkIsNoLongerThisMembers() {
        given(members.findByIdForUpdate(MEMBER_ID)).willReturn(Optional.of(CUSTOMER));
        given(identities.findMemberId(any(), any())).willReturn(Optional.empty(), Optional.of(MEMBER_ID + 1));

        assertRejected(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT);
        assertRejected(MemberErrorCode.SOCIAL_IDENTITY_CONFLICT);
    }

    @Test
    @DisplayName("잠근 회원이 없거나 활성 고객이 아니면 연결이 남아 있어도 AUTH_001")
    void rejectsWhenTheMemberIsNotAnActiveCustomer() {
        Member inactive = mock(Member.class);
        given(inactive.isActiveCustomer()).willReturn(false);
        given(members.findByIdForUpdate(MEMBER_ID)).willReturn(Optional.empty(), Optional.of(inactive));
        given(identities.findMemberId(any(), any())).willReturn(Optional.of(MEMBER_ID));

        assertRejected(MemberErrorCode.LOGIN_FAILED);
        assertRejected(MemberErrorCode.LOGIN_FAILED);
    }

    private void assertRejected(MemberErrorCode expected) {
        assertThatThrownBy(() -> processor.revalidate(MEMBER_ID, PROFILE))
            .isInstanceOfSatisfying(MemberException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(expected));
    }
}
