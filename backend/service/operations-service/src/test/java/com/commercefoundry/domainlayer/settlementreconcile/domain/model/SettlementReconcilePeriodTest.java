package com.commercefoundry.domainlayer.settlementreconcile.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.settlementreconcile.domain.model.SettlementReconcilePeriod.Violation;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 오늘은 2026-11-30(KST) — 어제 11-29, 오늘 − 90일 09-01. */
class SettlementReconcilePeriodTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 30);
    private static final LocalDate YESTERDAY = LocalDate.of(2026, 11, 29);
    private static final LocalDate OLDEST = LocalDate.of(2026, 9, 1);

    private static SettlementReconcilePeriod period(LocalDate from, LocalDate to) {
        return new SettlementReconcilePeriod(from, to);
    }

    @Test
    @DisplayName("하루짜리 기간은 묶음 하나이고 그 하루다")
    void oneDayIsOneBatch() {
        var period = period(YESTERDAY, YESTERDAY);

        assertThat(period.dayCount()).isEqualTo(1);
        assertThat(period.batches()).containsExactly(period);
        assertThat(period.datesNewestFirst()).containsExactly(YESTERDAY);
    }

    @Test
    @DisplayName("7일은 묶음 하나다 — 시작 · 끝을 포함해 7일")
    void sevenDaysAreOneBatch() {
        var period = period(YESTERDAY.minusDays(6), YESTERDAY);

        assertThat(period.dayCount()).isEqualTo(7);
        assertThat(period.fitsOneBatch()).isTrue();
        assertThat(period.batches()).containsExactly(period);
    }

    @Test
    @DisplayName("8일은 둘로 나뉜다 — 최신 7일이 먼저고 가장 오래된 하루가 나중이다")
    void eightDaysSplitIntoNewestSevenAndOldestOne() {
        var period = period(YESTERDAY.minusDays(7), YESTERDAY);

        assertThat(period.fitsOneBatch()).isFalse();
        assertThat(period.batches()).containsExactly(
            period(YESTERDAY.minusDays(6), YESTERDAY),
            period(YESTERDAY.minusDays(7), YESTERDAY.minusDays(7)));
    }

    @Test
    @DisplayName("90일은 13개로 나뉜다 — 7일 12개 + 6일 1개, 최신 먼저, 빈틈도 겹침도 없다")
    void ninetyDaysSplitIntoThirteenContiguousBatches() {
        var period = period(OLDEST, YESTERDAY);

        List<SettlementReconcilePeriod> batches = period.batches();

        assertThat(period.dayCount()).isEqualTo(90);
        assertThat(batches).hasSize(13);
        assertThat(batches.get(0)).isEqualTo(period(LocalDate.of(2026, 11, 23), YESTERDAY));
        assertThat(batches.get(12)).isEqualTo(period(OLDEST, LocalDate.of(2026, 9, 6)));
        assertThat(batches.subList(0, 12)).allMatch(SettlementReconcilePeriod::fitsOneBatch).allMatch(batch -> batch.dayCount() == 7);
        assertThat(batches.get(12).dayCount()).isEqualTo(6);
        assertThat(batches.get(0).to()).isEqualTo(YESTERDAY);
        assertThat(batches.get(12).from()).isEqualTo(OLDEST);
        for (int index = 1; index < batches.size(); index++) {
            // 다음(더 오래된) 묶음의 끝은 앞 묶음의 시작 하루 전이다
            assertThat(batches.get(index).to()).isEqualTo(batches.get(index - 1).from().minusDays(1));
        }
        assertThat(batches.stream().mapToInt(SettlementReconcilePeriod::dayCount).sum()).isEqualTo(90);
    }

    @Test
    @DisplayName("묶음 날짜를 이으면 기간 전체를 최신순으로 한 번씩 덮는다")
    void batchDatesCoverThePeriodNewestFirstExactlyOnce() {
        var period = period(OLDEST, YESTERDAY);

        List<LocalDate> fromBatches = period.batches().stream().flatMap(batch -> batch.datesNewestFirst().stream()).toList();

        assertThat(fromBatches).isEqualTo(period.datesNewestFirst()).doesNotHaveDuplicates().hasSize(90);
        assertThat(fromBatches.get(0)).isEqualTo(YESTERDAY);
        assertThat(fromBatches.get(89)).isEqualTo(OLDEST);
    }

    @Test
    @DisplayName("시작이 종료보다 늦으면 만들 수 없다")
    void rejectsReversedPeriod() {
        assertThatThrownBy(() -> period(YESTERDAY, YESTERDAY.minusDays(1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("허용 범위 — 어제까지 · 오늘 − 90일부터. 경계 하루 안쪽은 위반이 없다")
    void boundariesInsideAreAllowed() {
        assertThat(SettlementReconcilePeriod.violation(OLDEST, YESTERDAY, TODAY)).isEmpty();
        assertThat(SettlementReconcilePeriod.violation(YESTERDAY, YESTERDAY, TODAY)).isEmpty();
        assertThat(SettlementReconcilePeriod.reconcilable(OLDEST, TODAY)).isTrue();
        assertThat(SettlementReconcilePeriod.reconcilable(YESTERDAY, TODAY)).isTrue();
    }

    @Test
    @DisplayName("경계 하루 밖은 위반 — 종료일이 오늘 · 미래, 시작일이 91일 전, 순서가 뒤집힘")
    void boundariesOutsideAreViolations() {
        assertThat(SettlementReconcilePeriod.violation(YESTERDAY, TODAY, TODAY)).contains(Violation.TO_NOT_PAST);
        assertThat(SettlementReconcilePeriod.violation(TODAY, TODAY, TODAY)).contains(Violation.TO_NOT_PAST);
        assertThat(SettlementReconcilePeriod.violation(YESTERDAY, TODAY.plusDays(3), TODAY)).contains(Violation.TO_NOT_PAST);
        assertThat(SettlementReconcilePeriod.violation(OLDEST.minusDays(1), YESTERDAY, TODAY)).contains(Violation.FROM_TOO_OLD);
        assertThat(SettlementReconcilePeriod.violation(YESTERDAY, YESTERDAY.minusDays(1), TODAY)).contains(Violation.ORDER_INVALID);
        assertThat(SettlementReconcilePeriod.reconcilable(TODAY, TODAY)).isFalse();
        assertThat(SettlementReconcilePeriod.reconcilable(OLDEST.minusDays(1), TODAY)).isFalse();
    }

    @Test
    @DisplayName("위반이 여럿이면 순서 → 종료일 → 시작일 순으로 첫 번째만 알린다")
    void reportsFirstViolationInFixedOrder() {
        assertThat(SettlementReconcilePeriod.violation(TODAY.plusDays(2), TODAY, TODAY)).contains(Violation.ORDER_INVALID);
        assertThat(SettlementReconcilePeriod.violation(OLDEST.minusDays(5), TODAY, TODAY)).contains(Violation.TO_NOT_PAST);
        Optional<Violation> none = SettlementReconcilePeriod.violation(OLDEST, YESTERDAY, TODAY);
        assertThat(none).isEmpty();
    }

    @Test
    @DisplayName("오늘은 UTC 가 아니라 KST 날짜다 — UTC 로는 아직 어제인 시각")
    void todayIsKstDate() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-29T16:30:00Z"), ZoneOffset.UTC);

        assertThat(SettlementReconcilePeriod.today(clock)).isEqualTo(TODAY);
    }
}
