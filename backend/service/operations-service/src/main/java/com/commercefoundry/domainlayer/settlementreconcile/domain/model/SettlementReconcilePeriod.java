package com.commercefoundry.domainlayer.settlementreconcile.domain.model;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 정산 대사 기간 — PG 매출일 {@code from ~ to}(둘 다 포함, KST). 날짜 규칙을 한 곳에 둔 순수 값이다.
 *
 * <p>허용 범위는 payment 의 {@code SettlementCalendar#reconcilable} 과 같은 경계다 — 오늘(KST) 이전이고(오늘은 PG 정산 자료가 일부라 오탐을 만든다)
 * 오늘 − {@value #MAX_LOOKBACK_DAYS}일보다 앞서지 않는다. payment 가 같은 경계로 거절하므로 여기서 다르게 잡으면 작업이 뒤늦게 실패한다.
 * 한 작업은 {@value #BATCH_DAYS}일 이하만 맡는다 — 작업 핸들러의 실행 시간 상한(2시간)이 날짜당 최악 약 15분 × 7일 = 105분 기준이기 때문이다.
 * 더 긴 기간은 {@link #batches()} 로 최신 묶음부터 {@value #BATCH_DAYS}일씩 끊어 작업 여러 개로 나눈다.
 */
public record SettlementReconcilePeriod(LocalDate from, LocalDate to) {

    /** PG 매출일의 시간대. 토스가 KST 날짜로 매긴다. */
    public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    /** 대사할 수 있는 가장 오래된 매출일 = 오늘(KST) − 이 일수. payment {@code SettlementCalendar#MAX_LOOKBACK_DAYS} 와 같다. */
    public static final int MAX_LOOKBACK_DAYS = 90;
    /** 작업 하나가 맡는 최대 일수(시작 · 끝 포함). */
    public static final int BATCH_DAYS = 7;

    /** 기간이 허용 범위를 벗어난 사유. 업무 오류 코드는 이 값을 받은 Processor 가 붙인다. */
    public enum Violation {
        /** 시작일이 종료일보다 늦다. */
        ORDER_INVALID,
        /** 종료일이 어제(KST) 이후다 — 오늘 · 미래는 대사하지 않는다. */
        TO_NOT_PAST,
        /** 시작일이 오늘 − 90일보다 앞선다. */
        FROM_TOO_OLD
    }

    public SettlementReconcilePeriod {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from must not be after to");
        }
    }

    /** 이 시각의 KST 날짜. */
    public static LocalDate today(Clock clock) {
        return LocalDate.ofInstant(clock.instant(), ZONE);
    }

    /** 이 매출일을 대사할 수 있는가 — 오늘 이전이고 오늘 − 90일보다 앞서지 않는다. */
    public static boolean reconcilable(LocalDate soldDate, LocalDate today) {
        return soldDate.isBefore(today) && !soldDate.isBefore(today.minusDays(MAX_LOOKBACK_DAYS));
    }

    /**
     * 요청한 기간이 허용 범위 안인가. 생성자는 순서가 틀린 기간을 거절하므로 만들기 전에 이 메서드로 본다.
     * 사유가 둘 이상이면 순서 → 종료일 → 시작일 순으로 첫 번째만 알린다.
     */
    public static Optional<Violation> violation(LocalDate from, LocalDate to, LocalDate today) {
        if (from.isAfter(to)) {
            return Optional.of(Violation.ORDER_INVALID);
        }
        if (!to.isBefore(today)) {
            return Optional.of(Violation.TO_NOT_PAST);
        }
        if (from.isBefore(today.minusDays(MAX_LOOKBACK_DAYS))) {
            return Optional.of(Violation.FROM_TOO_OLD);
        }
        return Optional.empty();
    }

    /** 시작 · 끝을 포함한 일수. */
    public int dayCount() {
        return Math.toIntExact(ChronoUnit.DAYS.between(from, to) + 1);
    }

    /** 작업 하나가 맡을 수 있는 길이({@value #BATCH_DAYS}일 이하)인가. 아주 긴 기간에서도 {@link #dayCount()} 의 int 변환 전에 판정할 수 있게 long 으로 센다. */
    public boolean fitsOneBatch() {
        return ChronoUnit.DAYS.between(from, to) + 1 <= BATCH_DAYS;
    }

    /** 매출일을 최신부터(종료일 → 시작일) 하나씩. */
    public List<LocalDate> datesNewestFirst() {
        List<LocalDate> dates = new ArrayList<>(dayCount());
        for (LocalDate date = to; !date.isBefore(from); date = date.minusDays(1)) {
            dates.add(date);
        }
        return dates;
    }

    /** 종료일부터 과거로 {@value #BATCH_DAYS}일씩 끊은 묶음 — 최신 묶음이 먼저다. 마지막(가장 오래된) 묶음만 7일보다 짧을 수 있다. */
    public List<SettlementReconcilePeriod> batches() {
        List<SettlementReconcilePeriod> batches = new ArrayList<>();
        LocalDate batchTo = to;
        while (!batchTo.isBefore(from)) {
            LocalDate batchFrom = batchTo.minusDays(BATCH_DAYS - 1L);
            if (batchFrom.isBefore(from)) {
                batchFrom = from;
            }
            batches.add(new SettlementReconcilePeriod(batchFrom, batchTo));
            batchTo = batchFrom.minusDays(1);
        }
        return List.copyOf(batches);
    }
}
