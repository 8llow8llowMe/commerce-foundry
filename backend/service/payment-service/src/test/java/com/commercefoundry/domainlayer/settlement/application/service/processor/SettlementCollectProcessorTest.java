package com.commercefoundry.domainlayer.settlement.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.settlement.application.exception.SettlementCollectionException;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementCollectionOutcome;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementDayRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementItemRepositoryPort;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentMethod;
import com.commercefoundry.global.properties.PaymentSettlementProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 수집 Processor — 매출일 잡기(claim · 리스) · 실행 아이디가 맞아야 하는 저장 · 실패 기록. 저장 포트는 메모리 가짜다. */
class SettlementCollectProcessorTest {

    static final LocalDate SOLD_DATE = LocalDate.parse("2026-11-20");
    static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");

    FakeDays days;
    FakeItems items;
    SettlementCollectProcessor processor;

    @BeforeEach
    void setUp() {
        days = new FakeDays();
        items = new FakeItems();
        processor = new SettlementCollectProcessor(soldDate -> List.of(), items, days, new SnowflakeIdGenerator(1, 1), new PaymentSettlementProperties(true));
    }

    @Test
    @DisplayName("claim — 행이 없으면 새 실행 아이디로 COLLECTING 행을 만든다 (요약 칸 0)")
    void claimCreatesNewRow() {
        SettlementDay claimed = processor.claim(SOLD_DATE, NOW);

        assertThat(claimed.status()).isEqualTo(SettlementDayStatus.COLLECTING);
        assertThat(claimed.runId()).isNotNull();
        assertThat(claimed.runStartedAt()).isEqualTo(NOW);
        assertThat(claimed.itemCount()).isZero();
        assertThat(claimed.currency()).isEqualTo(CurrencyCode.KRW);
        assertThat(days.rows).containsKey(SOLD_DATE);
    }

    @Test
    @DisplayName("claim — 끝난 행(RECONCILED · FAILED)은 새 실행 아이디로 다시 잡는다. 요약 칸은 이 실행이 수집을 마칠 때까지 그대로다")
    void claimReclaimsFinishedRowKeepingSummary() {
        long firstRun = processor.claim(SOLD_DATE, NOW).runId();
        processor.recordCollection(SOLD_DATE, firstRun, List.of(approval("tx-1", "tgen_claim_0001", 129_000)), NOW);
        days.save(days.rows.get(SOLD_DATE).reconcile(firstRun, 0, NOW));

        SettlementDay second = processor.claim(SOLD_DATE, NOW.plusSeconds(60));

        assertThat(second.status()).isEqualTo(SettlementDayStatus.COLLECTING);
        assertThat(second.runId()).isNotEqualTo(firstRun);
        assertThat(second.itemCount()).isEqualTo(1);
        assertThat(second.pgAmountTotal()).isEqualTo(129_000);
        assertThat(second.runStartedAt()).isEqualTo(NOW.plusSeconds(60));

        processor.recordFailure(SOLD_DATE, second.runId());
        SettlementDay third = processor.claim(SOLD_DATE, NOW.plusSeconds(120));

        assertThat(third.status()).isEqualTo(SettlementDayStatus.COLLECTING);
        assertThat(third.runId()).isNotIn(firstRun, second.runId());
    }

