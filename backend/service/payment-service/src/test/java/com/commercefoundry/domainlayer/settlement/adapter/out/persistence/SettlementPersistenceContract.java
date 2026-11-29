package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.PgSettlementItemEntity;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.SettlementMismatchEntity;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementDayRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementItemRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementMismatchRepositoryPort;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementCollectionSummary;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDetection;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentMethod;
import com.commercefoundry.global.config.PaymentServiceFeaturesConfig;
import com.commercefoundry.global.config.PaymentSettlementSchemaGuard;
import com.commercefoundry.global.properties.PaymentSettlementProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * 정산 저장 어댑터의 같은 계약을 H2 와 PostgreSQL 17 실제 질의로 본다 (#219) — 파생 쿼리 · JPQL · bulk DELETE · 유니크 키 · 버전 검사는 컴파일로 검증되지 않는다.
 * 유니크 키 위반의 409 변환 · NOWAIT 잠금은 PostgreSQL 에서만 본다(H2 는 제약 이름 판정이 다르다 — {@code coding-conventions.md} §9-1). 결제키 · 거래키는 합성 값이다.
 */
@DataJpaTest
@Import({QuerydslConfigurer.class, PaymentServiceFeaturesConfig.class, SettlementItemRepositoryAdapter.class, SettlementDayRepositoryAdapter.class,
    SettlementMismatchRepositoryAdapter.class, SettlementPersistenceContract.Ids.class})
@TestPropertySource(properties = {"spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"})
abstract class SettlementPersistenceContract {

    static final LocalDate SOLD_DATE = LocalDate.parse("2026-11-20");
    static final Instant NOW = Instant.parse("2026-11-21T00:00:00Z");
    static final long RUN = 7_001L;
    static final long OTHER_RUN = 7_002L;

    @Autowired TestEntityManager em;
    @Autowired SettlementItemRepositoryPort itemPort;
    @Autowired SettlementDayRepositoryPort dayPort;
    @Autowired SettlementMismatchRepositoryPort mismatchPort;
    @Autowired DataSource dataSource;

    @Test
    @DisplayName("정산 기동 가드의 테이블 · 칼럼 목록이 실제 스키마와 맞는다 — 켜진 가드가 통과한다")
    void schemaGuardMatchesSchema() {
        PaymentSettlementSchemaGuard guard = new PaymentSettlementSchemaGuard(dataSource, new PaymentSettlementProperties(true));

        assertThatCode(guard::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("거래 upsert 는 거래키로 멱등이다 — 다시 수집하면 행이 늘지 않고, 내용이 바뀐 거래만 내용 · 수집 시각이 바뀐다")
    void itemUpsertIsIdempotentByTransactionKey() {
        itemPort.upsertAll(List.of(item("tx-1", "tgen_contract_0001", SOLD_DATE, 129_000), item("tx-2", "tgen_contract_0001", SOLD_DATE, -29_000)), NOW);
        em.flush();
        em.clear();

        itemPort.upsertAll(List.of(item("tx-1", "tgen_contract_0001", SOLD_DATE, 100_000), item("tx-2", "tgen_contract_0001", SOLD_DATE, -29_000),
            item("tx-3", "tgen_contract_0002", SOLD_DATE, 5_000)), NOW.plusSeconds(60));
        em.flush();
        em.clear();

        List<PgSettlementItemEntity> rows = items();
        assertThat(rows).extracting(PgSettlementItemEntity::getTransactionKey).containsExactly("tx-1", "tx-2", "tx-3");
        assertThat(rows.get(0).getAmount()).isEqualTo(100_000);
        assertThat(rows.get(0).getCollectedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(rows.get(1).getCollectedAt()).as("같은 내용 재수집은 수집 시각을 바꾸지 않는다").isEqualTo(NOW);
        assertThat(rows.get(2).getCollectedAt()).isEqualTo(NOW.plusSeconds(60));
    }

    @Test
    @DisplayName("매출일 거래를 응답으로 맞춘다 — 응답에 없는 그 매출일 거래(통화 무관)는 지우고 지운 수를 돌려준다, 다른 매출일 거래는 그대로")
    void replaceSoldDateDeletesTransactionsMissingFromResponse() {
        PgSettlementItem usd = new PgSettlementItem("tx-usd", "tgen_contract_usd", null, SOLD_DATE, null, SettlementPaymentMethod.CARD, 895, 0, 0,
            CurrencyCode.USD, false, null);
        itemPort.upsertAll(List.of(item("tx-1", "tgen_contract_0001", SOLD_DATE, 129_000), item("tx-2", "tgen_contract_0001", SOLD_DATE, -9_000), usd,
            item("tx-next", "tgen_contract_0003", SOLD_DATE.plusDays(1), 3_000)), NOW);
        em.flush();
        em.clear();

        int deleted = itemPort.replaceSoldDate(SOLD_DATE, List.of(item("tx-1", "tgen_contract_0001", SOLD_DATE, 120_000),
            item("tx-new", "tgen_contract_0002", SOLD_DATE, 7_000)), NOW.plusSeconds(60));
        em.flush();
        em.clear();

        assertThat(deleted).isEqualTo(2);
        List<PgSettlementItemEntity> rows = items();
        assertThat(rows).extracting(PgSettlementItemEntity::getTransactionKey).containsExactly("tx-1", "tx-new", "tx-next");
        assertThat(rows.get(0).getAmount()).isEqualTo(120_000);
        assertThat(itemPort.replaceSoldDate(SOLD_DATE.plusDays(2), List.of(), NOW)).isZero();
        assertThat(itemPort.replaceSoldDate(SOLD_DATE.plusDays(1), List.of(), NOW)).as("빈 응답이면 그 매출일 거래를 모두 지운다").isEqualTo(1);
    }

    @Test
    @DisplayName("매출일의 결제키는 통화로 거르고 중복이 없다 · 결제키 조회는 매출일과 무관하게 모두 읽고 IN 절 조각(500) 경계를 넘어도 빠뜨리지 않는다")
    void itemQueries() {
        PgSettlementItem usd = new PgSettlementItem("tx-usd", "tgen_contract_usd", null, SOLD_DATE, null, SettlementPaymentMethod.CARD, 895, 0, 0,
            CurrencyCode.USD, false, null);
        itemPort.upsertAll(List.of(item("tx-1", "tgen_contract_0001", SOLD_DATE, 129_000), item("tx-2", "tgen_contract_0001", SOLD_DATE, -9_000),
            item("tx-3", "tgen_contract_0001", SOLD_DATE.plusDays(1), -20_000), item("tx-4", "tgen_contract_0002", SOLD_DATE.minusDays(1), 1_000), usd), NOW);
        em.flush();
        em.clear();

        assertThat(itemPort.findPaymentKeysBySoldDate(SOLD_DATE, CurrencyCode.KRW)).containsExactly("tgen_contract_0001");
        assertThat(itemPort.findByPaymentKeys(List.of("tgen_contract_0001"))).extracting(PgSettlementItem::transactionKey)
            .containsExactlyInAnyOrder("tx-1", "tx-2", "tx-3");
        assertThat(itemPort.findByPaymentKeys(beyondChunk("tgen_contract_0001", "tgen_contract_0002"))).extracting(PgSettlementItem::transactionKey)
            .containsExactlyInAnyOrder("tx-1", "tx-2", "tx-3", "tx-4");
        assertThat(itemPort.findByPaymentKeys(List.of())).isEmpty();
    }

    @Test
    @DisplayName("매출일 요약 — 잡은 새 행은 INSERT(실행 아이디 · 시작 시각 포함), 잠가 읽은 행은 버전 확인 UPDATE, 옛 버전으로 저장하면 409")
    void dayClaimCollectReconcileAndStaleVersion() {
        SettlementDay created = dayPort.save(SettlementDay.claimed(11L, SOLD_DATE, CurrencyCode.KRW, RUN, NOW));
        em.flush();
        em.clear();

        SettlementDay locked = dayPort.lockBySoldDateAndCurrency(SOLD_DATE, CurrencyCode.KRW).orElseThrow();
        SettlementDay collected = dayPort.save(locked.collected(RUN, summary(2, 100_000), NOW.plusSeconds(5)));
        SettlementDay reconciled = dayPort.save(collected.reconcile(RUN, 1, NOW.plusSeconds(6)));

        assertThat(created.version()).isZero();
        assertThat(locked.status()).isEqualTo(SettlementDayStatus.COLLECTING);
        assertThat(locked.runId()).isEqualTo(RUN);
        assertThat(locked.runStartedAt()).isEqualTo(NOW);
        assertThat(collected.version()).isEqualTo(1L);
        assertThat(reconciled.version()).isEqualTo(2L);
        assertThat(reconciled.status()).isEqualTo(SettlementDayStatus.RECONCILED);
        assertThat(reconciled.itemCount()).isEqualTo(2);
        assertThat(dayPort.lockBySoldDateAndCurrency(SOLD_DATE.plusDays(1), CurrencyCode.KRW)).isEmpty();
        assertThat(dayPort.lockBySoldDateAndCurrency(SOLD_DATE, CurrencyCode.USD)).isEmpty();
        assertThatThrownBy(() -> dayPort.save(created.claim(OTHER_RUN, NOW.plus(SettlementDay.DEFAULT_CLAIM_LEASE), SettlementDay.DEFAULT_CLAIM_LEASE)))
            .isInstanceOfSatisfying(SettlementException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
    }

    @Test
    @DisplayName("같은 매출일이라도 통화가 다르면 다른 행이다 — (매출일, 통화) 유니크 키")
    void dayIsPerCurrency() {
        dayPort.save(SettlementDay.claimed(12L, SOLD_DATE, CurrencyCode.KRW, RUN, NOW));
        dayPort.save(SettlementDay.claimed(13L, SOLD_DATE, CurrencyCode.USD, OTHER_RUN, NOW));
        em.flush();
        em.clear();

        assertThat(dayPort.lockBySoldDateAndCurrency(SOLD_DATE, CurrencyCode.KRW).orElseThrow().id()).isEqualTo(12L);
        assertThat(dayPort.lockBySoldDateAndCurrency(SOLD_DATE, CurrencyCode.USD).orElseThrow().id()).isEqualTo(13L);
    }

    @Test
    @DisplayName("불일치는 (결제키, 종류)마다 한 행 — 다시 찾으면 같은 행을 바꾸고 버전이 오른다")
    void mismatchSaveAllUpdatesInPlace() {
        SettlementDetection detection = new SettlementDetection("tgen_contract_0001", 9_000_000_001L, SettlementMismatchType.AMOUNT, 129_000, 100_000);
        SettlementDetection orphan = new SettlementDetection("tgen_contract_0002", null, SettlementMismatchType.MISSING_IN_LEDGER, 0, -5_000);
        mismatchPort.saveAll(List.of(SettlementMismatch.open(21L, SOLD_DATE, detection, CurrencyCode.KRW, NOW),
            SettlementMismatch.open(22L, SOLD_DATE, orphan, CurrencyCode.KRW, NOW)));
        em.flush();
        em.clear();

        List<SettlementMismatch> loaded = mismatchPort.findByPaymentKeys(List.of("tgen_contract_0001", "tgen_contract_0002"));
        SettlementMismatch amount = loaded.stream().filter(mismatch -> mismatch.type() == SettlementMismatchType.AMOUNT).findFirst().orElseThrow();
        List<SettlementMismatch> saved = mismatchPort.saveAll(List.of(amount.autoClear(NOW.plusSeconds(60))));
        em.flush();
        em.clear();

        assertThat(saved.getFirst().version()).isEqualTo(1L);
        assertThat(em.getEntityManager().createQuery("select count(m) from SettlementMismatchEntity m", Long.class).getSingleResult()).isEqualTo(2L);
        SettlementMismatchEntity row = em.find(SettlementMismatchEntity.class, 21L);
        assertThat(row.getStatus()).isEqualTo(SettlementMismatchStatus.RESOLVED);
        assertThat(row.getResolvedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(em.find(SettlementMismatchEntity.class, 22L).getPaymentId()).isNull();
    }

    @Test
    @DisplayName("불일치 조회 · 저장은 (결제키, 종류) 순서다 — 잠금 순서를 맞춘다. IN 절 조각(500) 경계를 넘어도 빠뜨리지 않는다")
    void mismatchOrderIsPaymentKeyThenType() {
        SettlementMismatch cancelTotal = SettlementMismatch.open(31L, SOLD_DATE,
            new SettlementDetection("tgen_contract_0003", 9_000_000_003L, SettlementMismatchType.CANCEL_TOTAL, 0, 1_000), CurrencyCode.KRW, NOW);
        SettlementMismatch status = SettlementMismatch.open(32L, SOLD_DATE,
            new SettlementDetection("tgen_contract_0001", 9_000_000_001L, SettlementMismatchType.STATUS, 0, 129_000), CurrencyCode.KRW, NOW);
        SettlementMismatch amount = SettlementMismatch.open(33L, SOLD_DATE,
            new SettlementDetection("tgen_contract_0003", 9_000_000_003L, SettlementMismatchType.AMOUNT, 129_000, 100_000), CurrencyCode.KRW, NOW);

        List<SettlementMismatch> saved = mismatchPort.saveAll(List.of(cancelTotal, status, amount));
        em.flush();
        em.clear();

        assertThat(saved).extracting(SettlementMismatch::id).containsExactly(32L, 33L, 31L);
        assertThat(mismatchPort.findByPaymentKeys(beyondChunk("tgen_contract_0003", "tgen_contract_0001"))).extracting(SettlementMismatch::id)
            .containsExactly(32L, 33L, 31L);
        assertThat(mismatchPort.findByPaymentKeys(List.of())).isEmpty();
    }

    static PgSettlementItem item(String transactionKey, String paymentKey, LocalDate soldDate, long amount) {
        return new PgSettlementItem(transactionKey, paymentKey, "9000000001", soldDate, soldDate.plusDays(3), SettlementPaymentMethod.CARD, amount,
            amount / 30, amount - amount / 30, CurrencyCode.KRW, amount < 0, Instant.parse("2026-11-20T01:00:03Z"));
    }

    static SettlementCollectionSummary summary(int count, long amount) {
        return new SettlementCollectionSummary(count, amount, 0, 0, CurrencyCode.KRW);
    }

    /** 없는 결제키로 조각 두 개를 채운 뒤 찾을 키를 붙인다 — 조각 셋(500 · 500 · 나머지)을 지난다. */
    static List<String> beyondChunk(String... presentKeys) {
        List<String> keys = new ArrayList<>();
        for (int index = 0; index < InClauseChunks.SIZE * 2 + 1; index++) {
            keys.add("tgen_absent_%04d".formatted(index));
        }
        keys.addAll(List.of(presentKeys));
        return keys;
    }

    private List<PgSettlementItemEntity> items() {
        return em.getEntityManager().createQuery("select i from PgSettlementItemEntity i order by i.transactionKey", PgSettlementItemEntity.class).getResultList();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Ids {

        @Bean
        SnowflakeIdGenerator snowflakeIdGenerator() {
            return new SnowflakeIdGenerator(1, 1);
        }
    }
}
