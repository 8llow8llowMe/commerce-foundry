package com.commercefoundry.domainlayer.conversation.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.conversation.domain.model.BusinessHours.Window;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** 시험 값은 합성 일정이다 — 실제 쇼핑몰 영업시간이 아니다. */
class BusinessHoursTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    @Test
    void weekdayWindowsAreStartInclusiveEndExclusiveAndCloseAtTheLunchBreak() {
        BusinessHours hours = weekdays(SEOUL, "09:00-12:00", "13:00-18:00");

        assertThat(hours.isOpen(seoul("2026-12-16T08:59"))).isFalse();
        assertThat(hours.isOpen(seoul("2026-12-16T09:00"))).isTrue();
        assertThat(hours.closesAt(seoul("2026-12-16T10:00"))).contains(seoul("2026-12-16T12:00"));
        assertThat(hours.isOpen(seoul("2026-12-16T12:00"))).isFalse();
        assertThat(hours.closesAt(seoul("2026-12-16T12:30"))).isEmpty();
        assertThat(hours.nextOpenAt(seoul("2026-12-16T12:30"))).contains(seoul("2026-12-16T13:00"));
        assertThat(hours.nextOpenAt(seoul("2026-12-16T10:00"))).contains(seoul("2026-12-16T10:00"));
    }

    @Test
    void weekendIsClosedAndTheNextOpeningIsMondayMorning() {
        BusinessHours hours = weekdays(SEOUL, "09:00-18:00");

        assertThat(hours.isOpen(seoul("2026-12-18T18:00"))).isFalse();
        assertThat(hours.isOpen(seoul("2026-12-19T12:00"))).isFalse();
        assertThat(hours.nextOpenAt(seoul("2026-12-18T18:00"))).contains(seoul("2026-12-21T09:00"));
    }

    @Test
    void touchingWindowsCloseOnlyAtTheEndOfTheContinuousRun() {
        BusinessHours hours = weekdays(SEOUL, "09:00-12:00", "12:00-18:00");

        assertThat(hours.isOpen(seoul("2026-12-16T12:00"))).isTrue();
        assertThat(hours.closesAt(seoul("2026-12-16T10:00"))).contains(seoul("2026-12-16T18:00"));
    }

    @Test
    void overnightWindowBelongsToItsStartDate() {
        BusinessHours hours = new BusinessHours(SEOUL, Map.of(DayOfWeek.FRIDAY, windows("22:00-02:00")), Set.of());

        assertThat(hours.isOpen(seoul("2026-12-18T21:59"))).isFalse();
        assertThat(hours.nextOpenAt(seoul("2026-12-18T21:00"))).contains(seoul("2026-12-18T22:00"));
        assertThat(hours.isOpen(seoul("2026-12-19T01:00"))).isTrue();
        assertThat(hours.closesAt(seoul("2026-12-19T01:00"))).contains(seoul("2026-12-19T02:00"));
        assertThat(hours.isOpen(seoul("2026-12-19T02:00"))).isFalse();
        // 토요일 자체에는 구간이 없다 — 토요일 22:00 은 닫혀 있다
        assertThat(hours.isOpen(seoul("2026-12-19T23:00"))).isFalse();
    }

    @Test
    void closedDateOverridesTheWeekdayAndClosesOnlyWindowsStartingThatDay() {
        BusinessHours weekday = new BusinessHours(SEOUL, weekdayMap("09:00-18:00"), Set.of(LocalDate.parse("2026-12-23")));
        assertThat(weekday.isOpen(seoul("2026-12-23T10:00"))).isFalse();
        assertThat(weekday.nextOpenAt(seoul("2026-12-23T10:00"))).contains(seoul("2026-12-24T09:00"));

        Map<DayOfWeek, List<Window>> friday = Map.of(DayOfWeek.FRIDAY, windows("22:00-02:00"));
        BusinessHours saturdayHoliday = new BusinessHours(SEOUL, friday, Set.of(LocalDate.parse("2026-12-19")));
        assertThat(saturdayHoliday.isOpen(seoul("2026-12-19T01:00"))).isTrue();
        BusinessHours fridayHoliday = new BusinessHours(SEOUL, friday, Set.of(LocalDate.parse("2026-12-18")));
        assertThat(fridayHoliday.isOpen(seoul("2026-12-18T23:00"))).isFalse();
        assertThat(fridayHoliday.isOpen(seoul("2026-12-19T01:00"))).isFalse();
        assertThat(fridayHoliday.nextOpenAt(seoul("2026-12-18T23:00"))).contains(seoul("2026-12-25T22:00"));
    }

    @Test
    void equalStartAndEndIsAWholeDay() {
        BusinessHours monday = new BusinessHours(SEOUL, Map.of(DayOfWeek.MONDAY, windows("00:00-00:00")), Set.of());
        assertThat(monday.isOpen(seoul("2026-12-21T00:00"))).isTrue();
        assertThat(monday.closesAt(seoul("2026-12-21T10:00"))).contains(seoul("2026-12-22T00:00"));

        Map<DayOfWeek, List<Window>> everyDay = new EnumMap<>(DayOfWeek.class);
        Arrays.stream(DayOfWeek.values()).forEach(day -> everyDay.put(day, windows("00:00-00:00")));
        BusinessHours always = new BusinessHours(SEOUL, everyDay, Set.of());
        assertThat(always.isOpen(seoul("2026-12-21T10:00"))).isTrue();
        // 31일 안에 끝나지 않는다
        assertThat(always.closesAt(seoul("2026-12-21T10:00"))).isEmpty();
    }

    @Test
    void nextOpeningIsSearchedOnlyWithinThirtyOneDays() {
        Map<DayOfWeek, List<Window>> monday = Map.of(DayOfWeek.MONDAY, windows("09:00-18:00"));
        Instant afterClose = seoul("2027-01-04T19:00");

        BusinessHours threeHolidays = new BusinessHours(SEOUL, monday, dates("2027-01-11", "2027-01-18", "2027-01-25"));
        assertThat(threeHolidays.nextOpenAt(afterClose)).contains(seoul("2027-02-01T09:00"));

        BusinessHours fourHolidays = new BusinessHours(SEOUL, monday, dates("2027-01-11", "2027-01-18", "2027-01-25", "2027-02-01"));
        assertThat(fourHolidays.nextOpenAt(afterClose)).isEmpty();
        assertThat(fourHolidays.isOpen(afterClose)).isFalse();
    }

    @Test
    void wallClockWindowsFollowDaylightSavingTime() {
        // 2027-03-14 02:00 에 뉴욕이 EST(-05) → EDT(-04) 로 바뀐다
        BusinessHours overnight = new BusinessHours(NEW_YORK, Map.of(DayOfWeek.SATURDAY, windows("22:00-06:00")), Set.of());
        assertThat(overnight.isOpen(Instant.parse("2027-03-14T03:00:00Z"))).isTrue();
        assertThat(overnight.closesAt(Instant.parse("2027-03-14T05:00:00Z"))).contains(Instant.parse("2027-03-14T10:00:00Z"));
        assertThat(overnight.isOpen(Instant.parse("2027-03-14T10:00:00Z"))).isFalse();

        BusinessHours monday = new BusinessHours(NEW_YORK, Map.of(DayOfWeek.MONDAY, windows("09:00-17:00")), Set.of());
        assertThat(monday.nextOpenAt(Instant.parse("2027-03-14T12:00:00Z"))).contains(Instant.parse("2027-03-15T13:00:00Z"));
        assertThat(monday.nextOpenAt(Instant.parse("2027-03-09T12:00:00Z"))).contains(Instant.parse("2027-03-15T13:00:00Z"));
        assertThat(monday.nextOpenAt(Instant.parse("2027-03-02T12:00:00Z"))).contains(Instant.parse("2027-03-08T14:00:00Z"));

        // 공백(02:00~03:00) 안의 시작은 공백 뒤로 민다
        BusinessHours gap = new BusinessHours(NEW_YORK, Map.of(DayOfWeek.SUNDAY, windows("02:30-04:00")), Set.of());
        assertThat(gap.nextOpenAt(Instant.parse("2027-03-14T06:00:00Z"))).contains(Instant.parse("2027-03-14T07:30:00Z"));
    }

    @Test
    void endInsideTheDaylightSavingGapMovesLaterByTheGapLength() {
        // 2027-03-14 뉴욕 02:00~03:00 공백 — 끝 02:30 은 03:30 EDT(07:30Z)가 된다. 시작 01:00 EST 는 06:00Z
        BusinessHours hours = new BusinessHours(NEW_YORK, Map.of(DayOfWeek.SUNDAY, windows("01:00-02:30")), Set.of());

        assertThat(hours.closesAt(Instant.parse("2027-03-14T06:30:00Z"))).contains(Instant.parse("2027-03-14T07:30:00Z"));
        assertThat(hours.isOpen(Instant.parse("2027-03-14T07:15:00Z"))).isTrue();
        assertThat(hours.isOpen(Instant.parse("2027-03-14T07:30:00Z"))).isFalse();
    }

    @Test
    void overlapAcrossDaysIsAllowedAndReadAsOneRun() {
        Map<DayOfWeek, List<Window>> weekly = Map.of(DayOfWeek.MONDAY, windows("22:00-02:00"), DayOfWeek.TUESDAY, windows("01:00-09:00"));
        BusinessHours hours = new BusinessHours(SEOUL, weekly, Set.of());

        assertThat(hours.isOpen(seoul("2026-12-22T01:30"))).isTrue();
        assertThat(hours.closesAt(seoul("2026-12-21T23:00"))).contains(seoul("2026-12-22T09:00"));
        assertThat(hours.isOpen(seoul("2026-12-22T09:00"))).isFalse();
    }

    @Test
    void openedAtIsTheStartOfTheCurrentRunAndEmptyWhenClosed() {
        BusinessHours hours = weekdays(SEOUL, "09:00-12:00", "13:00-18:00");

        assertThat(hours.openedAt(seoul("2026-12-16T10:00"))).contains(seoul("2026-12-16T09:00"));
        assertThat(hours.openedAt(seoul("2026-12-16T09:00"))).contains(seoul("2026-12-16T09:00"));
        assertThat(hours.openedAt(seoul("2026-12-16T15:00"))).contains(seoul("2026-12-16T13:00"));
        assertThat(hours.openedAt(seoul("2026-12-16T12:00"))).isEmpty();
        assertThat(hours.openedAt(seoul("2026-12-16T12:30"))).isEmpty();
        assertThat(hours.openedAt(seoul("2026-12-19T10:00"))).isEmpty();
    }

    @Test
    void openedAtFollowsTouchingAndOvernightRunsBackwards() {
        BusinessHours touching = weekdays(SEOUL, "09:00-12:00", "12:00-18:00");
        assertThat(touching.openedAt(seoul("2026-12-16T12:00"))).contains(seoul("2026-12-16T09:00"));
        assertThat(touching.openedAt(seoul("2026-12-16T17:00"))).contains(seoul("2026-12-16T09:00"));

        BusinessHours friday = new BusinessHours(SEOUL, Map.of(DayOfWeek.FRIDAY, windows("22:00-02:00")), Set.of());
        assertThat(friday.openedAt(seoul("2026-12-19T01:00"))).contains(seoul("2026-12-18T22:00"));

        Map<DayOfWeek, List<Window>> weekly = Map.of(DayOfWeek.MONDAY, windows("22:00-02:00"), DayOfWeek.TUESDAY, windows("01:00-09:00"));
        BusinessHours acrossDays = new BusinessHours(SEOUL, weekly, Set.of());
        assertThat(acrossDays.openedAt(seoul("2026-12-22T08:00"))).contains(seoul("2026-12-21T22:00"));

        // 전날이 휴무일이면 그날 시작한 자정 넘김 구간이 없다 — 이어지지 않는다
        BusinessHours mondayHoliday = new BusinessHours(SEOUL, weekly, dates("2026-12-21"));
        assertThat(mondayHoliday.openedAt(seoul("2026-12-22T08:00"))).contains(seoul("2026-12-22T01:00"));
    }

    @Test
    void openedAtIsEmptyWhenTheRunStartedMoreThanThirtyOneDaysAgo() {
        Map<DayOfWeek, List<Window>> everyDay = new EnumMap<>(DayOfWeek.class);
        Arrays.stream(DayOfWeek.values()).forEach(day -> everyDay.put(day, windows("00:00-00:00")));

        assertThat(new BusinessHours(SEOUL, everyDay, Set.of()).openedAt(seoul("2026-12-21T10:00"))).isEmpty();
        BusinessHours sinceHoliday = new BusinessHours(SEOUL, everyDay, dates("2026-12-14"));
        assertThat(sinceHoliday.openedAt(seoul("2026-12-21T10:00"))).contains(seoul("2026-12-15T00:00"));
    }

    @Test
    void openedAtFollowsDaylightSavingTime() {
        // 2027-03-14 02:00 에 뉴욕이 EST(-05) → EDT(-04). 토 22:00 EST 는 03:00Z
        BusinessHours overnight = new BusinessHours(NEW_YORK, Map.of(DayOfWeek.SATURDAY, windows("22:00-06:00")), Set.of());
        assertThat(overnight.openedAt(Instant.parse("2027-03-14T09:00:00Z"))).contains(Instant.parse("2027-03-14T03:00:00Z"));

        // 공백 안의 시작 02:30 은 03:30 EDT(07:30Z)로 밀린다
        BusinessHours gap = new BusinessHours(NEW_YORK, Map.of(DayOfWeek.SUNDAY, windows("02:30-04:00")), Set.of());
        assertThat(gap.openedAt(Instant.parse("2027-03-14T07:45:00Z"))).contains(Instant.parse("2027-03-14T07:30:00Z"));
    }

    @Test
    void refusesEmptyOrOverlappingSchedules() {
        assertThatThrownBy(() -> new BusinessHours(SEOUL, Map.of(DayOfWeek.MONDAY, List.of()), Set.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> weekdays(SEOUL, "09:00-12:00", "11:00-13:00")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> weekdays(SEOUL, "22:00-02:00", "23:00-23:30")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> weekdays(SEOUL, "09:00-12:00", "09:00-10:00")).isInstanceOf(IllegalArgumentException.class);
    }

    private static BusinessHours weekdays(ZoneId zone, String... windows) {
        return new BusinessHours(zone, weekdayMap(windows), Set.of());
    }

    private static Map<DayOfWeek, List<Window>> weekdayMap(String... windows) {
        Map<DayOfWeek, List<Window>> weekly = new EnumMap<>(DayOfWeek.class);
        for (DayOfWeek day : List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)) {
            weekly.put(day, windows(windows));
        }
        return weekly;
    }

    private static List<Window> windows(String... values) {
        return Arrays.stream(values).map(value -> value.split("-"))
            .map(bounds -> new Window(LocalTime.parse(bounds[0]), LocalTime.parse(bounds[1]))).toList();
    }

    private static Set<LocalDate> dates(String... values) {
        return Arrays.stream(values).map(LocalDate::parse).collect(Collectors.toSet());
    }

    private static Instant seoul(String localDateTime) {
        return LocalDateTime.parse(localDateTime).atZone(SEOUL).toInstant();
    }
}
