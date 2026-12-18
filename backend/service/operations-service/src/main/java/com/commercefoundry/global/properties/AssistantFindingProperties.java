package com.commercefoundry.global.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 운영 비서 업무 할 일 탐지 설정 (#224 P1-3, {@code operations-assistant.md} "업무 할 일 탐지 실행"). <b>기본 OFF</b> — 두 플래그가 모두 켜져야 미출고 탐지가 돈다.
 * 값이 빠지면 아래 기본값을 쓰고, 범위를 벗어나면 기동하지 않는다.
 *
 * @param scan 정기 스캔(스케줄러 · ShedLock)
 * @param overdueFulfillment 결제 승인 뒤 기준 시간이 지나도록 출고되지 않은 주문 탐지
 */
@ConfigurationProperties("operations.assistant.findings")
public record AssistantFindingProperties(Scan scan, OverdueFulfillment overdueFulfillment) {

    /**
     * 한 스캔 원천 상한(쪽 크기 × 쪽 수). 저장 트랜잭션(15초)이 결과 행 INSERT · 알림 표시 UPDATE 와 수신자(최대 1,000명) 알림 INSERT 를
     * 한 건씩 보내도(JDBC 배치 없음) 시간 안에 들게 묶는다 — 근거는 {@code operations-assistant.md} "저장 트랜잭션 시간 상한".
     */
    public static final int MAX_ITEMS_PER_SCAN = 1_000;
    /** 원천(order overdue-fulfillment-candidates) 한 쪽 상한. */
    public static final int MAX_PAGE_SIZE = 50;

    public AssistantFindingProperties {
        scan = scan == null ? new Scan(false, null, null, null) : scan;
        overdueFulfillment = overdueFulfillment == null ? new OverdueFulfillment(false, null, null, null, null, null) : overdueFulfillment;
    }

    /**
     * @param enabled 스케줄러 등록 여부. 꺼져 있으면 스케줄러 빈 · 전용 스레드를 만들지 않는다
     * @param initialDelay 기동 뒤 첫 스캔까지(1초~1일, 기본 2분)
     * @param fixedDelay 스캔이 끝난 뒤 다음 스캔까지(1초~1일, 기본 10분)
     * @param lockAtMost ShedLock 최대 보유(1초~30분, 기본 5분). 넘겨 겹친 스캔은 저장 쪽(스캔 행 NOWAIT · 관측 시각 증가)이 다시 거른다
     */
    public record Scan(boolean enabled, Duration initialDelay, Duration fixedDelay, Duration lockAtMost) {

        public Scan {
            initialDelay = bounded(initialDelay, Duration.ofMinutes(2), Duration.ofSeconds(1), Duration.ofDays(1), "initial-delay");
            fixedDelay = bounded(fixedDelay, Duration.ofMinutes(10), Duration.ofSeconds(1), Duration.ofDays(1), "fixed-delay");
            lockAtMost = bounded(lockAtMost, Duration.ofMinutes(5), Duration.ofSeconds(1), Duration.ofMinutes(30), "lock-at-most");
        }
    }

    /**
     * @param enabled 미출고 탐지 여부
     * @param threshold 결제 승인 뒤 기준 시간(1분~30일, 분 단위, 기본 48시간). 알림 제목에 시간 · 분으로 보인다
     * @param lookback 조회 기간(1시간~31일, 기본 31일 — 원천 계약의 창 상한). 이보다 오래된 미출고 결과는 EXPIRED 로 닫힌다
     * @param pageSize 원천 한 쪽(1~50, 기본 50)
     * @param maxPages 쪽 수 상한(1 이상, 기본 10). 쪽 크기 × 쪽 수는 {@link #MAX_ITEMS_PER_SCAN} 이하
     * @param reminderInterval 남은 미출고 재알림 간격(0 이면 재알림 없음 — 기본, 아니면 1분~30일). 새 결과 알림과 별개다
     */
    public record OverdueFulfillment(
        boolean enabled, Duration threshold, Duration lookback, Integer pageSize, Integer maxPages, Duration reminderInterval
    ) {

        public OverdueFulfillment {
            threshold = bounded(threshold, Duration.ofHours(48), Duration.ofMinutes(1), Duration.ofDays(30), "threshold");
            if (threshold.toSecondsPart() != 0 || threshold.toNanosPart() != 0) {
                throw new IllegalArgumentException("운영 비서 미출고 기준 시간은 분 단위여야 합니다.");
            }
            lookback = bounded(lookback, Duration.ofDays(31), Duration.ofHours(1), Duration.ofDays(31), "lookback");
            pageSize = pageSize == null ? MAX_PAGE_SIZE : pageSize;
            maxPages = maxPages == null ? 10 : maxPages;
            if (pageSize < 1 || pageSize > MAX_PAGE_SIZE || maxPages < 1 || (long) pageSize * maxPages > MAX_ITEMS_PER_SCAN) {
                throw new IllegalArgumentException("운영 비서 미출고 탐지 쪽 크기 · 쪽 수가 허용 범위를 벗어났습니다.");
            }
            reminderInterval = reminderInterval == null ? Duration.ZERO : reminderInterval;
            if (!reminderInterval.isZero()) {
                bounded(reminderInterval, null, Duration.ofMinutes(1), Duration.ofDays(30), "reminder-interval");
            }
        }

        /** 재알림을 켰는가(간격 0 이면 꺼짐). */
        public boolean remindersEnabled() {
            return !reminderInterval.isZero();
        }
    }

    private static Duration bounded(Duration value, Duration defaultValue, Duration minimum, Duration maximum, String name) {
        value = value == null ? defaultValue : value;
        if (value == null || value.compareTo(minimum) < 0 || value.compareTo(maximum) > 0) {
            throw new IllegalArgumentException("운영 비서 탐지 설정 " + name + " 이(가) 허용 범위를 벗어났습니다.");
        }
        return value;
    }
}
