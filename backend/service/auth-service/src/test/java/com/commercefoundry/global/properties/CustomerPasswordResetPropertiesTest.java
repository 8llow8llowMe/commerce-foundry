package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public class CustomerPasswordResetPropertiesTest {

    /** base64("customer-reset-test-only-hash-key", 33바이트). 테스트 전용이다. 비밀이 아니다. */
    private static final String HASH_KEY = "Y3VzdG9tZXItcmVzZXQtdGVzdC1vbmx5LWhhc2gta2V5";
    private static final String URL = "https://shop.example.com/password-reset";

    public static CustomerPasswordResetProperties enabled() {
        return properties(true, new String[] {URL, "smtp.example.com", "fixture-user", "test-only-not-a-credential", "no-reply@example.com", HASH_KEY}, 587, null);
    }

    public static CustomerPasswordResetProperties disabled() {
        return new CustomerPasswordResetProperties(false, null, null, 0, null, null, null, null, null);
    }

    @Test
    @DisplayName("꺼져 있으면 아무 값도 필수가 아니고, 링크 유효 시간 기본은 30분이다")
    void disabledNeedsNothing() {
        assertThat(disabled().enabled()).isFalse();
        assertThat(disabled().tokenTtl()).isEqualTo(Duration.ofMinutes(30));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("missingFields")
    @DisplayName("켰는데 주소 · SMTP · 발신자 · 이메일 HMAC 키 중 하나라도 비었거나 풀리지 않았으면 거절하고 원인을 싣지 않는다")
    void enabledRequiresEveryField(int field, String value) {
        String[] fields = {URL, "smtp.example.com", "fixture-user", "test-only-not-a-credential", "no-reply@example.com", HASH_KEY};
        fields[field] = value;
        assertThatThrownBy(() -> properties(true, fields, 587, null)).isInstanceOf(IllegalArgumentException.class).hasNoCause();
    }

    static Stream<Arguments> missingFields() {
        return Stream.of(0, 1, 2, 3, 4, 5).flatMap(field -> Stream.of(null, "", " ", "${UNRESOLVED}").map(value -> Arguments.of(field, value)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://shop.example.com/reset", "https:///reset", "/reset", "https://shop.example.com/reset?next=x",
        "https://shop.example.com/reset#token=x", "https://user@shop.example.com/reset"})
    @DisplayName("화면 주소는 호스트가 있는 HTTPS 이고 userinfo · query · fragment 가 없어야 한다")
    void rejectsUntrustedUrls(String url) {
        String[] fields = {url, "smtp.example.com", "fixture-user", "test-only-not-a-credential", "no-reply@example.com", HASH_KEY};
        assertThatThrownBy(() -> properties(true, fields, 587, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("이메일 HMAC 키가 32바이트보다 짧으면 거절하고 값을 메시지에 싣지 않는다")
    void rejectsShortHashKey() {
        String[] fields = {URL, "smtp.example.com", "fixture-user", "test-only-not-a-credential", "no-reply@example.com", "c2hvcnQ="};
        assertThatThrownBy(() -> properties(true, fields, 587, null)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageNotContaining("c2hvcnQ=");
    }

    @Test
    @DisplayName("링크 유효 시간은 15분 이상 60분 이하 — 꺼져 있어도 검사한다")
    void tokenTtlRange() {
        for (Duration valid : new Duration[] {Duration.ofMinutes(15), Duration.ofMinutes(60)}) {
            assertThatCode(() -> withTtl(valid)).doesNotThrowAnyException();
        }
        for (Duration invalid : new Duration[] {Duration.ZERO, Duration.ofMinutes(15).minusSeconds(1), Duration.ofMinutes(60).plusSeconds(1)}) {
            assertThatThrownBy(() -> withTtl(invalid)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("toString 에 SMTP 자격 · 발신자 · 키를 싣지 않는다")
    void toStringIsRedacted() {
        assertThat(enabled().toString()).isEqualTo("CustomerPasswordResetProperties[enabled=true, tokenTtl=PT30M]");
    }

    private static CustomerPasswordResetProperties withTtl(Duration ttl) {
        return new CustomerPasswordResetProperties(false, null, null, 0, null, null, null, null, ttl);
    }

    private static CustomerPasswordResetProperties properties(boolean enabled, String[] fields, int port, Duration ttl) {
        return new CustomerPasswordResetProperties(enabled, fields[0], fields[1], port, fields[2], fields[3], fields[4], fields[5], ttl);
    }
}
