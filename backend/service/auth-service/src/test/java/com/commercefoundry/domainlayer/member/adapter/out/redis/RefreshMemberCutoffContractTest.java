package com.commercefoundry.domainlayer.member.adapter.out.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.member.application.exception.MemberErrorCode;
import com.commercefoundry.domainlayer.member.application.exception.MemberException;
import com.commercefoundry.domainlayer.member.application.service.processor.MemberSessionRevocationProcessor;
import com.commercefoundry.domainlayer.member.domain.model.RefreshTokenRotationPolicy;
import com.commercefoundry.security.token.revocation.RefreshMemberCutoffKeys;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * 회원 폐기 시각을 auth 와 게이트웨이가 같게 읽고 판정하는지 본다 (#1939). auth 는 {@link RefreshTokenRedisAdapter#findMemberRevokedAt} +
 * {@link MemberSessionRevocationProcessor#requireIssuedAfterRevocation}, 게이트웨이는 security-core {@link RefreshMemberCutoffKeys} 다.
 * 한쪽만 바꾸면 게이트웨이가 통과시킨 토큰을 auth 가 거절하거나 그 반대가 된다.
 */
class RefreshMemberCutoffContractTest {

    private static final long MEMBER_ID = 42L;
    private static final String KEY = "auth:refresh-member-cutoff:42";
    private static final RefreshTokenRotationPolicy POLICY = new RefreshTokenRotationPolicy(Duration.ofSeconds(30), 3, Duration.ofDays(14), Duration.ofDays(30));

    @Test
    @DisplayName("키는 auth:refresh-member-cutoff:{memberId} 다 — 바꾸면 이미 저장된 폐기 시각을 두 서비스 모두 잃는다")
    void keyIsFixed() {
        assertThat(RefreshTokenRedisKeys.memberCutoff(MEMBER_ID).value()).isEqualTo(KEY);
        assertThat(RefreshMemberCutoffKeys.of(MEMBER_ID).value()).isEqualTo(KEY);
    }

    /** 1767225610500 = 2026-01-01T00:00:10.500Z. */
    @ParameterizedTest
    @CsvSource(nullValues = "null", ignoreLeadingAndTrailingWhitespace = false, value = {
        "null,2026-01-01T00:00:09Z,ALLOWED",
        "null,null,ALLOWED",
        "1767225610500,2026-01-01T00:00:09Z,REVOKED",
        "1767225610500,2026-01-01T00:00:10Z,REVOKED",
        "1767225610500,2026-01-01T00:00:10.500Z,REVOKED",
        "1767225610500,2026-01-01T00:00:10.501Z,ALLOWED",
        "1767225610500,2026-01-01T00:00:11Z,ALLOWED",
        "1767225610500,null,REVOKED",
        "0,2026-01-01T00:00:09Z,ALLOWED",
        "999999999999999999,2026-01-01T00:00:09Z,REVOKED",
        "1000000000000000000,2026-01-01T00:00:09Z,CORRUPTED",
        "'',2026-01-01T00:00:09Z,CORRUPTED",
        "abc,2026-01-01T00:00:09Z,CORRUPTED",
        "-1,2026-01-01T00:00:09Z,CORRUPTED",
        "+1,2026-01-01T00:00:09Z,CORRUPTED",
        "1e3,2026-01-01T00:00:09Z,CORRUPTED",
        " 1,2026-01-01T00:00:09Z,CORRUPTED",
        "1 ,2026-01-01T00:00:09Z,CORRUPTED"
    })
    @DisplayName("같은 저장 값 · iat 에 auth 와 공용 함수가 같은 답을 낸다")
    void authAndSharedFunctionAgree(String stored, Instant issuedAt, Decision expected) {
        assertThat(authDecision(stored, issuedAt)).as("auth").isEqualTo(expected);
        assertThat(sharedDecision(stored, issuedAt)).as("게이트웨이가 쓰는 공용 함수").isEqualTo(expected);
    }

    @SuppressWarnings("unchecked")
    private static Decision authDecision(String stored, Instant issuedAt) {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        given(redisTemplate.opsForValue()).willReturn(values);
        given(values.get(KEY)).willReturn(stored);
        RefreshTokenRedisAdapter adapter = new RefreshTokenRedisAdapter(redisTemplate, new TokenStoreRedisSupport(Clock.systemUTC()));
        try {
            new MemberSessionRevocationProcessor(adapter, POLICY, Clock.systemUTC()).requireIssuedAfterRevocation(MEMBER_ID, issuedAt);
            return Decision.ALLOWED;
        } catch (MemberException rejected) {
            if (rejected.getErrorCode() == MemberErrorCode.REFRESH_TOKEN_INVALID) {
                return Decision.REVOKED;
            }
            assertThat(rejected.getErrorCode()).isEqualTo(MemberErrorCode.TOKEN_STORE_UNAVAILABLE);
            return Decision.CORRUPTED;
        }
    }

    private static Decision sharedDecision(String stored, Instant issuedAt) {
        if (stored == null) {
            return Decision.ALLOWED;
        }
        try {
            return RefreshMemberCutoffKeys.isIssuedBeforeRevocation(issuedAt, RefreshMemberCutoffKeys.parseEpochMilli(stored)) ? Decision.REVOKED : Decision.ALLOWED;
        } catch (IllegalArgumentException corrupted) {
            return Decision.CORRUPTED;
        }
    }

    private enum Decision {
        ALLOWED,
        REVOKED,
        CORRUPTED
    }
}
