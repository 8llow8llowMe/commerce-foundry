package com.commercefoundry.global.properties;

import com.commercefoundry.domainlayer.campaign.domain.model.QuietHours;
import java.time.LocalTime;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 마케팅 발송 예약 (#230 PR-C1). <b>기본 OFF</b> — 꺼져 있으면 트리거 컨슈머 빈을 만들지 않고, 이미 예약된 작업도 실행하지 않는다(보내지 않고 실패로 끝낸다).
 * 발송 채널 연동(C3) 전까지 켜지 않는다 — 켜도 스텁이 받기만 하고 고객에게 나가는 것은 없다. 켜는 순서는 {@code deploy-guide.md}.
 *
 * @param zone 야간 발송 제한 창의 시간대 — 매장 영업 시간대(설정값)
 * @param quietStart 야간 창 시작(포함) — 기본 21:00
 * @param quietEnd 야간 창 끝(제외) — 기본 08:00
 */
@ConfigurationProperties("operations.marketing-delivery")
public record MarketingDeliveryProperties(boolean enabled, ZoneId zone, LocalTime quietStart, LocalTime quietEnd) {

    public MarketingDeliveryProperties {
        if (zone == null) {
            throw new IllegalArgumentException("operations.marketing-delivery.zone 이 없습니다 — 매장 시간대를 설정합니다.");
        }
        quietStart = quietStart == null ? LocalTime.of(21, 0) : quietStart;
        quietEnd = quietEnd == null ? LocalTime.of(8, 0) : quietEnd;
        new QuietHours(zone, quietStart, quietEnd);
    }

    public QuietHours quietHours() {
        return new QuietHours(zone, quietStart, quietEnd);
    }
}
