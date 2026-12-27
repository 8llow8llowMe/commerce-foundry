package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class WithdrawalPropertiesTest {

    @Test
    @DisplayName("값이 없으면 탈퇴 실행은 꺼짐, 배송 완료 주문은 막음, 최근 로그인 창은 10분이다")
    void defaults() {
        assertThat(new Binder(new MapConfigurationPropertySource(Map.of())).bindOrCreate("auth.withdrawal", WithdrawalProperties.class))
            .isEqualTo(new WithdrawalProperties(false, true, Duration.ofMinutes(10)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "PT-1S", "PT1H0.001S", "PT24H"})
    @DisplayName("최근 로그인 창이 0 이하이거나 1시간을 넘으면 거절한다 — 길면 재확인이 뜻을 잃는다")
    void windowOutOfRange(Duration window) {
        assertThatIllegalStateException().isThrownBy(() -> new WithdrawalProperties(true, true, window)).withMessageContaining("auth.withdrawal.recent-login-window");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0.001S", "PT10M", "PT1H"})
    @DisplayName("1시간까지는 받는다")
    void windowInRange(Duration window) {
        assertThat(new WithdrawalProperties(true, true, window).recentLoginWindow()).isEqualTo(window);
    }

    @Test
    @DisplayName("창이 비면 거절한다")
    void windowMissing() {
        assertThatIllegalStateException().isThrownBy(() -> new WithdrawalProperties(true, true, null));
    }
}
