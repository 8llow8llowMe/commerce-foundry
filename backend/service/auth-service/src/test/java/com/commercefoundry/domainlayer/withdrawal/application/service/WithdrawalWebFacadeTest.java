package com.commercefoundry.domainlayer.withdrawal.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.AccessTokenRevocationPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberRepositoryPort;
import com.commercefoundry.domainlayer.member.application.port.out.MemberWithdrawnEventPort;
import com.commercefoundry.domainlayer.member.application.port.out.SocialIdentityRepositoryPort;
import com.commercefoundry.domainlayer.member.application.service.processor.AuthTokenProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberSessionRevocationProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberWithdrawalProcessor;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberWithdrawalReconfirmationProcessor;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.domainlayer.shippingaddress.application.service.processor.ShippingAddressProcessor;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.item.WithdrawalBlockerItem;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.dto.response.WithdrawalPreviewResponse;
import com.commercefoundry.domainlayer.withdrawal.adapter.in.web.presenter.WithdrawalWebPresenter;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalErrorCode;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalException;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.MemberOrderObservationPort;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult.ClaimStatusCount;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult.OrderStatusCount;
import com.commercefoundry.domainlayer.withdrawal.application.service.processor.WithdrawalPreviewProcessor;
import com.commercefoundry.domainlayer.withdrawal.domain.model.ObservedOrderStatus;
import com.commercefoundry.domainlayer.withdrawal.domain.model.WithdrawalBlocker;
import com.commercefoundry.global.properties.WithdrawalProperties;
import com.commercefoundry.security.principal.MemberRole;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

/** 미리보기의 회원 확인 → 원격 관측 → 판정 → 응답 조립. 포트만 가짜이고 Processor · Presenter 는 실제다. 탈퇴 실행은 {@link WithdrawalWebFacadeWithdrawTest} 가 본다. */
class WithdrawalWebFacadeTest {

    private static final long MEMBER_ID = 4_611_686_018_427_387_904L;
    private static final Instant AT = Instant.parse("2026-12-01T00:00:00Z");

    private final MemberRepositoryPort memberRepositoryPort = mock(MemberRepositoryPort.class);
    private final SocialIdentityRepositoryPort socialIdentityRepositoryPort = mock(SocialIdentityRepositoryPort.class);
    private final MemberOrderObservationPort memberOrderObservationPort = mock(MemberOrderObservationPort.class);

    private WithdrawalWebFacade facade;

    @BeforeEach
    void setUp() {
        facade = facade(false);
    }

    private WithdrawalWebFacade facade(boolean enabled) {
        WithdrawalProperties properties = new WithdrawalProperties(enabled, true, Duration.ofMinutes(10));
        return new WithdrawalWebFacade(
            mock(MemberWithdrawalReconfirmationProcessor.class),
            new MemberWithdrawalProcessor(memberRepositoryPort, socialIdentityRepositoryPort, mock(MemberWithdrawnEventPort.class),
                mock(MemberSessionRevocationProcessor.class), mock(AuthTokenProcessor.class), mock(AccessTokenRevocationPort.class), Clock.systemUTC()),
            mock(ShippingAddressProcessor.class),
            new WithdrawalPreviewProcessor(memberOrderObservationPort, properties),
            new WithdrawalWebPresenter(),
            properties,
            mock(PlatformTransactionManager.class));
    }

    private void givenMember(Member member) {
        given(memberRepositoryPort.findById(MEMBER_ID)).willReturn(Optional.ofNullable(member));
    }

    private static Member customer() {
        return Member.signUp(MEMBER_ID, "a@example.com", "$2a$10$hash", "홍길동", null);
    }

    private static MemberOrderObservationQueryResult observation(String inProgressStatus, List<ClaimStatusCount> claims) {
        List<OrderStatusCount> orders = Arrays.stream(ObservedOrderStatus.values())
            .map(status -> new OrderStatusCount(status.name(), status.name().equals(inProgressStatus) ? 1 : 0))
            .toList();
        return new MemberOrderObservationQueryResult(AT, orders, claims);
    }

