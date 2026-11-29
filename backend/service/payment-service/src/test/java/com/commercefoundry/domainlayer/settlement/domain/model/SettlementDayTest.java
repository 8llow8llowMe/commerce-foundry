package com.commercefoundry.domainlayer.settlement.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 매출일 요약의 허용 전이 표 전부 — 허용 · 거절 · 리스 만료 · 실행 아이디 불일치. */
class SettlementDayTest {

    private static final LocalDate SOLD_DATE = LocalDate.parse("2026-11-20");
    private static final Instant NOW = Instant.parse("2026-11-21T00:00:00Z");
    private static final Duration LEASE = SettlementDay.DEFAULT_CLAIM_LEASE;
    private static final long RUN = 101L;
    private static final long OTHER_RUN = 202L;
    private static final SettlementCollectionSummary SUMMARY = new SettlementCollectionSummary(3, 90_000, 2_700, 87_300, CurrencyCode.KRW);

    @Test
    @DisplayName("처음 잡으면 COLLECTING — 실행 아이디 · 시작 시각을 남기고 요약 칸은 0, 수집 · 대사 시각은 비어 있다")
    void claimedStartsCollecting() {
        SettlementDay day = collecting();

        assertThat(day.status()).isEqualTo(SettlementDayStatus.COLLECTING);
        assertThat(day.runId()).isEqualTo(RUN);
        assertThat(day.runStartedAt()).isEqualTo(NOW);
        assertThat(day.itemCount()).isZero();
        assertThat(day.pgAmountTotal()).isZero();
        assertThat(day.mismatchCount()).isZero();
        assertThat(day.collectedAt()).isNull();
        assertThat(day.reconciledAt()).isNull();
        assertThat(day.version()).isNull();
    }

