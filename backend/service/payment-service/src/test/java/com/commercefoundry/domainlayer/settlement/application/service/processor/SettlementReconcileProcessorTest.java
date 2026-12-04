package com.commercefoundry.domainlayer.settlement.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.payment.domain.model.Payment;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentAbortReason;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApproval;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancelLedger;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentGateway;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentLedgerEntry;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentStatus;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownReason;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.info.SettlementReconcileInfo;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementDayRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementItemRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementMismatchRepositoryPort;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementCollectionSummary;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolution;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentMethod;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 대사 Processor — 저장 포트는 메모리 가짜다. 결제키 · 거래키는 형식만 흉내 낸 합성 값이다. */
class SettlementReconcileProcessorTest {

    static final LocalDate SOLD_DATE = LocalDate.parse("2026-11-20");
    /** 2026-11-20 10:00 KST. */
    static final Instant APPROVED_AT = Instant.parse("2026-11-20T01:00:00Z");
    static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");
    static final LocalDate TODAY = SOLD_DATE.plusDays(5);
    static final String APPROVAL_KEY = "3f2b8c1e-6a4d-4e2f-9b1a-7c5d2e8f0a11";

    FakeDays days;
    FakeItems items;
    FakeMismatches mismatches;
    SettlementReconcileProcessor processor;
    long runId;

    @BeforeEach
    void setUp() {
        days = new FakeDays();
        items = new FakeItems();
        mismatches = new FakeMismatches();
        processor = new SettlementReconcileProcessor(days, items, mismatches, new SnowflakeIdGenerator(1, 1));
        runId = 100L;
    }

