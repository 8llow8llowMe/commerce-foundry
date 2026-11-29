package com.commercefoundry.domainlayer.campaign.domain.model;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Objects;

/**
 * 광고성 정보 야간 발송 제한 창 (#230 PR-C1, 정보통신망법 §50③ — 기본 21:00~08:00). 창 안의 시각은 창이 끝나는 다음 시각으로 미룬다.
 * C1 은 야간 별도 동의와 상관없이 창 안에 보내지 않는다(보수적, 야간 동의는 C2). 시간대 · 창은 설정값이다 — 매장 시간대를 코드에 박지 않는다.
 *
 * @param start 창 시작(포함)
 * @param end 창 끝(제외) — 이 시각부터 보낼 수 있다. {@code start} 보다 이르면 자정을 넘는 창이다
 */
public record QuietHours(ZoneId zone, LocalTime start, LocalTime end) {

    public QuietHours {
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (start.equals(end)) {
            throw new IllegalArgumentException("야간 창의 시작과 끝이 같습니다.");
        }
    }

    public boolean contains(Instant instant) {
        LocalTime time = instant.atZone(zone).toLocalTime();
        if (start.isBefore(end)) {
            return !time.isBefore(start) && time.isBefore(end);
        }
        return !time.isBefore(start) || time.isBefore(end);
    }

    /** 보낼 수 있는 가장 이른 시각 — 창 밖이면 그대로, 창 안이면 창이 끝나는 시각. */
    public Instant nextAllowed(Instant instant) {
        if (!contains(instant)) {
            return instant;
        }
        ZonedDateTime local = instant.atZone(zone);
        ZonedDateTime sameDayEnd = local.toLocalDate().atTime(end).atZone(zone);
        ZonedDateTime allowed = sameDayEnd.isAfter(local) ? sameDayEnd : local.toLocalDate().plusDays(1).atTime(end).atZone(zone);
        return allowed.toInstant();
    }
}
