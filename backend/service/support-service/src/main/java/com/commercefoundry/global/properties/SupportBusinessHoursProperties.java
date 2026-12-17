package com.commercefoundry.global.properties;

import com.commercefoundry.domainlayer.conversation.domain.model.BusinessHours;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 상담 영업시간 (#471, support-conversation-guide.md "상담 영업시간"). 쇼핑몰마다 다른 운영 값이라 코드에 기본값을 두지 않는다. 비밀값이 아니다.
 * <b>기본 꺼짐</b> — 꺼져 있으면 판정하지 않는다(항상 운영으로 보고 고객 응답에 안내를 싣지 않는다). 켜는 순서는 {@code deploy-guide.md}.
 * 켰는데 시간대가 없거나 · 구간이 하나도 없거나 · 형식이 틀리거나 · 같은 날 구간이 겹치면 기동하지 않는다.
 *
 * <p>바인딩 때 한 번만 파싱해 {@link #businessHours()} 로 돌려준다. 꺼져 있으면 값을 보지 않는다 — 숫자 칸({@code expected-response-minutes})도 문자열로 받아
 * 켜졌을 때만 읽으므로 꺼진 채 잘못 넣은 값이 기동을 막지 않는다.
 */
@ConfigurationProperties("store.support.business-hours")
public final class SupportBusinessHoursProperties {

    public static final int MIN_EXPECTED_RESPONSE_MINUTES = 1;
    public static final int MAX_EXPECTED_RESPONSE_MINUTES = 1440;

    private static final String PREFIX = "store.support.business-hours.";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT);

    private final boolean enabled;
    private final BusinessHours businessHours;
    private final Integer expectedResponseMinutes;

    /**
     * @param enabled 켜짐 여부. 비거나 없으면 꺼짐 — 빈 환경변수(STORE_SUPPORT_BUSINESS_HOURS_ENABLED=)에서 원시 boolean 은 바인딩에 실패한다
     * @param zone 매장 시간대(IANA, 예: {@code Asia/Seoul}). 켜면 필수
     * @param weekly 요일({@code monday} ~ {@code sunday})별 구간 {@code HH:mm-HH:mm} 을 콤마로. 비면 그 요일 휴무다. 끝 ≤ 시작이면 자정을 넘고 시작 날짜에 속한다
     * @param closedDates 휴무일 {@code yyyy-MM-dd} 을 콤마로 — 요일 구간보다 우선하며 그 날짜에 시작하는 구간을 모두 닫는다
     * @param expectedResponseMinutes 고객에게 보일 예상 응답 시간(분, {@value #MIN_EXPECTED_RESPONSE_MINUTES}~{@value #MAX_EXPECTED_RESPONSE_MINUTES}).
     *     비면 안내에서 생략한다
     */
    public SupportBusinessHoursProperties(
        Boolean enabled, String zone, Map<DayOfWeek, String> weekly, String closedDates, String expectedResponseMinutes
    ) {
        this.enabled = Boolean.TRUE.equals(enabled);
        if (!this.enabled) {
            this.businessHours = null;
            this.expectedResponseMinutes = null;
            return;
        }
        Map<DayOfWeek, String> days = new EnumMap<>(DayOfWeek.class);
        if (weekly != null) {
            weekly.forEach((day, value) -> days.put(day, value == null ? "" : value));
        }
        this.businessHours = parse(zone, days, closedDates);
        this.expectedResponseMinutes = minutes(expectedResponseMinutes);
    }

    public boolean enabled() {
        return enabled;
    }

    /** 켜져 있을 때만 판정할 영업시간이다. 꺼져 있으면 빈 값 — 항상 운영으로 본다. */
    public Optional<BusinessHours> businessHours() {
        return Optional.ofNullable(businessHours);
    }

    /** 켜져 있고 설정했을 때만 값이 있다. */
    public Integer expectedResponseMinutes() {
        return expectedResponseMinutes;
    }

    private static Integer minutes(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        int minutes;
        try {
            minutes = Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(PREFIX + "expected-response-minutes 는 숫자(분)여야 합니다: " + value.strip(), e);
        }
        if (minutes < MIN_EXPECTED_RESPONSE_MINUTES || minutes > MAX_EXPECTED_RESPONSE_MINUTES) {
            throw new IllegalArgumentException(PREFIX + "expected-response-minutes 는 "
                + MIN_EXPECTED_RESPONSE_MINUTES + "~" + MAX_EXPECTED_RESPONSE_MINUTES + " 사이여야 합니다.");
        }
        return minutes;
    }

    private static BusinessHours parse(String zone, Map<DayOfWeek, String> weekly, String closedDates) {
        if (zone == null || zone.isBlank()) {
            throw new IllegalArgumentException(PREFIX + "zone 이 없습니다 — 매장 시간대(IANA)를 설정합니다.");
        }
        ZoneId zoneId;
        try {
            zoneId = ZoneId.of(zone.strip());
        } catch (DateTimeException e) {
            throw new IllegalArgumentException(PREFIX + "zone 을 읽을 수 없습니다: " + zone.strip(), e);
        }
        Map<DayOfWeek, List<BusinessHours.Window>> windows = new EnumMap<>(DayOfWeek.class);
        weekly.forEach((day, value) -> windows.put(day, windows(day, value)));
        try {
            return new BusinessHours(zoneId, windows, dates(closedDates));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(PREFIX + "weekly: " + e.getMessage(), e);
        }
    }

    private static List<BusinessHours.Window> windows(DayOfWeek day, String value) {
        List<BusinessHours.Window> windows = new ArrayList<>();
        for (String token : tokens(value)) {
            String[] bounds = token.split("-", -1);
            if (bounds.length != 2) {
                throw new IllegalArgumentException(PREFIX + "weekly." + day.name().toLowerCase() + " 는 HH:mm-HH:mm 을 콤마로 잇습니다: " + token);
            }
            try {
                windows.add(new BusinessHours.Window(LocalTime.parse(bounds[0].strip(), TIME), LocalTime.parse(bounds[1].strip(), TIME)));
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException(PREFIX + "weekly." + day.name().toLowerCase() + " 는 HH:mm-HH:mm 을 콤마로 잇습니다: " + token, e);
            }
        }
        return windows;
    }

    private static Set<LocalDate> dates(String value) {
        Set<LocalDate> dates = new LinkedHashSet<>();
        for (String token : tokens(value)) {
            try {
                dates.add(LocalDate.parse(token));
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException(PREFIX + "closed-dates 는 yyyy-MM-dd 를 콤마로 잇습니다: " + token, e);
            }
        }
        return dates;
    }

    private static List<String> tokens(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(",", -1)).map(String::strip).map(token -> {
            if (token.isEmpty()) {
                throw new IllegalArgumentException("store.support.business-hours 의 콤마 목록에 빈 항목이 있습니다: " + value);
            }
            return token;
        }).toList();
    }
}
