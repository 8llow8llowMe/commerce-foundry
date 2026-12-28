package com.commercefoundry.security.token.revocation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class RefreshMemberCutoffKeysTest {

    private static final Instant REVOKED_AT = Instant.parse("2026-01-01T00:00:10.500Z");

    @Test
    @DisplayName("키는 auth:refresh-member-cutoff:{memberId} 다 — auth 가 쓰고 게이트웨이가 읽는 형식이 이 함수 하나로 고정된다")
    void keyFormat() {
        assertThat(RefreshMemberCutoffKeys.of(4611686018427387904L).value()).isEqualTo("auth:refresh-member-cutoff:4611686018427387904");
    }

    @ParameterizedTest
    @CsvSource({"0, 0", "1760745600123, 1760745600123", "999999999999999999, 999999999999999999"})
    @DisplayName("1~18자리 숫자는 epoch milli 로 읽는다")
    void parsesEpochMilli(String value, long expected) {
        assertThat(RefreshMemberCutoffKeys.parseEpochMilli(value)).isEqualTo(Instant.ofEpochMilli(expected));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "abc", "-1", "+1", "1e3", " 1", "1 ", "1\n", "1000000000000000000"})
    @DisplayName("그 밖의 값(부호 · 지수 · 공백 · 19자리)은 거부한다 — 폐기한 적 없는 회원으로 읽지 않게")
    void rejectsCorruptedValue(String value) {
        assertThatThrownBy(() -> RefreshMemberCutoffKeys.parseEpochMilli(value)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("거부 메시지에 값을 싣지 않는다 — 원인 예외로도 싣지 않는다")
    void rejectionDoesNotCarryValue() {
        assertThatThrownBy(() -> RefreshMemberCutoffKeys.parseEpochMilli("corrupted-value"))
            .hasMessageNotContaining("corrupted-value")
            .hasNoCause();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {
        "2026-01-01T00:00:09Z, true",
        "2026-01-01T00:00:10Z, true",
        "2026-01-01T00:00:10.500Z, true",
        "2026-01-01T00:00:10.501Z, false",
        "2026-01-01T00:00:11Z, false",
        "null, true"
    })
    @DisplayName("폐기와 같은 초(iat 는 초 단위로 버린다) · 같은 시각 · iat 없음은 폐기 전 발급이고, 그 뒤는 아니다")
    void issuedBeforeRevocation(Instant issuedAt, boolean expected) {
        assertThat(RefreshMemberCutoffKeys.isIssuedBeforeRevocation(issuedAt, REVOKED_AT)).isEqualTo(expected);
    }
}
