package com.commercefoundry.global.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 회원 탈퇴 설정 (#884).
 *
 * @param enabled 탈퇴 실행 API 를 켜는가. 기본 끔 — 꺼져 있으면 아무것도 읽거나 쓰지 않고 503 AUTH_071 이다. 미리보기는 이 값을 {@code enabled} 로 알리고, 판정은 이 값과 무관하다
 * @param blockDeliveredOrders 배송 완료(구매확정 대기) 주문이 있으면 탈퇴를 막는가. 기본 켬 — 끄면 배송 완료 주문은 탈퇴 판정에서 막지 않는다
 *     (반품 · 교환 접수 기간이 남은 주문을 탈퇴로 끊어도 되는 운영 정책일 때만 끈다)
 * @param recentLoginWindow 간편 로그인 전용 회원의 본인 재확인으로 받는 로그인의 나이. 기본 10분, 0 보다 크고 1시간 이하다
 */
@Validated
@ConfigurationProperties(prefix = "auth.withdrawal")
public record WithdrawalProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("true") boolean blockDeliveredOrders,
    @DefaultValue("10m") Duration recentLoginWindow
) {

    /** 길면 재확인이 뜻을 잃는다 — 로그인해 둔 브라우저를 쓰는 다른 사람도 탈퇴시킬 수 있다. */
    public static final Duration MAX_RECENT_LOGIN_WINDOW = Duration.ofHours(1);

    public WithdrawalProperties {
        if (recentLoginWindow == null || !recentLoginWindow.isPositive() || recentLoginWindow.compareTo(MAX_RECENT_LOGIN_WINDOW) > 0) {
            throw new IllegalStateException("auth.withdrawal.recent-login-window 는 0 보다 크고 1시간 이하여야 합니다");
        }
    }
}
