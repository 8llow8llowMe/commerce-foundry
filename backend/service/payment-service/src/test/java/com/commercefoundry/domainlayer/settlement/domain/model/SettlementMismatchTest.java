package com.commercefoundry.domainlayer.settlement.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SettlementMismatchTest {

    private static final LocalDate SOLD_DATE = LocalDate.parse("2026-11-20");
    private static final Instant NOW = Instant.parse("2026-11-21T00:00:00Z");
    private static final String KEY = "tgen_settlement_mismatch_0001";

    @Test
    @DisplayName("처음 찾으면 OPEN — 해결 방법 · 시각이 없다")
    void openHasNoResolution() {
        SettlementMismatch mismatch = SettlementMismatch.open(1L, SOLD_DATE, amount(129_000, 100_000), CurrencyCode.KRW, NOW);

        assertThat(mismatch.status()).isEqualTo(SettlementMismatchStatus.OPEN);
        assertThat(mismatch.resolution()).isNull();
        assertThat(mismatch.resolvedAt()).isNull();
        assertThat(mismatch.expectedAmount()).isEqualTo(129_000);
        assertThat(mismatch.actualAmount()).isEqualTo(100_000);
        assertThat(mismatch.detectedAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("OPEN → RESOLVED(AUTO_CLEARED) 는 허용 — 발견 시각 · 금액은 그대로 둔다")
    void openCanAutoClear() {
        SettlementMismatch cleared = SettlementMismatch.open(1L, SOLD_DATE, amount(129_000, 100_000), CurrencyCode.KRW, NOW).autoClear(NOW.plusSeconds(60));

        assertThat(cleared.status()).isEqualTo(SettlementMismatchStatus.RESOLVED);
        assertThat(cleared.resolution()).isEqualTo(SettlementMismatchResolution.AUTO_CLEARED);
        assertThat(cleared.resolvedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(cleared.detectedAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("이미 닫힌 불일치는 자동 해소를 거절한다")
    void resolvedCannotAutoClear() {
        SettlementMismatch cleared = SettlementMismatch.open(1L, SOLD_DATE, amount(1, 2), CurrencyCode.KRW, NOW).autoClear(NOW);

        assertThatThrownBy(() -> cleared.autoClear(NOW)).isInstanceOf(SettlementTransitionException.class).hasMessageContaining("RESOLVED");
    }

    @Test
    @DisplayName("다시 찾으면 금액 · 발견 시각만 바뀌고, RESOLVED 였으면 OPEN 으로 되돌린다 — 처음 발견 매출일 · 아이디 · 버전은 그대로")
    void redetectReopens() {
        SettlementMismatch stored = new SettlementMismatch(7L, SOLD_DATE, KEY, 9L, SettlementMismatchType.AMOUNT, SettlementMismatchStatus.RESOLVED,
            SettlementMismatchResolution.AUTO_CLEARED, 1, 2, CurrencyCode.KRW, NOW, NOW, null, null, 3L);

        SettlementMismatch reopened = stored.redetect(amount(129_000, 90_000), NOW.plusSeconds(3_600));

        assertThat(reopened.status()).isEqualTo(SettlementMismatchStatus.OPEN);
        assertThat(reopened.resolution()).isNull();
        assertThat(reopened.resolvedAt()).isNull();
        assertThat(reopened.expectedAmount()).isEqualTo(129_000);
        assertThat(reopened.actualAmount()).isEqualTo(90_000);
        assertThat(reopened.detectedAt()).isEqualTo(NOW.plusSeconds(3_600));
        assertThat(reopened.soldDate()).isEqualTo(SOLD_DATE);
        assertThat(reopened.id()).isEqualTo(7L);
        assertThat(reopened.version()).isEqualTo(3L);
    }

    @Test
    @DisplayName("다른 결제키 · 종류의 판정으로는 다시 찾을 수 없다")
    void redetectRejectsOtherKeyOrType() {
        SettlementMismatch mismatch = SettlementMismatch.open(1L, SOLD_DATE, amount(1, 2), CurrencyCode.KRW, NOW);

        assertThatThrownBy(() -> mismatch.redetect(new SettlementDetection(KEY, 9L, SettlementMismatchType.CANCEL_TOTAL, 1, 2), NOW))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mismatch.redetect(new SettlementDetection(KEY + "x", 9L, SettlementMismatchType.AMOUNT, 1, 2), NOW))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("결제 기록 누락에만 결제 아이디가 없다 · 상태와 해결 칸이 맞아야 만든다")
    void invariants() {
        assertThatThrownBy(() -> new SettlementDetection(KEY, null, SettlementMismatchType.AMOUNT, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementDetection(KEY, 9L, SettlementMismatchType.MISSING_IN_LEDGER, 0, 0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementMismatch(1L, SOLD_DATE, KEY, 9L, SettlementMismatchType.AMOUNT, SettlementMismatchStatus.OPEN,
            SettlementMismatchResolution.AUTO_CLEARED, 0, 0, CurrencyCode.KRW, NOW, null, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementMismatch(1L, SOLD_DATE, KEY, 9L, SettlementMismatchType.AMOUNT, SettlementMismatchStatus.RESOLVED,
            null, 0, 0, CurrencyCode.KRW, NOW, NOW, null, null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("직접 해소(MANUAL)에만 해소한 관리자 · 사유가 있고 둘 다 있어야 한다 — AUTO_CLEARED · OPEN 은 둘 다 없다. 사유는 비어 있지 않고 500자 이하")
    void manualFieldInvariants() {
        assertThatCode(() -> manual(9_001L, "확인함")).doesNotThrowAnyException();
        assertThatCode(() -> manual(9_001L, "가".repeat(500))).doesNotThrowAnyException();
        assertThatThrownBy(() -> manual(null, "확인함")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> manual(9_001L, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> manual(9_001L, "   ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> manual(9_001L, "가".repeat(501))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementMismatch(1L, SOLD_DATE, KEY, 9L, SettlementMismatchType.AMOUNT, SettlementMismatchStatus.RESOLVED,
            SettlementMismatchResolution.AUTO_CLEARED, 0, 0, CurrencyCode.KRW, NOW, NOW, 9_001L, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementMismatch(1L, SOLD_DATE, KEY, 9L, SettlementMismatchType.AMOUNT, SettlementMismatchStatus.RESOLVED,
            SettlementMismatchResolution.AUTO_CLEARED, 0, 0, CurrencyCode.KRW, NOW, NOW, null, "메모", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementMismatch(1L, SOLD_DATE, KEY, 9L, SettlementMismatchType.AMOUNT, SettlementMismatchStatus.OPEN,
            null, 0, 0, CurrencyCode.KRW, NOW, null, 9_001L, "메모", null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("OPEN → RESOLVED(MANUAL) 는 허용 — 관리자 · 사유 · 닫은 시각을 남기고 금액 · 발견 시각 · 버전은 그대로 둔다. 사유는 앞뒤 공백을 뺀다")
    void openCanResolveManually() {
        SettlementMismatch stored = new SettlementMismatch(7L, SOLD_DATE, KEY, 9L, SettlementMismatchType.AMOUNT, SettlementMismatchStatus.OPEN, null, 129_000,
            100_000, CurrencyCode.KRW, NOW, null, null, null, 4L);

        SettlementMismatch resolved = stored.resolveManually(9_001L, "  PG 정산서 확인  ", NOW.plusSeconds(60));

        assertThat(resolved.status()).isEqualTo(SettlementMismatchStatus.RESOLVED);
        assertThat(resolved.resolution()).isEqualTo(SettlementMismatchResolution.MANUAL);
        assertThat(resolved.resolvedBy()).isEqualTo(9_001L);
        assertThat(resolved.resolutionNote()).isEqualTo("PG 정산서 확인");
        assertThat(resolved.resolvedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(resolved.expectedAmount()).isEqualTo(129_000);
        assertThat(resolved.actualAmount()).isEqualTo(100_000);
        assertThat(resolved.detectedAt()).isEqualTo(NOW);
        assertThat(resolved.version()).isEqualTo(4L);
    }

    @Test
    @DisplayName("이미 닫힌 불일치(자동 · 직접)는 직접 해소를 거절한다")
    void resolvedCannotResolveManually() {
        SettlementMismatch auto = SettlementMismatch.open(1L, SOLD_DATE, amount(1, 2), CurrencyCode.KRW, NOW).autoClear(NOW);
        SettlementMismatch manual = SettlementMismatch.open(2L, SOLD_DATE, amount(1, 2), CurrencyCode.KRW, NOW).resolveManually(9_001L, "확인함", NOW);

        assertThatThrownBy(() -> auto.resolveManually(9_001L, "확인함", NOW)).isInstanceOf(SettlementTransitionException.class).hasMessageContaining("RESOLVED");
        assertThatThrownBy(() -> manual.resolveManually(9_002L, "다시 확인함", NOW)).isInstanceOf(SettlementTransitionException.class);
        assertThatThrownBy(() -> manual.autoClear(NOW)).isInstanceOf(SettlementTransitionException.class);
    }

    @Test
    @DisplayName("직접 해소 사유가 비었거나 500자를 넘으면 전이도 거절한다 (요청 검증이 먼저 막지만 도메인도 지킨다)")
    void resolveManuallyRejectsBadNote() {
        SettlementMismatch open = SettlementMismatch.open(1L, SOLD_DATE, amount(1, 2), CurrencyCode.KRW, NOW);

        assertThatThrownBy(() -> open.resolveManually(9_001L, "   ", NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> open.resolveManually(9_001L, "가".repeat(501), NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThat(open.resolveManually(9_001L, "가".repeat(500), NOW).resolutionNote()).hasSize(500);
    }

    @Test
    @DisplayName("직접 해소한 불일치를 같은 기대 · 실제 금액으로 다시 찾으면 자기 자신 그대로 — 발견 시각 · 상태 · 사유가 바뀌지 않는다")
    void redetectWithSameAmountsKeepsManualResolution() {
        SettlementMismatch resolved = SettlementMismatch.open(7L, SOLD_DATE, amount(129_000, 100_000), CurrencyCode.KRW, NOW)
            .resolveManually(9_001L, "확인함", NOW.plusSeconds(60));
        SettlementDetection same = amount(129_000, 100_000);

        assertThat(resolved.keepsManualResolution(same)).isTrue();
        assertThat(resolved.redetect(same, NOW.plusSeconds(3_600))).isSameAs(resolved);
    }

    @Test
    @DisplayName("직접 해소한 불일치의 기대 · 실제 금액이 하나라도 바뀌면 다시 연다 — 관리자 · 사유는 비우고 아이디 · 버전 · 처음 매출일은 그대로, 발견 시각은 새로 정한다")
    void redetectWithChangedAmountsReopensManualResolution() {
        SettlementMismatch resolved = new SettlementMismatch(7L, SOLD_DATE, KEY, 9L, SettlementMismatchType.AMOUNT, SettlementMismatchStatus.OPEN, null, 129_000,
            100_000, CurrencyCode.KRW, NOW, null, null, null, 3L).resolveManually(9_001L, "확인함", NOW.plusSeconds(60));

        for (SettlementDetection changed : new SettlementDetection[] {amount(129_000, 90_000), amount(130_000, 100_000)}) {
            assertThat(resolved.keepsManualResolution(changed)).isFalse();
            SettlementMismatch reopened = resolved.redetect(changed, NOW.plusSeconds(3_600));

            assertThat(reopened.status()).isEqualTo(SettlementMismatchStatus.OPEN);
            assertThat(reopened.resolution()).isNull();
            assertThat(reopened.resolvedAt()).isNull();
            assertThat(reopened.resolvedBy()).isNull();
            assertThat(reopened.resolutionNote()).isNull();
            assertThat(reopened.expectedAmount()).isEqualTo(changed.expectedAmount());
            assertThat(reopened.actualAmount()).isEqualTo(changed.actualAmount());
            assertThat(reopened.detectedAt()).isEqualTo(NOW.plusSeconds(3_600));
            assertThat(reopened.id()).isEqualTo(7L);
            assertThat(reopened.soldDate()).isEqualTo(SOLD_DATE);
            assertThat(reopened.version()).isEqualTo(3L);
        }
    }

    @Test
    @DisplayName("자동 해소(AUTO_CLEARED)한 불일치는 같은 금액이어도 다시 연다 — 직접 해소만 유지 대상이다")
    void autoClearedAlwaysReopens() {
        SettlementMismatch cleared = SettlementMismatch.open(7L, SOLD_DATE, amount(129_000, 100_000), CurrencyCode.KRW, NOW).autoClear(NOW.plusSeconds(60));
        SettlementDetection same = amount(129_000, 100_000);

        assertThat(cleared.keepsManualResolution(same)).isFalse();
        SettlementMismatch reopened = cleared.redetect(same, NOW.plusSeconds(3_600));

        assertThat(reopened.status()).isEqualTo(SettlementMismatchStatus.OPEN);
        assertThat(reopened.detectedAt()).isEqualTo(NOW.plusSeconds(3_600));
    }

    @Test
    @DisplayName("다른 결제키 · 종류의 판정은 유지 대상이 아니고(false), 다시 찾기는 거절한다 — 직접 해소 행도 마찬가지")
    void keepsManualResolutionIgnoresOtherKeyOrType() {
        SettlementMismatch resolved = SettlementMismatch.open(7L, SOLD_DATE, amount(1, 2), CurrencyCode.KRW, NOW).resolveManually(9_001L, "확인함", NOW);

        assertThat(resolved.keepsManualResolution(new SettlementDetection(KEY, 9L, SettlementMismatchType.CANCEL_TOTAL, 1, 2))).isFalse();
        assertThat(resolved.keepsManualResolution(new SettlementDetection(KEY + "x", 9L, SettlementMismatchType.AMOUNT, 1, 2))).isFalse();
        assertThatThrownBy(() -> resolved.redetect(new SettlementDetection(KEY, 9L, SettlementMismatchType.CANCEL_TOTAL, 1, 2), NOW))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("해소 이력은 직접 해소한 불일치에서만 만들고 같은 값을 옮긴다 — toString 에 사유 원문이 없다")
    void resolutionRecordFollowsManualResolution() {
        SettlementMismatch resolved = SettlementMismatch.open(7L, SOLD_DATE, amount(129_000, 100_000), CurrencyCode.KRW, NOW)
            .resolveManually(9_001L, "SECRET_NOTE 확인함", NOW.plusSeconds(60));

        SettlementMismatchResolutionRecord record = SettlementMismatchResolutionRecord.of(55L, resolved);

        assertThat(record.id()).isEqualTo(55L);
        assertThat(record.mismatchId()).isEqualTo(7L);
        assertThat(record.resolvedBy()).isEqualTo(9_001L);
        assertThat(record.note()).isEqualTo("SECRET_NOTE 확인함");
        assertThat(record.expectedAmount()).isEqualTo(129_000);
        assertThat(record.actualAmount()).isEqualTo(100_000);
        assertThat(record.currency()).isEqualTo(CurrencyCode.KRW);
        assertThat(record.resolvedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(record.toString()).doesNotContain("SECRET_NOTE");
        assertThat(resolved.toString()).doesNotContain("SECRET_NOTE").contains("resolvedBy=9001");
        assertThatThrownBy(() -> SettlementMismatchResolutionRecord.of(56L, SettlementMismatch.open(8L, SOLD_DATE, amount(1, 2), CurrencyCode.KRW, NOW)
            .autoClear(NOW))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementMismatchResolutionRecord(57L, 7L, 9_001L, " ", 1, 2, CurrencyCode.KRW, NOW)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("toString 은 결제키를 가린다")
    void toStringMasksPaymentKey() {
        SettlementMismatch mismatch = SettlementMismatch.open(1L, SOLD_DATE, amount(1, 2), CurrencyCode.KRW, NOW);

        assertThat(mismatch.toString()).doesNotContain(KEY).contains("tgen_set***");
    }

    /** 직접 해소(MANUAL) 행을 생성자로 직접 만든다 — 불변식 시험용. */
    private static SettlementMismatch manual(Long resolvedBy, String note) {
        return new SettlementMismatch(1L, SOLD_DATE, KEY, 9L, SettlementMismatchType.AMOUNT, SettlementMismatchStatus.RESOLVED,
            SettlementMismatchResolution.MANUAL, 0, 0, CurrencyCode.KRW, NOW, NOW, resolvedBy, note, null);
    }

    private static SettlementDetection amount(long expected, long actual) {
        return new SettlementDetection(KEY, 9L, SettlementMismatchType.AMOUNT, expected, actual);
    }
}
