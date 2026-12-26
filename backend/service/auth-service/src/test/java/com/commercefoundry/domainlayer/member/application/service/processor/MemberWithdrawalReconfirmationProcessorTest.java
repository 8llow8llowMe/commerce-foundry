package com.commercefoundry.domainlayer.member.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotation;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenSession;
import com.commercefoundry.security.issuer.OpaqueTokenGenerator;
import com.commercefoundry.support.InMemoryRefreshTokenStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 탈퇴 전 본인 재확인 (#884). 저장소는 Lua 와 같은 판정을 하는 대역이고, 비밀번호 재확인과 회원 조회만 가짜다. */
class MemberWithdrawalReconfirmationProcessorTest {

    private static final long MEMBER_ID = 7L;
    private static final String FAMILY_ID = "family-1";
    private static final Instant NOW = Instant.parse("2026-12-26T03:00:00Z");
    private static final Duration WINDOW = Duration.ofMinutes(10);
    private static final RefreshTokenRotationPolicy POLICY = new RefreshTokenRotationPolicy(Duration.ofSeconds(30), 3, Duration.ofDays(14), Duration.ofDays(30));
    private static final Member PASSWORD_MEMBER = Member.signUp(MEMBER_ID, "a@example.com", "$2a$10$hash", "홍길동", null);
    private static final Member SOCIAL_MEMBER = Member.socialSignUp(MEMBER_ID, "a@example.com", "$2a$10$hash", "홍길동");

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final InMemoryRefreshTokenStore store = new InMemoryRefreshTokenStore();
    private final OpaqueTokenGenerator tokens = new OpaqueTokenGenerator();
    private final MemberLoginProcessor memberLoginProcessor = mock(MemberLoginProcessor.class);
    private final SocialAccountReauthenticationProcessor reauthentication = mock(SocialAccountReauthenticationProcessor.class);
    private final MemberWithdrawalReconfirmationProcessor processor = new MemberWithdrawalReconfirmationProcessor(
        new MemberSessionRevocationProcessor(store, POLICY, clock), memberLoginProcessor, reauthentication, store, tokens, clock);

    @Test
    @DisplayName("회원이 없거나 활성 고객이 아니면 AUTH_003 이고 비밀번호를 보지 않는다")
    void notActiveCustomer() {
        given(memberLoginProcessor.findCustomer(MEMBER_ID)).willReturn(Optional.empty());

        assertRejected("raw-password-1", null, MemberErrorCode.NOT_FOUND_MEMBER);
        verifyNoInteractions(reauthentication);
    }

    @Test
    @DisplayName("회원 전체 폐기 전 access 면 회원 조회 · 비밀번호 확인보다 먼저 AUTH_011 이다")
    void accessIssuedBeforeRevocation() {
        store.revokeMemberFamilies(MEMBER_ID, NOW, Duration.ofDays(30));

        assertRejected("raw-password-1", null, MemberErrorCode.REFRESH_TOKEN_INVALID);
        verifyNoInteractions(memberLoginProcessor, reauthentication);
    }

    @Test
    @DisplayName("폐기 시각을 읽지 못하면 통과시키지 않는다 — AUTH_013")
    void storeOutage() {
        store.unavailable = true;

        assertRejected("raw-password-1", null, MemberErrorCode.TOKEN_STORE_UNAVAILABLE);
        verifyNoInteractions(memberLoginProcessor, reauthentication);
    }

    @Nested
    @DisplayName("비밀번호를 쓰는 회원")
    class PasswordMember {

        @Test
        @DisplayName("현재 비밀번호를 기존 재확인에 넘기고, 그때 읽은 회원을 돌려준다 — refresh 토큰은 없어도 된다")
        void delegates() {
            Member latest = PASSWORD_MEMBER.changeProfile("다른 이름", null);
            given(memberLoginProcessor.findCustomer(MEMBER_ID)).willReturn(Optional.of(PASSWORD_MEMBER));
            given(reauthentication.authenticate(MEMBER_ID, "raw-password-1")).willReturn(latest);

            assertThat(reconfirm("raw-password-1", null)).contains(latest);
        }

        @ParameterizedTest
        @NullSource
        @ValueSource(strings = {"", "  "})
        @DisplayName("비밀번호가 비었으면 시도로 세지 않고 AUTH_058 이다 — 최근 로그인의 refresh 토큰이 있어도 대신하지 못한다")
        void blankPassword(String password) {
            given(memberLoginProcessor.findCustomer(MEMBER_ID)).willReturn(Optional.of(PASSWORD_MEMBER));

            assertRejected(password, loginAt(NOW), MemberErrorCode.SOCIAL_REAUTH_FAILED);
            verifyNoInteractions(reauthentication);
        }

        @ParameterizedTest
        @ValueSource(strings = {"SOCIAL_REAUTH_FAILED", "SOCIAL_REAUTH_LIMITED", "SOCIAL_REAUTH_UNAVAILABLE"})
        @DisplayName("비밀번호 재확인의 거절은 그대로 올린다")
        void rejection(MemberErrorCode code) {
            given(memberLoginProcessor.findCustomer(MEMBER_ID)).willReturn(Optional.of(PASSWORD_MEMBER));
            given(reauthentication.authenticate(MEMBER_ID, "wrong")).willThrow(new MemberException(code));

            assertRejected("wrong", null, code);
        }
    }

    @Nested
    @DisplayName("소셜 전용 회원")
    class SocialOnlyMember {

        @ParameterizedTest
        @CsvSource({"0, true", "-600000, true", "-600001, false", "60000, true", "60001, false"})
        @DisplayName("로그인한 지 10분까지(딱 10분 포함) 통과하고, 허용 시계 오차(60초)보다 미래면 거절한다 — 계수기 · 비밀번호 비교를 쓰지 않는다")
        void window(long offsetMillis, boolean confirmed) {
            givenSocialMember();

            assertThat(reconfirm("ignored-password", loginAt(NOW.plusMillis(offsetMillis))).isPresent()).isEqualTo(confirmed);
            verifyNoInteractions(reauthentication);
        }

        @Test
        @DisplayName("재발급으로 받은 새 토큰은 원래 로그인 시각으로 판정한다 — 방금 재발급했어도 11분 전 로그인이면 거절한다")
        void reissuedTokenKeepsLoginTime() {
            givenSocialMember();
            assertThat(reconfirm(null, rotated(loginAt(NOW.minus(Duration.ofMinutes(9))), NOW))).contains(SOCIAL_MEMBER);
            assertThat(reconfirm(null, rotated(loginAt(NOW.minus(Duration.ofMinutes(11))), NOW))).isEmpty();
        }

        @Test
        @DisplayName("이미 회전한 토큰은 유예 안이어도 거절하고, 재사용으로 보지 않아 family 를 지우지 않는다")
        void rotatedTokenIsRejected() {
            givenSocialMember();
            String old = loginAt(NOW);
            rotated(old, NOW);

            assertThat(reconfirm(null, old)).isEmpty();
            assertThat(store.familyAlive(FAMILY_ID)).isTrue();
        }

        @ParameterizedTest
        @NullSource
        @ValueSource(strings = {"", "short", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA!", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
        @DisplayName("refresh 토큰이 없거나 모양이 다르거나 저장소에 없으면 거절한다")
        void missingToken(String refreshToken) {
            givenSocialMember();

            assertThat(reconfirm(null, refreshToken)).isEmpty();
        }

        @Test
        @DisplayName("다른 회원의 토큰 · 폐기한 family · 손상된 로그인 시각은 거절한다")
        void unusableSession() {
            givenSocialMember();
            String others = login(MEMBER_ID + 1, "family-other", NOW);
            assertThat(reconfirm(null, others)).isEmpty();

            String corrupted = login(MEMBER_ID, "family-corrupted", NOW);
            store.corruptFamilyValue("family-corrupted", "nan");
            assertThat(reconfirm(null, corrupted)).isEmpty();

            String revoked = loginAt(NOW);
            store.revokeFamily(FAMILY_ID);
            assertThat(reconfirm(null, revoked)).isEmpty();
        }

        @ParameterizedTest
        @CsvSource({"-1, false", "0, false", "1, true"})
        @DisplayName("회원 전체 폐기 시각 이전이거나 같은 로그인은 거절한다 — access 가 폐기 뒤에 발급됐어도")
        void loginBeforeMemberRevocation(long offsetMillis, boolean confirmed) {
            givenSocialMember();
            Instant revokedAt = NOW.minusSeconds(30);
            store.revokeMemberFamilies(MEMBER_ID, revokedAt, Duration.ofDays(30));

            assertThat(reconfirm(null, loginAt(revokedAt.plusMillis(offsetMillis))).isPresent()).isEqualTo(confirmed);
        }

        private void givenSocialMember() {
            given(memberLoginProcessor.findCustomer(MEMBER_ID)).willReturn(Optional.of(SOCIAL_MEMBER));
        }
    }

    private Optional<Member> reconfirm(String currentPassword, String refreshToken) {
        return processor.reconfirm(MEMBER_ID, NOW, currentPassword, refreshToken, WINDOW);
    }

    private void assertRejected(String currentPassword, String refreshToken, MemberErrorCode code) {
        assertThatThrownBy(() -> reconfirm(currentPassword, refreshToken))
            .isInstanceOfSatisfying(MemberException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    private String loginAt(Instant loginAt) {
        return login(MEMBER_ID, FAMILY_ID, loginAt);
    }

    private String login(long memberId, String familyId, Instant loginAt) {
        String refreshToken = tokens.generate();
        store.saveNewFamily(tokens.fingerprint(refreshToken), memberId, familyId, loginAt, Duration.ofDays(14));
        return refreshToken;
    }

    private String rotated(String refreshToken, Instant at) {
        String next = tokens.generate();
        RefreshTokenSession session = store.findSession(tokens.fingerprint(refreshToken)).orElseThrow();
        assertThat(store.rotate(session, tokens.fingerprint(next), at, POLICY).rotation()).isEqualTo(RefreshTokenRotation.ROTATED);
        return next;
    }
}