    @Test
    @DisplayName("claim — 리스(15분) 안의 COLLECTING 은 409 SETTLEMENT_002 이고 행은 바뀌지 않는다 — PG 를 부르기 전에 끝난다")
    void claimWithinLeaseConflicts() {
        SettlementDay first = processor.claim(SOLD_DATE, NOW);

        assertThatThrownBy(() -> processor.claim(SOLD_DATE, NOW.plus(Duration.ofMinutes(14)).plusSeconds(59))).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
        assertThat(days.rows.get(SOLD_DATE).runId()).isEqualTo(first.runId());
        assertThat(days.rows.get(SOLD_DATE).runStartedAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("claim — 리스가 끝난 COLLECTING 은 죽은 실행으로 보고 넘겨받는다")
    void claimTakesOverExpiredLease() {
        SettlementDay first = processor.claim(SOLD_DATE, NOW);

        SettlementDay takenOver = processor.claim(SOLD_DATE, NOW.plus(SettlementDay.DEFAULT_CLAIM_LEASE));

        assertThat(takenOver.runId()).isNotEqualTo(first.runId());
        assertThat(takenOver.status()).isEqualTo(SettlementDayStatus.COLLECTING);
        assertThat(takenOver.runStartedAt()).isEqualTo(NOW.plus(SettlementDay.DEFAULT_CLAIM_LEASE));
    }

    @Test
    @DisplayName("recordCollection — 이 실행의 COLLECTING 을 COLLECTED 로 두고 거래를 맞춘다. PG 가 뺀 거래는 지우고 지운 수를 돌려준다")
    void recordCollectionReplacesItems() {
        long run = processor.claim(SOLD_DATE, NOW).runId();
        items.upsertAll(List.of(approval("tx-stale", "tgen_stale_0009", 5_000), approval("tx-1", "tgen_claim_0001", 100_000)), NOW);

        SettlementCollectionOutcome outcome = processor.recordCollection(SOLD_DATE, run,
            List.of(approval("tx-1", "tgen_claim_0001", 129_000), approval("tx-2", "tgen_claim_0002", 71_000)), NOW.plusSeconds(1));

        assertThat(outcome.staleDeletedCount()).isEqualTo(1);
        assertThat(outcome.day().status()).isEqualTo(SettlementDayStatus.COLLECTED);
        assertThat(outcome.day().itemCount()).isEqualTo(2);
        assertThat(outcome.day().pgAmountTotal()).isEqualTo(200_000);
        assertThat(outcome.day().collectedAt()).isEqualTo(NOW.plusSeconds(1));
        assertThat(items.rows.keySet()).containsExactlyInAnyOrder("tx-1", "tx-2");
        assertThat(items.rows.get("tx-1").amount()).isEqualTo(129_000);
    }

    @Test
    @DisplayName("recordCollection — 그 사이 다른 실행이 매출일을 넘겨받았으면(실행 아이디 불일치) 409 이고 거래도 요약도 덮지 않는다")
    void recordCollectionWithLostLeaseConflicts() {
        long slowRun = processor.claim(SOLD_DATE, NOW).runId();
        long newRun = processor.claim(SOLD_DATE, NOW.plus(SettlementDay.DEFAULT_CLAIM_LEASE)).runId();

        assertThatThrownBy(() -> processor.recordCollection(SOLD_DATE, slowRun, List.of(approval("tx-1", "tgen_claim_0001", 129_000)), NOW.plusSeconds(1000)))
            .isInstanceOfSatisfying(SettlementException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
        assertThat(items.rows).isEmpty();
        assertThat(days.rows.get(SOLD_DATE).runId()).isEqualTo(newRun);
        assertThat(days.rows.get(SOLD_DATE).status()).isEqualTo(SettlementDayStatus.COLLECTING);
    }

    @Test
    @DisplayName("recordCollection — 매출일 행이 없으면 409 이다 (잡은 적 없는 실행)")
    void recordCollectionWithoutRowConflicts() {
        assertThatThrownBy(() -> processor.recordCollection(SOLD_DATE, 1L, List.of(), NOW)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
    }

    @Test
    @DisplayName("recordFailure — 이 실행의 COLLECTING · COLLECTED 를 FAILED 로 두고 요약 칸은 그대로 둔다")
    void recordFailureMarksOwnRun() {
        long run = processor.claim(SOLD_DATE, NOW).runId();
        processor.recordCollection(SOLD_DATE, run, List.of(approval("tx-1", "tgen_claim_0001", 129_000)), NOW);

        SettlementDay failed = processor.recordFailure(SOLD_DATE, run);

        assertThat(failed.status()).isEqualTo(SettlementDayStatus.FAILED);
        assertThat(failed.itemCount()).isEqualTo(1);
        assertThat(failed.pgAmountTotal()).isEqualTo(129_000);
    }

    @Test
    @DisplayName("recordFailure — 다른 실행이 넘겨받았거나 이미 대사까지 끝난 행은 FAILED 로 되돌리지 못한다 (409)")
    void recordFailureCannotOverrideOthers() {
        long slowRun = processor.claim(SOLD_DATE, NOW).runId();
        long newRun = processor.claim(SOLD_DATE, NOW.plus(SettlementDay.DEFAULT_CLAIM_LEASE)).runId();

        assertThatThrownBy(() -> processor.recordFailure(SOLD_DATE, slowRun)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
        assertThat(days.rows.get(SOLD_DATE).status()).isEqualTo(SettlementDayStatus.COLLECTING);

        processor.recordCollection(SOLD_DATE, newRun, List.of(), NOW.plus(SettlementDay.DEFAULT_CLAIM_LEASE));
        days.save(days.rows.get(SOLD_DATE).reconcile(newRun, 0, NOW.plus(SettlementDay.DEFAULT_CLAIM_LEASE)));
        assertThatThrownBy(() -> processor.recordFailure(SOLD_DATE, newRun)).isInstanceOfSatisfying(SettlementException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
        assertThat(days.rows.get(SOLD_DATE).status()).isEqualTo(SettlementDayStatus.RECONCILED);
    }

    @Test
    @DisplayName("fetch — 게이트웨이 포트에 그대로 위임하고, 수집 실패 예외를 삼키지 않는다")
    void fetchDelegatesToGateway() {
        SettlementCollectProcessor failing = new SettlementCollectProcessor(soldDate -> {
            throw new SettlementCollectionException(SettlementCollectionException.Failure.UNAVAILABLE);
        }, items, days, new SnowflakeIdGenerator(1, 1), new PaymentSettlementProperties(true));

        assertThat(processor.fetch(SOLD_DATE)).isEmpty();
        assertThatThrownBy(() -> failing.fetch(SOLD_DATE)).isInstanceOf(SettlementCollectionException.class);
    }

    static PgSettlementItem approval(String transactionKey, String paymentKey, long amount) {
        return new PgSettlementItem(transactionKey, paymentKey, null, SOLD_DATE, null, SettlementPaymentMethod.CARD, amount, 0, 0, CurrencyCode.KRW, false, NOW);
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
}
