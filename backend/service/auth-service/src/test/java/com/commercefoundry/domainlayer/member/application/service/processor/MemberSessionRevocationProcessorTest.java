package com.commercefoundry.domainlayer.member.application.service.processor;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.port.out.RefreshTokenStorePort;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.nimbusds.jwt.SignedJWT;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InOrder;

class MemberSessionRevocationProcessorTest {

    private static final RefreshTokenRotationPolicy POLICY = new RefreshTokenRotationPolicy(Duration.ofSeconds(30), 3, Duration.ofDays(14), Duration.ofDays(30));
    private static final Instant REVOKED_AT = Instant.parse("2026-01-01T00:00:10.500Z");

    private final RefreshTokenStorePort store = mock(RefreshTokenStorePort.class);
    private final Clock clock = mock(Clock.class);
    private final MemberSessionRevocationProcessor processor = new MemberSessionRevocationProcessor(store, POLICY, clock);

    @Test
    @DisplayName("폐기 시각을 두 번 쓴다 — 두 번째는 첫 쓰기가 끝난 뒤의 시각이라 그 사이에 회전을 마친 access 까지 덮는다")
    void advancesTwice() {
        given(clock.instant()).willReturn(REVOKED_AT, REVOKED_AT.plusMillis(700));

        processor.revokeAll(7L);

        Duration ttl = POLICY.familyMaxLifetime().plus(RefreshTokenRotationPolicy.CLOCK_SKEW);
        InOrder order = inOrder(clock, store);
        order.verify(clock).instant();
        order.verify(store).revokeMemberFamilies(7L, REVOKED_AT, ttl);
        order.verify(clock).instant();
        order.verify(store).revokeMemberFamilies(7L, REVOKED_AT.plusMillis(700), ttl);
    }

    @ParameterizedTest
    @CsvSource({
        "2026-01-01T00:00:09Z, false",
        "2026-01-01T00:00:10Z, false",
        "2026-01-01T00:00:10.500Z, false",
        "2026-01-01T00:00:11Z, true"
    })
    @DisplayName("폐기와 같은 초에 발급한 토큰까지 거절하고, 다음 초부터 받는다")
    void sameSecondIsRejected(Instant issuedAt, boolean allowed) {
        given(store.findMemberRevokedAt(7L)).willReturn(Optional.of(REVOKED_AT));

        if (allowed) {
            assertThatCode(() -> processor.requireIssuedAfterRevocation(7L, issuedAt)).doesNotThrowAnyException();
        } else {
            assertRejected(issuedAt, MemberErrorCode.REFRESH_TOKEN_INVALID);
        }
    }

    @Test
    @DisplayName("폐기 직전 1밀리초에 발급한 토큰의 iat 는 초로 버려져 언제나 거절된다 — 옛 토큰이 경계를 넘지 못한다")
    void oldTokenNeverPassesByTruncation() throws Exception {
        given(store.findMemberRevokedAt(7L)).willReturn(Optional.of(REVOKED_AT));
        String token = TestTokens.issuer(TestTokens.NOW).issueAccessToken(7L, MemberRole.CUSTOMER, REVOKED_AT.minusMillis(1)).tokenValue();

        assertRejected(SignedJWT.parse(token).getJWTClaimsSet().getIssueTime().toInstant(), MemberErrorCode.REFRESH_TOKEN_INVALID);
    }

    @Test
    @DisplayName("폐기한 적 없는 회원은 iat 와 무관하게 통과하고, 폐기한 회원의 iat 없는 토큰은 거절한다")
    void missingValues() {
        given(store.findMemberRevokedAt(7L)).willReturn(Optional.empty(), Optional.of(REVOKED_AT));

        assertThatCode(() -> processor.requireIssuedAfterRevocation(7L, null)).doesNotThrowAnyException();
        assertRejected(null, MemberErrorCode.REFRESH_TOKEN_INVALID);
    }

    @Test
    @DisplayName("폐기 시각을 읽지 못하면 통과시키지 않고 AUTH_013 이다")
    void storeFailureIsClosed() {
        given(store.findMemberRevokedAt(7L)).willThrow(new MemberException(MemberErrorCode.TOKEN_STORE_UNAVAILABLE));

        assertRejected(REVOKED_AT.plusSeconds(60), MemberErrorCode.TOKEN_STORE_UNAVAILABLE);
    }

    private void assertRejected(Instant issuedAt, MemberErrorCode code) {
        assertThatThrownBy(() -> processor.requireIssuedAfterRevocation(7L, issuedAt)).isInstanceOfSatisfying(MemberException.class,
            failure -> org.assertj.core.api.Assertions.assertThat(failure.getErrorCode()).isEqualTo(code));
    }
}
