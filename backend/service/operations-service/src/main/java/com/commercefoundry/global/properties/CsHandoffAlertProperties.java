package com.commercefoundry.global.properties;

import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffReminderPolicy;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 상담원 이관 알림 (#471-B2)과 장기 미수락 재알림 (#471 PR-2b).
 *
 * @param enabled             기본 꺼짐. 메시징({@code commerce.messaging.enabled})과 둘 다 켜야 리스너가 뜬다
 * @param suppressionWindow   같은 대화에서 이 시간 안에 이미 알렸으면 새 이관 회차도 알림 없이 기록만 한다(기본 10분, 0 초과 · 1일 이하)
 * @param reminder            장기 미수락 재알림. 값이 빠지면 기본값이다
 */
@ConfigurationProperties("operations.notifications.cs-handoff-alert")
public record CsHandoffAlertProperties(boolean enabled, Duration suppressionWindow, Reminder reminder) {
    public CsHandoffAlertProperties {
        if (suppressionWindow == null) {
            suppressionWindow = Duration.ofMinutes(10);
        }
        if (suppressionWindow.isNegative() || suppressionWindow.isZero() || suppressionWindow.compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException("CS handoff alert suppression window must be positive and at most 1 day");
        }
        if (reminder == null) {
            reminder = new Reminder(false, null, null, null, null, null, null, null, null);
        }
        // 재알림 창(interval)이 억제 창보다 짧으면 막 나간 이관 알림 뒤에 곧바로 재알림이 겹친다. 재알림이 꺼져 있으면 보지 않는다 — 기존 억제 창 설정을 깨지 않게.
        if (reminder.enabled() && reminder.interval().compareTo(suppressionWindow) < 0) {
            throw new IllegalArgumentException("상담 재알림 간격은 이관 알림 억제 창 이상이어야 합니다.");
        }
    }

    /** 재알림이 실제로 도는가 — 이관 알림과 재알림 게이트가 둘 다 켜져야 한다. */
    public boolean reminderActive() {
        return enabled && reminder.enabled();
    }

    /**
     * 장기 미수락 재알림 (#471 PR-2b). 닫힌 기본값이며 값이 빠지면 아래 기본값을 쓰고, 범위를 벗어나면 기동하지 않는다.
     * 간격 · 횟수 · 포기 시간의 정본 검증은 {@link CsHandoffReminderPolicy} 다.
     *
     * @param enabled      기본 꺼짐. 이관 알림 게이트({@code enabled})와 둘 다 켜야 스케줄러가 뜬다
     * @param interval     재알림 간격 · 관측 최소 대기(기본 30분, 분 단위 · 1분~1일, 켜면 억제 창 이상)
     * @param maxCount     한 대기 구간에서 다시 알리는 최대 횟수(기본 3, 1~10)
     * @param giveUpAfter  이관 요청 뒤 이 시간이 지난 대화는 더 알리지 않는다(기본 3일, 1시간~30일, {@code interval × (maxCount + 1)} 이상).
     *                     대기 시작점이 영업 구간마다 다시 잡혀 방치 대화가 영업일마다 다시 알려지는 것을 끊는다
     * @param initialDelay 기동 뒤 첫 주기까지(기본 2분, 1초~1일)
     * @param fixedDelay   주기 사이 간격(기본 5분, 1초~1일)
     * @param pageSize     관측 한 페이지 크기(기본 100, 1~100)
     * @param maxPages     한 주기에 읽는 최대 페이지(기본 10, 1~50)
     * @param lockAtMost   한 주기의 ShedLock 상한(기본 5분, 1초~30분). 최악 주기(받는 사람 조회 + maxPages × 관측 호출 + 대화별 저장)보다 길게 둔다
     */
    public record Reminder(boolean enabled, Duration interval, Integer maxCount, Duration giveUpAfter, Duration initialDelay, Duration fixedDelay,
                           Integer pageSize, Integer maxPages, Duration lockAtMost) {
        public Reminder {
            interval = interval == null ? Duration.ofMinutes(30) : interval;
            maxCount = maxCount == null ? 3 : maxCount;
            giveUpAfter = giveUpAfter == null ? Duration.ofDays(3) : giveUpAfter;
            new CsHandoffReminderPolicy(interval, maxCount, giveUpAfter);
            initialDelay = bounded(initialDelay, Duration.ofMinutes(2), Duration.ofDays(1));
            fixedDelay = bounded(fixedDelay, Duration.ofMinutes(5), Duration.ofDays(1));
            lockAtMost = bounded(lockAtMost, Duration.ofMinutes(5), Duration.ofMinutes(30));
            pageSize = ranged(pageSize, 100, CsHandoffReminderPolicy.PAGE_SIZE_LIMIT);
            maxPages = ranged(maxPages, 10, CsHandoffReminderPolicy.MAX_PAGES_LIMIT);
        }

        public CsHandoffReminderPolicy policy() {
            return new CsHandoffReminderPolicy(interval, maxCount, giveUpAfter);
        }

        private static Duration bounded(Duration value, Duration defaultValue, Duration maximum) {
            Duration resolved = value == null ? defaultValue : value;
            if (resolved.compareTo(Duration.ofSeconds(1)) < 0 || resolved.compareTo(maximum) > 0) {
                throw new IllegalArgumentException("상담 재알림 주기 설정이 허용 범위를 벗어났습니다.");
            }
            return resolved;
        }

        private static int ranged(Integer value, int defaultValue, int maximum) {
            int resolved = value == null ? defaultValue : value;
            if (resolved < 1 || resolved > maximum) {
                throw new IllegalArgumentException("상담 재알림 관측 페이지 설정이 허용 범위를 벗어났습니다.");
            }
            return resolved;
        }
    }
}
