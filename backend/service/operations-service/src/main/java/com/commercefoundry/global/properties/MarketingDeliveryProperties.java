package com.commercefoundry.global.properties;

import com.commercefoundry.domainlayer.campaign.domain.model.QuietHours;
import java.time.Duration;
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
 * @param frequencyCap 회원별 발송 빈도 제한 (#230). 없으면 꺼짐
 */
@ConfigurationProperties("operations.marketing-delivery")
public record MarketingDeliveryProperties(boolean enabled, ZoneId zone, LocalTime quietStart, LocalTime quietEnd, FrequencyCap frequencyCap) {

    public MarketingDeliveryProperties {
        if (zone == null) {
            throw new IllegalArgumentException("operations.marketing-delivery.zone 이 없습니다 — 매장 시간대를 설정합니다.");
        }
        quietStart = quietStart == null ? LocalTime.of(21, 0) : quietStart;
        quietEnd = quietEnd == null ? LocalTime.of(8, 0) : quietEnd;
        new QuietHours(zone, quietStart, quietEnd);
        frequencyCap = frequencyCap == null ? FrequencyCap.OFF : frequencyCap;
    }

    public QuietHours quietHours() {
        return new QuietHours(zone, quietStart, quietEnd);
    }

    /**
     * 회원별 발송 빈도 제한 (#230). <b>기본 OFF</b> — 두 값이 모두 비어 있으면 꺼진다. 하나만 있거나 범위를 벗어나면 기동하지 않는다.
     * 켜면 실행 직전에 같은 회원이 {@code window} 안에 채널 호출을 시작한 예약 수를 세어 {@code maxCount} 이상이면 보내지 않고 보류한다.
     * 상한 · 기간 값은 사용자 결정이다. 켜기 전에 운영 인덱스 {@code idx_marketing_delivery_member_id_finished_at} 을 먼저 적용한다.
     *
     * @param maxCount 기간 안 채널 호출 상한({@value #MIN_MAX_COUNT}~{@value #MAX_MAX_COUNT})
     * @param window 세는 기간 — 실행 시각부터 거슬러 본다({@link #MIN_WINDOW} 이상 {@link #MAX_WINDOW} 이하)
     */
    public record FrequencyCap(Integer maxCount, Duration window) {

        public static final int MIN_MAX_COUNT = 1;
        public static final int MAX_MAX_COUNT = 100;
        public static final Duration MIN_WINDOW = Duration.ofHours(1);
        public static final Duration MAX_WINDOW = Duration.ofDays(90);
        static final FrequencyCap OFF = new FrequencyCap(null, null);

        private static final String MAX_COUNT_KEY = "operations.marketing-delivery.frequency-cap.max-count";
        private static final String WINDOW_KEY = "operations.marketing-delivery.frequency-cap.window";

        public FrequencyCap {
            if ((maxCount == null) != (window == null)) {
                throw new IllegalArgumentException(MAX_COUNT_KEY + " 와 " + WINDOW_KEY + " 는 함께 설정하거나 함께 비웁니다(둘 다 비우면 꺼짐).");
            }
            if (maxCount != null && (maxCount < MIN_MAX_COUNT || maxCount > MAX_MAX_COUNT)) {
                throw new IllegalArgumentException(MAX_COUNT_KEY + " 는 " + MIN_MAX_COUNT + "~" + MAX_MAX_COUNT + " 사이여야 합니다.");
            }
            if (window != null && (window.compareTo(MIN_WINDOW) < 0 || window.compareTo(MAX_WINDOW) > 0)) {
                throw new IllegalArgumentException(WINDOW_KEY + " 는 " + MIN_WINDOW + " 이상 " + MAX_WINDOW + " 이하여야 합니다.");
            }
        }

        public boolean enabled() {
            return maxCount != null;
        }
    }
}