    @Test
    @DisplayName("COLLECTING → COLLECTED(같은 실행) 는 요약 칸을 이번 수집 값으로 채운다")
    void collectingToCollected() {
        SettlementDay day = collecting().collected(RUN, SUMMARY, NOW.plusSeconds(10));

        assertThat(day.status()).isEqualTo(SettlementDayStatus.COLLECTED);
        assertThat(day.itemCount()).isEqualTo(3);
        assertThat(day.pgAmountTotal()).isEqualTo(90_000);
        assertThat(day.feeTotal()).isEqualTo(2_700);
        assertThat(day.payOutTotal()).isEqualTo(87_300);
        assertThat(day.collectedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(day.runId()).isEqualTo(RUN);
        assertThat(day.runStartedAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("COLLECTED → RECONCILED(같은 실행) 는 불일치 수 · 대사 시각을 남긴다")
    void collectedToReconciled() {
        SettlementDay day = collected().reconcile(RUN, 2, NOW.plusSeconds(20));

        assertThat(day.status()).isEqualTo(SettlementDayStatus.RECONCILED);
        assertThat(day.mismatchCount()).isEqualTo(2);
        assertThat(day.reconciledAt()).isEqualTo(NOW.plusSeconds(20));
        assertThat(day.collectedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(day.itemCount()).isEqualTo(3);
    }

    @ParameterizedTest
    @EnumSource(value = SettlementDayStatus.class, names = {"COLLECTING", "COLLECTED"})
    @DisplayName("COLLECTING · COLLECTED → FAILED(같은 실행) 는 요약 칸을 그대로 둔다")
    void failKeepsSummary(SettlementDayStatus status) {
        SettlementDay before = in(status);

        SettlementDay failed = before.fail(RUN);

        assertThat(failed.status()).isEqualTo(SettlementDayStatus.FAILED);
        assertThat(failed.itemCount()).isEqualTo(before.itemCount());
        assertThat(failed.pgAmountTotal()).isEqualTo(before.pgAmountTotal());
        assertThat(failed.collectedAt()).isEqualTo(before.collectedAt());
        assertThat(failed.runId()).isEqualTo(RUN);
    }

    @ParameterizedTest
    @EnumSource(value = SettlementDayStatus.class, names = {"COLLECTED", "RECONCILED", "FAILED"})
    @DisplayName("COLLECTED · RECONCILED · FAILED 는 리스와 무관하게 다시 잡을 수 있다 — 새 실행으로 COLLECTING, 요약 · 불일치 수 · 시각 · 버전은 그대로")
    void claimFromSettledStatus(SettlementDayStatus status) {
        SettlementDay before = in(status);

        SettlementDay claimed = before.claim(OTHER_RUN, NOW.plusSeconds(30), LEASE);

        assertThat(claimed.status()).isEqualTo(SettlementDayStatus.COLLECTING);
        assertThat(claimed.runId()).isEqualTo(OTHER_RUN);
        assertThat(claimed.runStartedAt()).isEqualTo(NOW.plusSeconds(30));
        assertThat(claimed.id()).isEqualTo(before.id());
        assertThat(claimed.itemCount()).isEqualTo(before.itemCount());
        assertThat(claimed.pgAmountTotal()).isEqualTo(before.pgAmountTotal());
        assertThat(claimed.mismatchCount()).isEqualTo(before.mismatchCount());
        assertThat(claimed.collectedAt()).isEqualTo(before.collectedAt());
        assertThat(claimed.reconciledAt()).isEqualTo(before.reconciledAt());
        assertThat(claimed.version()).isEqualTo(before.version());
    }

    @Test
    @DisplayName("리스 안의 COLLECTING 은 다시 잡지 못한다 — 같은 실행 아이디여도, 리스 끝 1ns 전까지")
    void claimRejectedWhileLeaseActive() {
        SettlementDay day = collecting();

        assertThatThrownBy(() -> day.claim(OTHER_RUN, NOW, LEASE)).isInstanceOf(SettlementTransitionException.class)
            .hasMessageContaining("status=COLLECTING").hasMessageContaining("action=claim");
        assertThatThrownBy(() -> day.claim(OTHER_RUN, NOW.plus(LEASE).minusNanos(1), LEASE)).isInstanceOf(SettlementTransitionException.class);
        assertThatThrownBy(() -> day.claim(RUN, NOW.plusSeconds(1), LEASE)).isInstanceOf(SettlementTransitionException.class);
        assertThatThrownBy(() -> day.claim(OTHER_RUN, NOW.minusSeconds(1), LEASE)).isInstanceOf(SettlementTransitionException.class);
    }

    @Test
    @DisplayName("리스가 끝난 COLLECTING 은 넘겨받는다 — 리스 끝 시각부터, 요약 칸은 그대로")
    void claimTakesOverExpiredLease() {
        SettlementDay stale = collected().claim(RUN + 1, NOW.plusSeconds(60), LEASE);

        SettlementDay atBoundary = stale.claim(OTHER_RUN, NOW.plusSeconds(60).plus(LEASE), LEASE);
        SettlementDay later = stale.claim(OTHER_RUN, NOW.plus(Duration.ofHours(3)), LEASE);

        assertThat(atBoundary.status()).isEqualTo(SettlementDayStatus.COLLECTING);
        assertThat(atBoundary.runId()).isEqualTo(OTHER_RUN);
        assertThat(atBoundary.runStartedAt()).isEqualTo(NOW.plusSeconds(60).plus(LEASE));
        assertThat(atBoundary.itemCount()).isEqualTo(3);
        assertThat(atBoundary.collectedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(later.runId()).isEqualTo(OTHER_RUN);
    }

    @Test
    @DisplayName("리스가 끝나 다른 실행이 잡은 뒤에는 늦게 끝난 실행이 수집 · 대사 · 실패를 기록하지 못한다")
    void lateRunCannotOverwriteNewRun() {
        SettlementDay takenOver = collecting().claim(OTHER_RUN, NOW.plus(LEASE), LEASE);

        assertThatThrownBy(() -> takenOver.collected(RUN, SUMMARY, NOW.plus(LEASE).plusSeconds(1))).isInstanceOf(SettlementTransitionException.class)
            .hasMessageContaining("status=COLLECTING").hasMessageContaining("action=collected");
        assertThatThrownBy(() -> takenOver.fail(RUN)).isInstanceOf(SettlementTransitionException.class).hasMessageContaining("action=fail");

        SettlementDay newCollected = takenOver.collected(OTHER_RUN, SUMMARY, NOW.plus(LEASE).plusSeconds(2));

        assertThatThrownBy(() -> newCollected.reconcile(RUN, 0, NOW.plus(LEASE).plusSeconds(3))).isInstanceOf(SettlementTransitionException.class)
            .hasMessageContaining("status=COLLECTED").hasMessageContaining("action=reconcile");
        assertThatThrownBy(() -> newCollected.fail(RUN)).isInstanceOf(SettlementTransitionException.class);
        assertThat(newCollected.reconcile(OTHER_RUN, 0, NOW.plus(LEASE).plusSeconds(3)).status()).isEqualTo(SettlementDayStatus.RECONCILED);
    }

    @ParameterizedTest
    @EnumSource(value = SettlementDayStatus.class, names = {"COLLECTED", "RECONCILED", "FAILED"})
    @DisplayName("COLLECTING 이 아니면 같은 실행이어도 수집 완료를 거절한다")
    void collectedRejectedOutsideCollecting(SettlementDayStatus status) {
        SettlementDay day = in(status);

        assertThatThrownBy(() -> day.collected(RUN, SUMMARY, NOW.plusSeconds(40))).isInstanceOf(SettlementTransitionException.class)
            .hasMessageContaining("status=" + status.name()).hasMessageContaining("action=collected");
    }

    @ParameterizedTest
    @EnumSource(value = SettlementDayStatus.class, names = {"COLLECTING", "RECONCILED", "FAILED"})
    @DisplayName("COLLECTED 가 아니면 같은 실행이어도 대사 완료를 거절한다 — 다시 잡아 수집부터")
    void reconcileRejectedOutsideCollected(SettlementDayStatus status) {
        SettlementDay day = in(status);

        assertThatThrownBy(() -> day.reconcile(RUN, 0, NOW.plusSeconds(40))).isInstanceOf(SettlementTransitionException.class)
            .hasMessageContaining("status=" + status.name()).hasMessageContaining("action=reconcile");
    }

    @ParameterizedTest
    @EnumSource(value = SettlementDayStatus.class, names = {"RECONCILED", "FAILED"})
    @DisplayName("RECONCILED · FAILED 는 같은 실행이어도 실패로 바꾸지 않는다 — 대사 완료를 되돌리지 않는다")
    void failRejectedAfterSettled(SettlementDayStatus status) {
        SettlementDay day = in(status);

        assertThatThrownBy(() -> day.fail(RUN)).isInstanceOf(SettlementTransitionException.class)
            .hasMessageContaining("status=" + status.name()).hasMessageContaining("action=fail");
    }

    @Test
    @DisplayName("리스는 양수여야 한다")
    void leaseMustBePositive() {
        SettlementDay day = collected();

        assertThatThrownBy(() -> day.claim(OTHER_RUN, NOW, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> day.claim(OTHER_RUN, NOW, Duration.ofSeconds(-1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("요약 통화가 다르면 수집 완료를 거절한다 · 상태별 필수 칸이 없으면 만들 수 없다")
    void invariants() {
        SettlementDay day = collecting();

        assertThatThrownBy(() -> day.collected(RUN, new SettlementCollectionSummary(0, 0, 0, 0, CurrencyCode.USD), NOW))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementDay(1L, SOLD_DATE, SettlementDayStatus.COLLECTING, 0, 0, 0, 0, CurrencyCode.KRW, 0, null, null, null, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementDay(1L, SOLD_DATE, SettlementDayStatus.FAILED, 0, 0, 0, 0, CurrencyCode.KRW, 0, null, null, RUN, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementDay(1L, SOLD_DATE, SettlementDayStatus.FAILED, 0, 0, 0, 0, CurrencyCode.KRW, 0, null, null, null, NOW, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementDay(1L, SOLD_DATE, SettlementDayStatus.COLLECTED, 0, 0, 0, 0, CurrencyCode.KRW, 0, null, null, RUN, NOW, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementDay(1L, SOLD_DATE, SettlementDayStatus.RECONCILED, 0, 0, 0, 0, CurrencyCode.KRW, 0, NOW, null, RUN, NOW, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementDay(1L, SOLD_DATE, SettlementDayStatus.FAILED, -1, 0, 0, 0, CurrencyCode.KRW, 0, null, null, RUN, NOW, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> collected().reconcile(RUN, -1, NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    private static SettlementDay collecting() {
        return SettlementDay.claimed(1L, SOLD_DATE, CurrencyCode.KRW, RUN, NOW);
    }

    private static SettlementDay collected() {
        return collecting().collected(RUN, SUMMARY, NOW.plusSeconds(10));
    }

    private static SettlementDay in(SettlementDayStatus status) {
        return switch (status) {
            case COLLECTING -> collecting();
            case COLLECTED -> collected();
            case RECONCILED -> collected().reconcile(RUN, 2, NOW.plusSeconds(20));
            case FAILED -> collected().fail(RUN);
        };
    }
}