    @Test
    @DisplayName("결제키마다 판정해 불일치를 열고 매출일을 RECONCILED 로 둔다 — 응답 수치는 이번 대사 결과다")
    void opensMismatchesAndReconcilesDay() {
        collect(approval("tgen_ok_0001", "tx-1", 129_000), approval("tgen_amount_0002", "tx-2", 100_000), approval("tgen_orphan_0003", "tx-3", 5_000));

        SettlementReconcileInfo info = run(List.of(krw(9_000_000_001L, "tgen_ok_0001", 129_000, 0), krw(9_000_000_002L, "tgen_amount_0002", 129_000, 0)), TODAY);

        assertThat(info.status()).isEqualTo(SettlementDayStatus.RECONCILED);
        assertThat(info.itemCount()).isEqualTo(3);
        assertThat(info.pgAmountTotal()).isEqualTo(234_000);
        assertThat(info.mismatchCount()).isEqualTo(2);
        assertThat(info.newMismatchCount()).isEqualTo(2);
        assertThat(info.autoClearedCount()).isZero();
        assertThat(info.staleDeletedCount()).isZero();
        assertThat(mismatches.open()).extracting(SettlementMismatch::type)
            .containsExactlyInAnyOrder(SettlementMismatchType.AMOUNT, SettlementMismatchType.MISSING_IN_LEDGER);
        assertThat(days.rows.get(SOLD_DATE).status()).isEqualTo(SettlementDayStatus.RECONCILED);
        assertThat(days.rows.get(SOLD_DATE).mismatchCount()).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource(PaymentStatus.class)
    @DisplayName("STATUS — PG 승인 거래가 있으면 실제 결제 상태가 결제됨 계열(DONE · LATE_APPROVED · PARTIAL_CANCELED · CANCELED)일 때만 일치다")
    void statusJudgementByActualPaymentStatus(PaymentStatus status) {
        collect(approval("tgen_status_0001", "tx-1", 129_000));

        run(List.of(withStatus(9_000_000_001L, "tgen_status_0001", status)), TODAY);

        if (status.hasApproval()) {
            assertThat(mismatches.open()).as(status.name()).isEmpty();
        } else {
            assertThat(mismatches.open()).as(status.name()).extracting(SettlementMismatch::type).containsExactly(SettlementMismatchType.STATUS);
        }
    }

    @Test
    @DisplayName("USD 결제 · 거래는 대사 대상에서 뺀다 (#738)")
    void excludesUsd() {
        PgSettlementItem usdItem = new PgSettlementItem("tx-usd", "tgen_usd_0001", null, SOLD_DATE, null, SettlementPaymentMethod.CARD, 8_950, 0, 0,
            CurrencyCode.USD, false, APPROVED_AT);
        collect(usdItem, approval("tgen_mixed_0002", "tx-2", 100_000));

        SettlementReconcileInfo info = run(List.of(usd(9_000_000_009L, "tgen_usd_0001", 8_950), usd(9_000_000_010L, "tgen_mixed_0002", 100_000)), TODAY);

        assertThat(mismatches.rows).isEmpty();
        assertThat(info.mismatchCount()).isZero();
        assertThat(info.itemCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 매출일을 다시 돌려도 결과가 같다 — 행이 늘지 않고 새로 연 수는 0")
    void rerunIsIdempotent() {
        collect(approval("tgen_amount_0002", "tx-2", 100_000));
        List<PaymentLedgerEntry> ledger = List.of(krw(9_000_000_002L, "tgen_amount_0002", 129_000, 0));
        run(ledger, TODAY);
        Set<Long> firstIds = Set.copyOf(mismatches.rows.keySet());

        collect(approval("tgen_amount_0002", "tx-2", 100_000));
        SettlementReconcileInfo second = run(ledger, TODAY);

        assertThat(mismatches.rows.keySet()).isEqualTo(firstIds);
        assertThat(second.mismatchCount()).isEqualTo(1);
        assertThat(second.newMismatchCount()).isZero();
        assertThat(second.autoClearedCount()).isZero();
    }

    @Test
    @DisplayName("더는 어긋나지 않으면 AUTO_CLEARED 로 닫고, 다시 어긋나면 같은 행을 OPEN 으로 되돌린다")
    void autoClearsAndReopens() {
        List<PaymentLedgerEntry> ledger = List.of(krw(9_000_000_002L, "tgen_amount_0002", 129_000, 0));
        collect(approval("tgen_amount_0002", "tx-2", 100_000));
        run(ledger, TODAY);
        long id = mismatches.rows.keySet().iterator().next();

        collect(approval("tgen_amount_0002", "tx-2", 129_000));
        SettlementReconcileInfo cleared = run(ledger, TODAY);

        SettlementMismatch closed = mismatches.rows.get(id);
        assertThat(cleared.autoClearedCount()).isEqualTo(1);
        assertThat(cleared.mismatchCount()).isZero();
        assertThat(closed.status()).isEqualTo(SettlementMismatchStatus.RESOLVED);
        assertThat(closed.resolution()).isEqualTo(SettlementMismatchResolution.AUTO_CLEARED);

        collect(approval("tgen_amount_0002", "tx-2", 90_000));
        SettlementReconcileInfo reopened = run(ledger, TODAY);

        assertThat(mismatches.rows).hasSize(1);
        assertThat(mismatches.rows.get(id).status()).isEqualTo(SettlementMismatchStatus.OPEN);
        assertThat(mismatches.rows.get(id).actualAmount()).isEqualTo(90_000);
        assertThat(reopened.newMismatchCount()).isEqualTo(1);
        assertThat(reopened.mismatchCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("자동 해소했던 불일치가 같은 금액으로 다시 어긋나도 다시 연다 — 같은 금액 유지는 직접 해소(MANUAL)만의 규칙이다 (#219 PR3b 회귀)")
    void autoClearedReopensEvenWithSameAmounts() {
        List<PaymentLedgerEntry> ledger = List.of(krw(9_000_000_002L, "tgen_amount_0002", 129_000, 0));
        collect(approval("tgen_amount_0002", "tx-2", 100_000));
        run(ledger, TODAY);
        long id = mismatches.rows.keySet().iterator().next();
        collect(approval("tgen_amount_0002", "tx-2", 129_000));
        run(ledger, TODAY);
        assertThat(mismatches.rows.get(id).resolution()).isEqualTo(SettlementMismatchResolution.AUTO_CLEARED);

        collect(approval("tgen_amount_0002", "tx-2", 100_000));
        SettlementReconcileInfo reopened = run(ledger, TODAY);

        assertThat(mismatches.rows.get(id).status()).isEqualTo(SettlementMismatchStatus.OPEN);
        assertThat(reopened.newMismatchCount()).isEqualTo(1);
        assertThat(reopened.mismatchCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("운영자가 직접 닫은 불일치는 기대 · 실제 금액이 해소 때와 같으면 그대로 둔다 — 저장 · 새 불일치로 세지 않고 미해결 수에도 넣지 않는다 (#219 PR3b)")
    void manualResolutionIsKeptWhenAmountsUnchanged() {
        List<PaymentLedgerEntry> ledger = List.of(krw(9_000_000_002L, "tgen_amount_0002", 129_000, 0));
        collect(approval("tgen_amount_0002", "tx-2", 100_000));
        run(ledger, TODAY);
        long id = mismatches.rows.keySet().iterator().next();
        SettlementMismatch resolved = mismatches.rows.get(id).resolveManually(9_001L, "PG 정산서 확인", NOW);
        mismatches.rows.put(id, resolved);

        collect(approval("tgen_amount_0002", "tx-2", 100_000));
        SettlementReconcileInfo kept = run(ledger, TODAY);

        assertThat(mismatches.rows.get(id)).as("저장하지 않았다 — 같은 객체가 그대로 있다").isSameAs(resolved);
        assertThat(mismatches.saveAllCalls).as("바뀐 것이 없어 저장 호출도 없다").isEqualTo(1);
        assertThat(kept.newMismatchCount()).isZero();
        assertThat(kept.mismatchCount()).isZero();
        assertThat(kept.autoClearedCount()).isZero();
        assertThat(days.rows.get(SOLD_DATE).mismatchCount()).isZero();
        assertThat(days.rows.get(SOLD_DATE).status()).isEqualTo(SettlementDayStatus.RECONCILED);
    }

    @Test
    @DisplayName("운영자가 직접 닫은 불일치는 PG 가 이제 맞아도(자동 해소 판정) 그대로 닫혀 있다 — 해소 방법이 AUTO_CLEARED 로 바뀌지 않는다")
    void manualResolutionStaysWhenPgNowMatches() {
        List<PaymentLedgerEntry> ledger = List.of(krw(9_000_000_002L, "tgen_amount_0002", 129_000, 0));
        collect(approval("tgen_amount_0002", "tx-2", 100_000));
        run(ledger, TODAY);
        long id = mismatches.rows.keySet().iterator().next();
        SettlementMismatch resolved = mismatches.rows.get(id).resolveManually(9_001L, "PG 정산서 확인", NOW);
        mismatches.rows.put(id, resolved);

        collect(approval("tgen_amount_0002", "tx-2", 129_000));
        SettlementReconcileInfo info = run(ledger, TODAY);

        assertThat(mismatches.rows.get(id)).isSameAs(resolved);
        assertThat(info.autoClearedCount()).isZero();
        assertThat(info.mismatchCount()).isZero();
    }

    @Test
    @DisplayName("운영자가 직접 닫은 불일치의 금액이 바뀌면 다시 열고 새 불일치로 센다 — 알림 대상이며 해소한 관리자 · 사유는 비운다 (#219 PR3b)")
    void manualResolutionReopensWhenAmountsChange() {
        List<PaymentLedgerEntry> ledger = List.of(krw(9_000_000_002L, "tgen_amount_0002", 129_000, 0));
        collect(approval("tgen_amount_0002", "tx-2", 100_000));
        run(ledger, TODAY);
        long id = mismatches.rows.keySet().iterator().next();
        mismatches.rows.put(id, mismatches.rows.get(id).resolveManually(9_001L, "PG 정산서 확인", NOW));

        collect(approval("tgen_amount_0002", "tx-2", 90_000));
        SettlementReconcileInfo reopened = run(ledger, TODAY);

        SettlementMismatch row = mismatches.rows.get(id);
        assertThat(mismatches.rows).hasSize(1);
        assertThat(row.status()).isEqualTo(SettlementMismatchStatus.OPEN);
        assertThat(row.resolution()).isNull();
        assertThat(row.resolvedBy()).isNull();
        assertThat(row.resolutionNote()).isNull();
        assertThat(row.actualAmount()).isEqualTo(90_000);
        assertThat(reopened.newMismatchCount()).isEqualTo(1);
        assertThat(reopened.mismatchCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("부분 취소가 다른 날 수집돼도 결제키 누계로 맞으면 불일치가 없다")
    void partialCancelOnOtherDayMatches() {
        items.upsertAll(List.of(cancel("tgen_partial_0004", "tx-c1", 29_000, SOLD_DATE.plusDays(1))), NOW);
        collect(approval("tgen_partial_0004", "tx-a1", 129_000));

        SettlementReconcileInfo info = run(List.of(krw(9_000_000_004L, "tgen_partial_0004", 129_000, 29_000)), TODAY);

        assertThat(mismatches.rows).isEmpty();
        assertThat(info.mismatchCount()).isZero();
    }

    @Test
    @DisplayName("PG 누락 — 매출일 + 2일엔 유예로 세기만 하고, + 3일엔 기록한다")
    void missingInPgGrace() {
        collect();
        List<PaymentLedgerEntry> ledger = List.of(krw(9_000_000_005L, "tgen_missing_0005", 129_000, 0));

        SettlementReconcileInfo deferred = run(ledger, SOLD_DATE.plusDays(2));
        assertThat(deferred.graceDeferredCount()).isEqualTo(1);
        assertThat(mismatches.rows).isEmpty();

        collect();
        SettlementReconcileInfo recorded = run(ledger, SOLD_DATE.plusDays(3));
        assertThat(recorded.graceDeferredCount()).isZero();
        assertThat(mismatches.open()).extracting(SettlementMismatch::type).containsExactly(SettlementMismatchType.MISSING_IN_PG);
    }

    @Test
    @DisplayName("PG 누락으로 기록했던 불일치는 PG 가 거래를 보여 주면 AUTO_CLEARED 로 닫힌다")
    void missingInPgAutoClearsWhenPgShowsTheTransaction() {
        collect();
        List<PaymentLedgerEntry> ledger = List.of(krw(9_000_000_005L, "tgen_missing_0005", 129_000, 0));
        run(ledger, SOLD_DATE.plusDays(3));
        assertThat(mismatches.open()).extracting(SettlementMismatch::type).containsExactly(SettlementMismatchType.MISSING_IN_PG);

        collect(approval("tgen_missing_0005", "tx-late", 129_000));
        SettlementReconcileInfo info = run(ledger, SOLD_DATE.plusDays(4));

        assertThat(info.autoClearedCount()).isEqualTo(1);
        assertThat(info.mismatchCount()).isZero();
        assertThat(mismatches.rows.values()).extracting(SettlementMismatch::resolution).containsExactly(SettlementMismatchResolution.AUTO_CLEARED);
    }

    @Test
    @DisplayName("PG 누락의 기대 금액은 원장 순액이고, 순액 0(전액 취소)이면 기록하지 않고 netZeroSkippedCount 로 센다")
    void missingInPgUsesLedgerNetAndSkipsNetZero() {
        collect();
        List<PaymentLedgerEntry> ledger = List.of(krw(9_000_000_005L, "tgen_partial_0005", 129_000, 29_000),
            krw(9_000_000_006L, "tgen_zero_0006", 129_000, 129_000));

        SettlementReconcileInfo info = run(ledger, SOLD_DATE.plusDays(3));

        assertThat(info.netZeroSkippedCount()).isEqualTo(1);
        assertThat(mismatches.open()).singleElement().satisfies(mismatch -> {
            assertThat(mismatch.type()).isEqualTo(SettlementMismatchType.MISSING_IN_PG);
            assertThat(mismatch.expectedAmount()).isEqualTo(100_000);
            assertThat(mismatch.actualAmount()).isZero();
        });
    }

    @Test
    @DisplayName("승인 거래 없이 취소 거래만 수집된 결제 — PG 취소합이 앞서면 CANCEL_TOTAL 을 기록하고, 아니면 approvalUncollectedCount 로 센다")
    void cancelOnlyPayments() {
        items.upsertAll(List.of(cancel("tgen_ahead_0007", "tx-c7", 29_000, SOLD_DATE), cancel("tgen_equal_0008", "tx-c8", 29_000, SOLD_DATE)), NOW);
        collect();
        List<PaymentLedgerEntry> ledger = List.of(oldApproval(krw(9_000_000_007L, "tgen_ahead_0007", 129_000, 0)),
            oldApproval(krw(9_000_000_008L, "tgen_equal_0008", 129_000, 29_000)));

        SettlementReconcileInfo info = run(ledger, TODAY);

        assertThat(info.approvalUncollectedCount()).isEqualTo(1);
        assertThat(mismatches.open()).singleElement().satisfies(mismatch -> {
            assertThat(mismatch.paymentKey()).isEqualTo("tgen_ahead_0007");
            assertThat(mismatch.type()).isEqualTo(SettlementMismatchType.CANCEL_TOTAL);
            assertThat(mismatch.expectedAmount()).isZero();
            assertThat(mismatch.actualAmount()).isEqualTo(29_000);
        });
    }

    @Test
    @DisplayName("원장이 앞선 취소 — 마지막 PG 취소 기록일 + 2일엔 유예로 세고, + 3일엔 기록한다")
    void ledgerAheadCancelGrace() {
        collect(approval("tgen_ledger_0009", "tx-a9", 129_000));
        Instant canceledAt = Instant.parse("2026-11-22T01:00:00Z");
        List<PaymentLedgerEntry> ledger = List.of(krw(9_000_000_009L, "tgen_ledger_0009", 129_000, 29_000, canceledAt));

        SettlementReconcileInfo deferred = run(ledger, LocalDate.parse("2026-11-24"));
        assertThat(deferred.graceDeferredCount()).isEqualTo(1);
        assertThat(mismatches.rows).isEmpty();

        collect(approval("tgen_ledger_0009", "tx-a9", 129_000));
        SettlementReconcileInfo recorded = run(ledger, LocalDate.parse("2026-11-25"));
        assertThat(recorded.graceDeferredCount()).isZero();
        assertThat(mismatches.open()).singleElement().satisfies(mismatch -> {
            assertThat(mismatch.type()).isEqualTo(SettlementMismatchType.CANCEL_TOTAL);
            assertThat(mismatch.expectedAmount()).isEqualTo(29_000);
            assertThat(mismatch.actualAmount()).isZero();
        });
    }

    @Test
    @DisplayName("prepare — 매출일이 없거나 COLLECTED 가 아니면 409 SETTLEMENT_002")
    void prepareRequiresCollectedDay() {
        assertThatThrownBy(() -> processor.prepare(SOLD_DATE, runId)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));

        days.save(SettlementDay.claimed(1L, SOLD_DATE, CurrencyCode.KRW, runId, NOW));
        assertThatThrownBy(() -> processor.prepare(SOLD_DATE, runId)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));

        days.save(days.rows.get(SOLD_DATE).fail(runId));
        assertThatThrownBy(() -> processor.prepare(SOLD_DATE, runId)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
    }

    @Test
    @DisplayName("prepare — 다른 실행이 매출일을 넘겨받았으면(실행 아이디 불일치) 409 SETTLEMENT_002 — 이 실행의 수집 결과가 아니다")
    void prepareRejectsOtherRun() {
        collect(approval("tgen_ok_0001", "tx-1", 129_000));

        assertThatThrownBy(() -> processor.prepare(SOLD_DATE, runId + 1)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
    }

    @Test
    @DisplayName("대상은 매출일 거래의 결제키 ∪ 원장 승인 범위다 — 범위는 KST 하루")
    void prepareReturnsKstRange() {
        collect(approval("tgen_ok_0001", "tx-1", 129_000));

        var target = processor.prepare(SOLD_DATE, runId);

        assertThat(target.paymentKeys()).containsExactly("tgen_ok_0001");
        assertThat(target.approvedFrom()).isEqualTo(Instant.parse("2026-11-19T15:00:00Z"));
        assertThat(target.approvedTo()).isEqualTo(Instant.parse("2026-11-20T15:00:00Z"));
    }

    private SettlementReconcileInfo run(List<PaymentLedgerEntry> ledger, LocalDate today) {
        return processor.reconcile(processor.prepare(SOLD_DATE, runId), ledger, today, NOW);
    }

    /** 새 실행이 매출일을 잡고 이 거래들을 수집했다 — 이전 실행의 요약 칸은 이 수집 값으로 바뀐다. */
    private void collect(PgSettlementItem... collected) {
        runId++;
        items.upsertAll(List.of(collected), NOW);
        SettlementCollectionSummary summary = SettlementCollectionSummary.of(List.of(collected), CurrencyCode.KRW);
        SettlementDay claimed = days.rows.containsKey(SOLD_DATE)
            ? days.rows.get(SOLD_DATE).claim(runId, NOW, SettlementDay.DEFAULT_CLAIM_LEASE)
            : SettlementDay.claimed(1L, SOLD_DATE, CurrencyCode.KRW, runId, NOW);
        days.save(claimed.collected(runId, summary, NOW));
    }

    static PgSettlementItem approval(String paymentKey, String transactionKey, long amount) {
        return new PgSettlementItem(transactionKey, paymentKey, null, SOLD_DATE, null, SettlementPaymentMethod.CARD, amount, 0, 0, CurrencyCode.KRW, false,
            APPROVED_AT);
    }

    static PgSettlementItem cancel(String paymentKey, String transactionKey, long amount, LocalDate soldDate) {
        return new PgSettlementItem(transactionKey, paymentKey, null, soldDate, null, SettlementPaymentMethod.CARD, -amount, 0, 0, CurrencyCode.KRW, true,
            APPROVED_AT);
    }

    static PaymentLedgerEntry krw(long id, String paymentKey, long amount, long pgCanceled) {
        return krw(id, paymentKey, amount, pgCanceled, null);
    }

    static PaymentLedgerEntry krw(long id, String paymentKey, long amount, long pgCanceled, Instant lastPgCancelAt) {
        Money paid = Money.of(amount, CurrencyCode.KRW);
        Payment done = Payment.ready(id, id + 1, 7_000_000_001L, paid, "생활한복 저고리")
            .startApproval(paymentKey, APPROVAL_KEY, APPROVED_AT.minusSeconds(3))
            .approve(new PaymentApproval(paymentKey, PaymentMethod.CARD, null, APPROVED_AT, "DONE", paid, null));
        Payment payment = pgCanceled == 0 ? done : done.recordCancellation(Money.of(pgCanceled, CurrencyCode.KRW));
        Money canceled = Money.of(pgCanceled, CurrencyCode.KRW);
        return new PaymentLedgerEntry(payment, new PaymentCancelLedger(canceled, canceled), lastPgCancelAt);
    }

    /** 승인 시각이 이 매출일이 아닌 결제(PG 승인 거래는 이 매출일이 아니라 다른 날 수집된다). */
    static PaymentLedgerEntry oldApproval(PaymentLedgerEntry entry) {
        Payment payment = entry.payment();
        Payment old = new Payment(payment.id(), payment.orderId(), payment.memberId(), payment.pgOrderId(), payment.gateway(), payment.amount(),
            payment.orderName(), payment.status(), payment.paymentKey(), payment.method(), payment.easyPayProvider(), payment.pgStatus(),
            payment.approvalStartedAt(), Instant.parse("2026-10-01T01:00:00Z"), null, null, null, false, null, null, APPROVAL_KEY, payment.partialCancelable(), 1L);
        return new PaymentLedgerEntry(old, entry.cancelLedger(), entry.lastPgCancelAt());
    }

    /** 실제 {@link PaymentStatus} 별 결제 기록 — 상태마다 있어야 하는 칸(결제수단 · 승인 시각 · 거절 코드 · 미확정 이유 · 중단 사유)을 맞춘다. */
    static PaymentLedgerEntry withStatus(long id, String paymentKey, PaymentStatus status) {
        Money paid = Money.of(129_000, CurrencyCode.KRW);
        boolean approved = status.hasApproval();
        String failureCode = status == PaymentStatus.FAILED || status == PaymentStatus.LATE_APPROVED ? "REJECT_CARD" : null;
        PaymentUnknownReason unknownReason = status == PaymentStatus.UNKNOWN ? PaymentUnknownReason.TIMEOUT : null;
        PaymentAbortReason abortReason = status == PaymentStatus.ABORTED ? PaymentAbortReason.REPREPARED : null;
        Payment payment = new Payment(id, id + 1, 7_000_000_001L, Long.toString(id), PaymentGateway.TOSS, paid, "생활한복 저고리", status, paymentKey,
            approved ? PaymentMethod.CARD : null, null, approved ? "DONE" : null, APPROVED_AT.minusSeconds(3), approved ? APPROVED_AT : null, failureCode, null,
            unknownReason, false, null, abortReason, APPROVAL_KEY, null, 1L);
        Money zero = Money.zero(CurrencyCode.KRW);
        return new PaymentLedgerEntry(payment, new PaymentCancelLedger(zero, zero), null);
    }

    static PaymentLedgerEntry usd(long id, String paymentKey, long amount) {
        Money paid = Money.of(amount, CurrencyCode.USD);
        Payment payment = new Payment(id, id + 1, 7_000_000_001L, Long.toString(id), PaymentGateway.TOSS, paid, "Hanbok jeogori", PaymentStatus.DONE,
            paymentKey, PaymentMethod.CARD, null, "DONE", APPROVED_AT.minusSeconds(3), APPROVED_AT, null, null, null, false, null, null, APPROVAL_KEY, null, 1L);
        Money zero = Money.zero(CurrencyCode.USD);
        return new PaymentLedgerEntry(payment, new PaymentCancelLedger(zero, zero), null);
    }

    static final class FakeDays implements SettlementDayRepositoryPort {

        final Map<LocalDate, SettlementDay> rows = new LinkedHashMap<>();

        @Override
        public Optional<SettlementDay> lockBySoldDateAndCurrency(LocalDate soldDate, CurrencyCode currency) {
            return Optional.ofNullable(rows.get(soldDate)).filter(day -> day.currency() == currency);
        }

        @Override
        public List<SettlementDay> findBySoldDates(Collection<LocalDate> soldDates, CurrencyCode currency) {
            return rows.values().stream().filter(day -> soldDates.contains(day.soldDate()) && day.currency() == currency).toList();
        }

        @Override
        public SettlementDay save(SettlementDay day) {
            SettlementDay saved = new SettlementDay(day.id(), day.soldDate(), day.status(), day.itemCount(), day.pgAmountTotal(), day.feeTotal(),
                day.payOutTotal(), day.currency(), day.mismatchCount(), day.collectedAt(), day.reconciledAt(), day.runId(), day.runStartedAt(),
                day.version() == null ? 0L : day.version() + 1);
            rows.put(day.soldDate(), saved);
            return saved;
        }
    }

    static final class FakeItems implements SettlementItemRepositoryPort {

        final Map<String, PgSettlementItem> rows = new LinkedHashMap<>();

        @Override
        public void upsertAll(Collection<PgSettlementItem> collected, Instant collectedAt) {
            collected.forEach(item -> rows.put(item.transactionKey(), item));
        }

        @Override
        public int replaceSoldDate(LocalDate soldDate, Collection<PgSettlementItem> collected, Instant collectedAt) {
            Set<String> keep = collected.stream().map(PgSettlementItem::transactionKey).collect(Collectors.toSet());
            List<String> stale = rows.values().stream().filter(item -> item.soldDate().equals(soldDate) && !keep.contains(item.transactionKey()))
                .map(PgSettlementItem::transactionKey).toList();
            stale.forEach(rows::remove);
            upsertAll(collected, collectedAt);
            return stale.size();
        }

        @Override
        public Set<String> findPaymentKeysBySoldDate(LocalDate soldDate, CurrencyCode currency) {
            return rows.values().stream().filter(item -> item.soldDate().equals(soldDate) && item.currency() == currency)
                .map(PgSettlementItem::paymentKey).collect(Collectors.toSet());
        }

        @Override
        public List<PgSettlementItem> findByPaymentKeys(Collection<String> paymentKeys) {
            return rows.values().stream().filter(item -> paymentKeys.contains(item.paymentKey())).toList();
        }
    }

    static final class FakeMismatches implements SettlementMismatchRepositoryPort {

        final Map<Long, SettlementMismatch> rows = new LinkedHashMap<>();
        int saveAllCalls;

        List<SettlementMismatch> open() {
            return rows.values().stream().filter(SettlementMismatch::isOpen).toList();
        }

        @Override
        public List<SettlementMismatch> findByPaymentKeys(Collection<String> paymentKeys) {
            return rows.values().stream().filter(mismatch -> paymentKeys.contains(mismatch.paymentKey())).toList();
        }

        @Override
        public List<SettlementMismatch> saveAll(Collection<SettlementMismatch> changed) {
            saveAllCalls++;
            Set<String> uniqueKeys = new HashSet<>();
            List<SettlementMismatch> saved = new ArrayList<>();
            for (SettlementMismatch mismatch : changed) {
                assertThat(uniqueKeys.add(mismatch.paymentKey() + "|" + mismatch.type())).as("한 번의 저장에 같은 (결제키, 종류)가 둘").isTrue();
                SettlementMismatch stored = new SettlementMismatch(mismatch.id(), mismatch.soldDate(), mismatch.paymentKey(), mismatch.paymentId(),
                    mismatch.type(), mismatch.status(), mismatch.resolution(), mismatch.expectedAmount(), mismatch.actualAmount(), mismatch.currency(),
                    mismatch.detectedAt(), mismatch.resolvedAt(), mismatch.resolvedBy(), mismatch.resolutionNote(),
                    mismatch.version() == null ? 0L : mismatch.version() + 1);
                rows.put(stored.id(), stored);
                saved.add(stored);
            }
            return saved;
        }
    }
}
