package com.commercefoundry.domainlayer.conversation.domain.model;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 상담 영업시간 (#471, support-conversation-guide.md "상담 영업시간"). 매장 시간대의 요일별 구간과 휴무일로 지금 상담원이 응대하는지 판정한다.
 * 값은 설정이다 — 쇼핑몰마다 다르므로 코드에 고정하지 않는다.
 *
 * <ul>
 *   <li>구간은 시작 포함 · 끝 제외다. 끝이 시작보다 이르거나 같으면 자정을 넘는 구간이고 <b>시작 날짜</b>에 속한다({@code 00:00-00:00} 은 하루 24시간).</li>
 *   <li>휴무일은 요일 구간보다 우선한다 — 그 날짜에 시작하는 구간을 모두 닫는다. 전날 시작한 자정 넘김 구간은 그대로 끝까지 연다.</li>
 *   <li>벽시계 시각은 {@link ZonedDateTime} 으로 바꾼다 — 서머타임 공백 안의 시각(시작 · 끝 모두)은 공백 길이만큼 뒤로 밀고, 겹침은 이른 오프셋으로 본다.</li>
 *   <li>요일을 넘어 겹치거나 맞닿는 구간(월 {@code 22:00-02:00} + 화 {@code 01:00-09:00})은 허용하고 하나로 이어서 본다.</li>
 *   <li>앞으로 찾는 범위는 {@value #SEARCH_DAYS}일이다 — 그 안에 열리지(닫히지) 않으면 빈 값이다.</li>
 * </ul>
 */
public final class BusinessHours {

    public static final int SEARCH_DAYS = 31;

    private final ZoneId zone;
    private final Map<DayOfWeek, List<Window>> weekly;
    private final Set<LocalDate> closedDates;

    public BusinessHours(ZoneId zone, Map<DayOfWeek, List<Window>> weekly, Set<LocalDate> closedDates) {
        this.zone = Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(weekly, "weekly");
        this.closedDates = Set.copyOf(Objects.requireNonNull(closedDates, "closedDates"));
        Map<DayOfWeek, List<Window>> copy = new EnumMap<>(DayOfWeek.class);
        weekly.forEach((day, windows) -> {
            List<Window> sorted = windows.stream().sorted(Comparator.comparing(Window::start)).toList();
            requireNoOverlap(day, sorted);
            if (!sorted.isEmpty()) {
                copy.put(day, sorted);
            }
        });
        if (copy.isEmpty()) {
            throw new IllegalArgumentException("상담 영업시간 구간이 하나도 없습니다.");
        }
        this.weekly = Map.copyOf(copy);
    }

    public ZoneId zone() {
        return zone;
    }

    /** 지금 상담 영업시간 안인가. */
    public boolean isOpen(Instant at) {
        return segments(localDate(at).minusDays(1), localDate(at)).stream().anyMatch(segment -> segment.contains(at));
    }

    /**
     * 지금 이어지는 영업시간이 끝나는 시각 — 맞닿거나 겹치는 구간은 이어서 본다. 영업시간 밖이거나 {@value #SEARCH_DAYS}일 안에 끝나지 않으면 빈 값이다.
     */
    public Optional<Instant> closesAt(Instant at) {
        Instant limit = at.plus(Duration.ofDays(SEARCH_DAYS));
        List<Segment> segments = segments(localDate(at).minusDays(1), localDate(limit));
        Instant current = at;
        boolean open = false;
        while (true) {
            Instant moment = current;
            Optional<Instant> extended = segments.stream().filter(segment -> segment.contains(moment)).map(Segment::end).max(Comparator.naturalOrder());
            if (extended.isEmpty()) {
                break;
            }
            open = true;
            current = extended.get();
            if (current.isAfter(limit)) {
                return Optional.empty();
            }
        }
        return open ? Optional.of(current) : Optional.empty();
    }

    /**
     * 지금 이어지는 영업시간이 시작된 시각 — {@link #closesAt} 의 반대 방향이다. 맞닿거나 겹치는 구간은 이어서 본다(전날 시작한 자정 넘김 구간 포함).
     * 영업시간 밖이거나 {@value #SEARCH_DAYS}일 넘게 이어져 그 안에서 시작을 찾지 못하면 빈 값이다.
     */
    public Optional<Instant> openedAt(Instant at) {
        if (!isOpen(at)) {
            return Optional.empty();
        }
        Instant limit = at.minus(Duration.ofDays(SEARCH_DAYS));
        List<Segment> segments = segments(localDate(limit).minusDays(1), localDate(at));
        Instant current = at;
        while (true) {
            Instant moment = current;
            // 지금 구간(start ≤ moment < end)과 moment 에 끝나는 앞 구간(end == moment)을 함께 본다 — 맞닿으면 이어진 영업시간이다
            Instant earliest = segments.stream()
                .filter(segment -> !segment.start().isAfter(moment) && !segment.end().isBefore(moment))
                .map(Segment::start)
                .min(Comparator.naturalOrder())
                .orElse(moment);
            if (!earliest.isBefore(moment)) {
                return Optional.of(moment);
            }
            if (earliest.isBefore(limit)) {
                return Optional.empty();
            }
            current = earliest;
        }
    }

    /** 가장 이른 영업 시작 시각. 지금 영업시간 안이면 {@code at} 그대로, {@value #SEARCH_DAYS}일 안에 열리지 않으면 빈 값이다. */
    public Optional<Instant> nextOpenAt(Instant at) {
        if (isOpen(at)) {
            return Optional.of(at);
        }
        Instant limit = at.plus(Duration.ofDays(SEARCH_DAYS));
        return segments(localDate(at), localDate(limit)).stream()
            .map(Segment::start)
            .filter(start -> start.isAfter(at) && !start.isAfter(limit))
            .min(Comparator.naturalOrder());
    }

    private LocalDate localDate(Instant at) {
        return at.atZone(zone).toLocalDate();
    }

    /** {@code from} ~ {@code to}(포함) 날짜에 시작하는 실제 구간. 휴무일은 건너뛴다. */
    private List<Segment> segments(LocalDate from, LocalDate to) {
        List<Segment> segments = new ArrayList<>();
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            if (closedDates.contains(date)) {
                continue;
            }
            for (Window window : weekly.getOrDefault(date.getDayOfWeek(), List.of())) {
                Instant start = ZonedDateTime.of(date, window.start(), zone).toInstant();
                LocalDate endDate = window.overnight() ? date.plusDays(1) : date;
                Instant end = ZonedDateTime.of(endDate, window.end(), zone).toInstant();
                if (end.isAfter(start)) {
                    segments.add(new Segment(start, end));
                }
            }
        }
        return segments;
    }

    /** 같은 날 구간은 겹치지 않는다 — 시작 순으로 앞 구간의 끝이 다음 시작보다 늦으면 겹침이다. 자정 넘김 구간은 그날 마지막이어야 한다. */
    private static void requireNoOverlap(DayOfWeek day, List<Window> sorted) {
        for (int i = 1; i < sorted.size(); i++) {
            Window previous = sorted.get(i - 1);
            Window next = sorted.get(i);
            if (previous.overnight() || previous.end().isAfter(next.start())) {
                throw new IllegalArgumentException("상담 영업시간 구간이 겹칩니다: " + day + " " + previous + ", " + next);
            }
        }
    }

    /**
     * 하루 안의 영업 구간 — 시작 포함 · 끝 제외.
     *
     * @param end 시작보다 이르거나 같으면 다음 날 그 시각까지다(자정 넘김, 시작 날짜 귀속)
     */
    public record Window(LocalTime start, LocalTime end) {

        public Window {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
        }

        public boolean overnight() {
            return !end.isAfter(start);
        }

        @Override
        public String toString() {
            return start + "-" + end;
        }
    }

    private record Segment(Instant start, Instant end) {

        boolean contains(Instant at) {
            return !at.isBefore(start) && at.isBefore(end);
        }
    }
}
