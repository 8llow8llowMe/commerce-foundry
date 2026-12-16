package com.commercefoundry.domainlayer.member.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.security.principal.MemberRole;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class MemberWithdrawalProcessorTest {

    private static final long MEMBER_ID = 7L;
    private static final Instant AT = Instant.parse("2026-12-01T00:00:00Z");

    @Mock
    private MemberRepositoryPort memberRepositoryPort;

    @Mock
    private SocialIdentityRepositoryPort socialIdentityRepositoryPort;

    @InjectMocks
    private MemberWithdrawalProcessor processor;

    @Test
    @DisplayName("활성 고객이면 연결된 제공자를 중복 없이 제공자 선언 순서로 준다")
    void activeCustomer() {
        given(memberRepositoryPort.findById(MEMBER_ID)).willReturn(Optional.of(Member.signUp(MEMBER_ID, "a@example.com", "$2a$10$hash", "홍길동", null)));
        given(socialIdentityRepositoryPort.findProviders(MEMBER_ID)).willReturn(List.of(SocialProvider.NAVER, SocialProvider.KAKAO));

        assertThat(processor.getActiveCustomerSocialProviders(MEMBER_ID)).containsExactly(SocialProvider.KAKAO, SocialProvider.NAVER);
    }

    @Test
    @DisplayName("회원이 없으면 AUTH_003 이고 제공자를 읽지 않는다")
    void missing() {
        given(memberRepositoryPort.findById(MEMBER_ID)).willReturn(Optional.empty());

        assertNotFound();
    }

    @Test
    @DisplayName("탈퇴한 고객은 AUTH_003 이다")
    void withdrawn() {
        given(memberRepositoryPort.findById(MEMBER_ID)).willReturn(Optional.of(
            Member.restore(MEMBER_ID, "withdrawn@example.invalid", "invalid", "탈퇴 회원", null, MemberRole.CUSTOMER, 1L, null, AT)));

        assertNotFound();
    }

    @Test
    @DisplayName("운영자 계정은 AUTH_003 이다 — 고객 탈퇴 대상이 아니다")
    void operator() {
        given(memberRepositoryPort.findById(MEMBER_ID)).willReturn(Optional.of(Member.admin(MEMBER_ID, "admin@example.com", "$2a$10$hash", "관리자")));

        assertNotFound();
    }

    private void assertNotFound() {
        assertThatThrownBy(() -> processor.getActiveCustomerSocialProviders(MEMBER_ID))
            .isInstanceOfSatisfying(MemberException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.NOT_FOUND_MEMBER));
        verifyNoInteractions(socialIdentityRepositoryPort);
    }
}