    @ParameterizedTest(name = "enabled={0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("활성 고객이면 order 관측으로 판정한 응답을 준다 — 막는 사유 · 제공자 이름은 스위치와 무관하고 enabled 만 스위치를 따른다")
    void preview(boolean enabled) {
        givenMember(customer());
        given(socialIdentityRepositoryPort.findProviders(MEMBER_ID)).willReturn(List.of(SocialProvider.KAKAO));
        given(memberOrderObservationPort.observe(MEMBER_ID)).willReturn(observation("PAID", List.of(new ClaimStatusCount("RETURN", "REFUND_FAILED", "WAITING", 1))));

        WithdrawalPreviewResponse response = facade(enabled).getMyWithdrawalPreview(MEMBER_ID);

        assertThat(response).isEqualTo(WithdrawalPreviewResponse.builder()
            .enabled(enabled)
            .withdrawable(false)
            .blockers(List.of(WithdrawalBlockerItem.builder().reason(WithdrawalBlocker.ORDER_IN_PROGRESS.toMetadata()).count(1).build(),
                WithdrawalBlockerItem.builder().reason(WithdrawalBlocker.REFUND_UNRESOLVED.toMetadata()).count(1).build()))
            .socialProviders(List.of("kakao"))
            .build());
    }

    @ParameterizedTest(name = "enabled={0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("막는 사유가 없으면 스위치와 무관하게 withdrawable=true · 빈 blockers 다")
    void withdrawable(boolean enabled) {
        givenMember(customer());
        given(socialIdentityRepositoryPort.findProviders(MEMBER_ID)).willReturn(List.of());
        given(memberOrderObservationPort.observe(MEMBER_ID)).willReturn(observation("PURCHASE_CONFIRMED", List.of()));

        WithdrawalPreviewResponse response = facade(enabled).getMyWithdrawalPreview(MEMBER_ID);

        assertThat(response.enabled()).isEqualTo(enabled);
        assertThat(response.withdrawable()).isTrue();
        assertThat(response.blockers()).isEmpty();
        assertThat(response.socialProviders()).isEmpty();
    }

    @Test
    @DisplayName("없는 회원 · 탈퇴 회원 · 운영자는 AUTH_003 이고 order 를 부르지 않는다")
    void notActiveCustomer() {
        List<Member> members = Arrays.asList(
            null,
            Member.restore(MEMBER_ID, "withdrawn@example.invalid", "invalid", "탈퇴 회원", null, MemberRole.CUSTOMER, 1L, null, AT),
            Member.admin(MEMBER_ID, "admin@example.com", "$2a$10$hash", "관리자"),
            Member.operator(MEMBER_ID, "staff@example.com", "$2a$10$hash", "스태프", MemberRole.STAFF));
        for (Member member : members) {
            givenMember(member);

            assertThatThrownBy(() -> facade.getMyWithdrawalPreview(MEMBER_ID))
                .isInstanceOfSatisfying(MemberException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.NOT_FOUND_MEMBER));
        }
        verify(memberOrderObservationPort, never()).observe(anyLong());
    }

    @Test
    @DisplayName("관측 실패는 AUTH_065 로 올라간다")
    void observationUnavailable() {
        givenMember(customer());
        given(socialIdentityRepositoryPort.findProviders(MEMBER_ID)).willReturn(List.of());
        given(memberOrderObservationPort.observe(MEMBER_ID)).willThrow(new WithdrawalException(WithdrawalErrorCode.WITHDRAWAL_CHECK_UNAVAILABLE));

        assertThatThrownBy(() -> facade.getMyWithdrawalPreview(MEMBER_ID))
            .isInstanceOfSatisfying(WithdrawalException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(WithdrawalErrorCode.WITHDRAWAL_CHECK_UNAVAILABLE));
    }

    @Test
    @DisplayName("Facade 에는 트랜잭션이 없고 회원 읽기 Processor 만 짧은 읽기 트랜잭션이다 — 원격 호출을 트랜잭션 밖에 둔다")
    void transactionBoundary() throws NoSuchMethodException {
        assertThat(WithdrawalWebFacade.class.isAnnotationPresent(Transactional.class)).isFalse();
        assertThat(WithdrawalWebFacade.class.getMethod("getMyWithdrawalPreview", long.class).isAnnotationPresent(Transactional.class)).isFalse();
        assertThat(WithdrawalPreviewProcessor.class.isAnnotationPresent(Transactional.class)).isFalse();
        assertThat(Arrays.stream(WithdrawalPreviewProcessor.class.getDeclaredMethods()).noneMatch(method -> method.isAnnotationPresent(Transactional.class))).isTrue();

        Method memberRead = MemberWithdrawalProcessor.class.getMethod("getActiveCustomerSocialProviders", long.class);
        assertThat(memberRead.getAnnotation(Transactional.class).readOnly()).isTrue();
    }
}
