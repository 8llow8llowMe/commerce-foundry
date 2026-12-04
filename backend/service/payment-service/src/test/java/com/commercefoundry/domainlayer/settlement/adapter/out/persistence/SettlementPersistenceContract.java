package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.PgSettlementItemEntity;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.SettlementMismatchEntity;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.entity.SettlementMismatchResolutionEntity;
import com.commercefoundry.domainlayer.settlement.adapter.out.persistence.repository.custom.SettlementMismatchCustomRepositoryImpl;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.application.model.SettlementMismatchSearchCriteria;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementAdminQueryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementDayRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementDayAdminQueryResult;
import com.commercefoundry.domainlayer.settlement.application.port.out.query.SettlementMismatchAdminQueryResult;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementItemRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementMismatchRepositoryPort;
import com.commercefoundry.domainlayer.settlement.application.port.out.SettlementMismatchResolutionRepositoryPort;
import com.commercefoundry.domainlayer.settlement.domain.model.PgSettlementItem;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementCollectionSummary;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDayStatus;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDetection;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolution;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchResolutionRecord;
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
import org.springframework.data.domain.Page;
import org.springframework.test.context.TestPropertySource;

/**
 * 정산 저장 어댑터의 같은 계약을 H2 와 PostgreSQL 17 실제 질의로 본다 (#219) — 파생 쿼리 · JPQL · bulk DELETE · 유니크 키 · 버전 검사는 컴파일로 검증되지 않는다.
 * 유니크 키 위반의 409 변환 · NOWAIT 잠금은 PostgreSQL 에서만 본다(H2 는 제약 이름 판정이 다르다 — {@code coding-conventions.md} §9-1). 결제키 · 거래키는 합성 값이다.
 */
@DataJpaTest
@Import({QuerydslConfigurer.class, PaymentServiceFeaturesConfig.class, SettlementItemRepositoryAdapter.class, SettlementDayRepositoryAdapter.class,
    SettlementMismatchRepositoryAdapter.class, SettlementMismatchResolutionRepositoryAdapter.class, SettlementAdminQueryAdapter.class,
    SettlementMismatchCustomRepositoryImpl.class, SettlementPersistenceContract.Ids.class})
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
    @Autowired SettlementMismatchResolutionRepositoryPort resolutionPort;
    @Autowired SettlementAdminQueryPort adminQueryPort;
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
    @DisplayName("매출일 목록 조회(#362 결제별 수수료) — 잠그지 않고 그 통화의 있는 매출일만 상태와 함께 읽는다, 빈 목록이면 빈 결과")
    void daysBySoldDatesFilterByCurrencyWithoutLock() {
        SettlementDay claimed = dayPort.save(SettlementDay.claimed(14L, SOLD_DATE, CurrencyCode.KRW, RUN, NOW));
        dayPort.save(dayPort.save(claimed.collected(RUN, summary(1, 129_000), NOW.plusSeconds(5))).reconcile(RUN, 0, NOW.plusSeconds(6)));
        dayPort.save(SettlementDay.claimed(15L, SOLD_DATE.plusDays(1), CurrencyCode.KRW, OTHER_RUN, NOW));
        dayPort.save(SettlementDay.claimed(16L, SOLD_DATE.plusDays(2), CurrencyCode.USD, OTHER_RUN, NOW));
        em.flush();
        em.clear();

        List<SettlementDay> days = dayPort.findBySoldDates(List.of(SOLD_DATE, SOLD_DATE.plusDays(1), SOLD_DATE.plusDays(2), SOLD_DATE.plusDays(5)),
            CurrencyCode.KRW);

        assertThat(days).extracting(SettlementDay::id, SettlementDay::status).containsExactlyInAnyOrder(
            tuple(14L, SettlementDayStatus.RECONCILED), tuple(15L, SettlementDayStatus.COLLECTING));
        assertThat(dayPort.findBySoldDates(List.of(), CurrencyCode.KRW)).isEmpty();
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

    @Test
    @DisplayName("어드민 요약 — 매출일 범위(양 끝 포함) · 통화로 거르고 매출일 내림차순이다. 행이 없는 날짜는 비운다")
    void adminDaysFilterByRangeAndCurrencyAndSortDescending() {
        dayPort.save(SettlementDay.claimed(201L, SOLD_DATE.minusDays(2), CurrencyCode.KRW, RUN, NOW));
        SettlementDay second = dayPort.save(SettlementDay.claimed(202L, SOLD_DATE.minusDays(1), CurrencyCode.KRW, RUN, NOW));
        dayPort.save(second.collected(RUN, summary(2, 100_000), NOW.plusSeconds(5)));
        SettlementDay third = dayPort.save(SettlementDay.claimed(203L, SOLD_DATE, CurrencyCode.KRW, RUN, NOW));
        SettlementDay thirdCollected = dayPort.save(third.collected(RUN, new SettlementCollectionSummary(4, -9_000, 300, -9_300, CurrencyCode.KRW),
            NOW.plusSeconds(5)));
        dayPort.save(thirdCollected.reconcile(RUN, 3, NOW.plusSeconds(6)));
        dayPort.save(SettlementDay.claimed(204L, SOLD_DATE, CurrencyCode.USD, OTHER_RUN, NOW));
        dayPort.save(SettlementDay.claimed(205L, SOLD_DATE.plusDays(10), CurrencyCode.KRW, RUN, NOW));
        em.flush();
        em.clear();

        List<SettlementDayAdminQueryResult> days = adminQueryPort.findDays(SOLD_DATE.minusDays(2), SOLD_DATE, CurrencyCode.KRW);

        assertThat(days).extracting(SettlementDayAdminQueryResult::soldDate).containsExactly(SOLD_DATE, SOLD_DATE.minusDays(1), SOLD_DATE.minusDays(2));
        SettlementDayAdminQueryResult reconciled = days.getFirst();
        assertThat(reconciled.status()).isEqualTo(SettlementDayStatus.RECONCILED);
        assertThat(reconciled.itemCount()).isEqualTo(4);
        assertThat(reconciled.pgAmountTotal()).isEqualTo(-9_000);
        assertThat(reconciled.feeTotal()).isEqualTo(300);
        assertThat(reconciled.payOutTotal()).isEqualTo(-9_300);
        assertThat(reconciled.mismatchCount()).isEqualTo(3);
        assertThat(reconciled.collectedAt()).isEqualTo(NOW.plusSeconds(5));
        assertThat(reconciled.reconciledAt()).isEqualTo(NOW.plusSeconds(6));
        assertThat(days.getLast().status()).as("수집 전 행은 시각이 비어 있다").isEqualTo(SettlementDayStatus.COLLECTING);
        assertThat(days.getLast().collectedAt()).isNull();
        assertThat(adminQueryPort.findDays(SOLD_DATE.minusDays(1), SOLD_DATE.minusDays(1), CurrencyCode.KRW)).hasSize(1);
        assertThat(adminQueryPort.findDays(SOLD_DATE.plusDays(1), SOLD_DATE.plusDays(9), CurrencyCode.KRW)).isEmpty();
        assertThat(adminQueryPort.findDays(SOLD_DATE, SOLD_DATE, CurrencyCode.USD)).singleElement()
            .satisfies(usd -> assertThat(usd.currency()).isEqualTo(CurrencyCode.USD));
    }

    @Test
    @DisplayName("어드민 불일치 목록 — 상태 · 종류 · 매출일 범위 필터는 AND 이고, 발견 시각 내림차순에 같으면 아이디 내림차순이며 전체 건수는 같은 조건이다")
    void adminMismatchFiltersSortingAndPaging() {
        seedMismatches();

        assertThat(ids(search(null, null, null, null, 0, 20))).containsExactly(104L, 103L, 102L, 101L);
        assertThat(ids(search(SettlementMismatchStatus.OPEN, null, null, null, 0, 20))).containsExactly(104L, 103L, 102L);
        assertThat(ids(search(SettlementMismatchStatus.RESOLVED, null, null, null, 0, 20))).containsExactly(101L);
        assertThat(ids(search(null, SettlementMismatchType.AMOUNT, null, null, 0, 20))).containsExactly(103L, 101L);
        assertThat(ids(search(SettlementMismatchStatus.OPEN, SettlementMismatchType.AMOUNT, null, null, 0, 20))).containsExactly(103L);
        assertThat(ids(search(null, null, SOLD_DATE.minusDays(1), SOLD_DATE, 0, 20))).containsExactly(104L, 103L, 102L);
        assertThat(ids(search(null, null, SOLD_DATE, SOLD_DATE, 0, 20))).containsExactly(104L, 103L);
        assertThat(ids(search(SettlementMismatchStatus.OPEN, SettlementMismatchType.AMOUNT, SOLD_DATE.minusDays(2), SOLD_DATE.minusDays(2), 0, 20))).isEmpty();
        assertThat(search(null, null, SOLD_DATE.plusDays(1), SOLD_DATE.plusDays(5), 0, 20).getTotalElements()).isZero();
    }

    @Test
    @DisplayName("어드민 불일치 목록 — 페이지는 같은 정렬을 이어 가고 뒤쪽 빈 페이지도 필터 전체 건수를 돌려준다")
    void adminMismatchPagingKeepsOrderAndTotal() {
        seedMismatches();

        Page<SettlementMismatchAdminQueryResult> first = search(null, null, null, null, 0, 2);
        Page<SettlementMismatchAdminQueryResult> second = search(null, null, null, null, 1, 2);
        Page<SettlementMismatchAdminQueryResult> beyond = search(null, null, null, null, 5, 2);
        Page<SettlementMismatchAdminQueryResult> openSecond = search(SettlementMismatchStatus.OPEN, null, null, null, 1, 2);

        assertThat(ids(first)).containsExactly(104L, 103L);
        assertThat(ids(second)).containsExactly(102L, 101L);
        assertThat(first.getTotalElements()).isEqualTo(4);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(beyond.getContent()).isEmpty();
        assertThat(beyond.getTotalElements()).as("뒤쪽 빈 페이지도 전체 건수").isEqualTo(4);
        assertThat(ids(openSecond)).containsExactly(102L);
        assertThat(openSecond.getTotalElements()).isEqualTo(3);
    }

    @Test
    @DisplayName("어드민 불일치 목록 — 필요한 칸만 읽는다: 결제 기록 누락은 결제 아이디가 null 이고 해결 행은 해결 방법 · 시각이 있다")
    void adminMismatchRowsCarryOnlyNeededColumns() {
        seedMismatches();

        List<SettlementMismatchAdminQueryResult> rows = search(null, null, null, null, 0, 20).getContent();

        SettlementMismatchAdminQueryResult ledgerMissing = rows.getFirst();
        assertThat(ledgerMissing.id()).isEqualTo(104L);
        assertThat(ledgerMissing.paymentKey()).isEqualTo("tgen_contract_0004");
        assertThat(ledgerMissing.paymentId()).isNull();
        assertThat(ledgerMissing.type()).isEqualTo(SettlementMismatchType.MISSING_IN_LEDGER);
        assertThat(ledgerMissing.status()).isEqualTo(SettlementMismatchStatus.OPEN);
        assertThat(ledgerMissing.resolution()).isNull();
        assertThat(ledgerMissing.resolvedAt()).isNull();
        assertThat(ledgerMissing.actualAmount()).isEqualTo(-5_000);
        SettlementMismatchAdminQueryResult cleared = rows.getLast();
        assertThat(cleared.id()).isEqualTo(101L);
        assertThat(cleared.paymentId()).isEqualTo(9_000_000_001L);
        assertThat(cleared.expectedAmount()).isEqualTo(129_000);
        assertThat(cleared.actualAmount()).isEqualTo(100_000);
        assertThat(cleared.currency()).isEqualTo(CurrencyCode.KRW);
        assertThat(cleared.resolution()).isEqualTo(SettlementMismatchResolution.AUTO_CLEARED);
        assertThat(cleared.detectedAt()).isEqualTo(NOW);
        assertThat(cleared.resolvedAt()).isEqualTo(NOW.plusSeconds(60));
    }

    @Test
    @DisplayName("불일치 직접 해소 — 새 칼럼(해소한 관리자 · 사유)이 왕복하고 버전이 오르며 해소 이력 한 행이 더해진다. 어드민 목록은 사유를 읽는다")
    void manualResolutionRoundTripsColumnsAndAppendsHistory() {
        mismatchPort.saveAll(List.of(openAmount(301L, "tgen_contract_0301", 129_000, 100_000)));
        em.flush();
        em.clear();

        SettlementMismatch resolved = resolutionPort.findMismatchById(301L).orElseThrow().resolveManually(9_001L, "PG 정산서 확인", NOW.plusSeconds(60));
        SettlementMismatch saved = resolutionPort.saveManualResolution(resolved, SettlementMismatchResolutionRecord.of(9_301L, resolved));
        em.flush();
        em.clear();

        assertThat(saved.version()).isEqualTo(1L);
        SettlementMismatch back = resolutionPort.findMismatchById(301L).orElseThrow();
        assertThat(back.status()).isEqualTo(SettlementMismatchStatus.RESOLVED);
        assertThat(back.resolution()).isEqualTo(SettlementMismatchResolution.MANUAL);
        assertThat(back.resolvedBy()).isEqualTo(9_001L);
        assertThat(back.resolutionNote()).isEqualTo("PG 정산서 확인");
        assertThat(back.resolvedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(back.detectedAt()).isEqualTo(NOW);
        assertThat(back.expectedAmount()).isEqualTo(129_000);
        assertThat(back.actualAmount()).isEqualTo(100_000);
        assertThat(back.version()).isEqualTo(1L);
        SettlementMismatchResolutionEntity history = em.find(SettlementMismatchResolutionEntity.class, 9_301L);
        assertThat(history.getMismatchId()).isEqualTo(301L);
        assertThat(history.getResolvedBy()).isEqualTo(9_001L);
        assertThat(history.getNote()).isEqualTo("PG 정산서 확인");
        assertThat(history.getExpectedAmount()).isEqualTo(129_000);
        assertThat(history.getActualAmount()).isEqualTo(100_000);
        assertThat(history.getCurrency()).isEqualTo(CurrencyCode.KRW);
        assertThat(history.getResolvedAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(history.getCreatedAt()).isNotNull();
        SettlementMismatchAdminQueryResult listed = search(SettlementMismatchStatus.RESOLVED, null, null, null, 0, 20).getContent().getFirst();
        assertThat(listed.id()).isEqualTo(301L);
        assertThat(listed.resolution()).isEqualTo(SettlementMismatchResolution.MANUAL);
        assertThat(listed.resolutionNote()).isEqualTo("PG 정산서 확인");
        assertThat(resolutionPort.findMismatchById(999L)).isEmpty();
    }

    @Test
    @DisplayName("다시 열어도 해소 이력은 남는다 — 같은 금액이면 유지, 금액이 바뀌면 행의 관리자 · 사유만 비우고, 다시 닫으면 이력이 한 행 더 쌓인다")
    void reopeningKeepsManualResolutionHistory() {
        mismatchPort.saveAll(List.of(openAmount(311L, "tgen_contract_0311", 129_000, 100_000)));
        em.flush();
        em.clear();
        SettlementMismatch first = resolutionPort.findMismatchById(311L).orElseThrow().resolveManually(9_001L, "1차 확인", NOW.plusSeconds(60));
        resolutionPort.saveManualResolution(first, SettlementMismatchResolutionRecord.of(9_311L, first));
        em.flush();
        em.clear();

        SettlementMismatch current = mismatchPort.findByPaymentKeys(List.of("tgen_contract_0311")).getFirst();
        SettlementDetection same = new SettlementDetection("tgen_contract_0311", 9_000_000_311L, SettlementMismatchType.AMOUNT, 129_000, 100_000);
        SettlementDetection changed = new SettlementDetection("tgen_contract_0311", 9_000_000_311L, SettlementMismatchType.AMOUNT, 129_000, 90_000);
        assertThat(current.redetect(same, NOW.plusSeconds(3_000))).as("같은 금액 — 저장할 것이 없다").isSameAs(current);
        mismatchPort.saveAll(List.of(current.redetect(changed, NOW.plusSeconds(3_600))));
        em.flush();
        em.clear();

        SettlementMismatchEntity reopened = em.find(SettlementMismatchEntity.class, 311L);
        assertThat(reopened.getStatus()).isEqualTo(SettlementMismatchStatus.OPEN);
        assertThat(reopened.getResolution()).isNull();
        assertThat(reopened.getResolvedBy()).isNull();
        assertThat(reopened.getResolutionNote()).isNull();
        assertThat(reopened.getResolvedAt()).isNull();
        assertThat(reopened.getActualAmount()).isEqualTo(90_000);
        assertThat(reopened.getVersion()).isEqualTo(2L);
        assertThat(histories()).singleElement().satisfies(row -> {
            assertThat(row.getNote()).isEqualTo("1차 확인");
            assertThat(row.getResolvedBy()).isEqualTo(9_001L);
            assertThat(row.getActualAmount()).as("그때 운영자가 본 금액").isEqualTo(100_000);
        });

        SettlementMismatch second = resolutionPort.findMismatchById(311L).orElseThrow().resolveManually(9_002L, "2차 확인", NOW.plusSeconds(7_200));
        resolutionPort.saveManualResolution(second, SettlementMismatchResolutionRecord.of(9_312L, second));
        em.flush();
        em.clear();

        assertThat(histories()).extracting(SettlementMismatchResolutionEntity::getNote).containsExactly("1차 확인", "2차 확인");
        assertThat(histories()).extracting(SettlementMismatchResolutionEntity::getResolvedBy).containsExactly(9_001L, 9_002L);
        assertThat(histories()).extracting(SettlementMismatchResolutionEntity::getActualAmount).containsExactly(100_000L, 90_000L);
    }

    @Test
    @DisplayName("읽은 뒤 재대사가 같은 행을 먼저 바꿨으면(낙관적 락) 직접 해소는 409 SETTLEMENT_007 이고 해소 이력을 남기지 않는다")
    void staleManualResolutionIsConflictAndLeavesNoHistory() {
        mismatchPort.saveAll(List.of(openAmount(321L, "tgen_contract_0321", 129_000, 100_000)));
        em.flush();
        em.clear();
        SettlementMismatch stale = resolutionPort.findMismatchById(321L).orElseThrow();
        em.clear();
        SettlementMismatch fresh = mismatchPort.findByPaymentKeys(List.of("tgen_contract_0321")).getFirst();
        mismatchPort.saveAll(List.of(fresh.redetect(
            new SettlementDetection("tgen_contract_0321", 9_000_000_321L, SettlementMismatchType.AMOUNT, 129_000, 90_000), NOW.plusSeconds(60))));
        em.flush();
        em.clear();
        SettlementMismatch staleResolved = stale.resolveManually(9_001L, "확인함", NOW.plusSeconds(120));

        assertThatThrownBy(() -> resolutionPort.saveManualResolution(staleResolved, SettlementMismatchResolutionRecord.of(9_321L, staleResolved)))
            .isInstanceOfSatisfying(SettlementException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.MISMATCH_RESOLVE_CONFLICT));

        assertThat(histories()).isEmpty();
        em.clear();
        SettlementMismatch stored = mismatchPort.findByPaymentKeys(List.of("tgen_contract_0321")).getFirst();
        assertThat(stored.status()).isEqualTo(SettlementMismatchStatus.OPEN);
        assertThat(stored.actualAmount()).as("재대사의 변경이 그대로 남는다").isEqualTo(90_000);
    }

    /**
     * 101 AMOUNT 11-18 NOW (해결) · 102 STATUS 11-19 NOW+10s · 103 AMOUNT 11-20 NOW+10s(102 와 같은 시각) · 104 MISSING_IN_LEDGER 11-20 NOW+20s.
     * 발견 시각 내림차순에 같은 시각은 아이디 내림차순이라 목록 순서는 104 · 103 · 102 · 101 이다.
     */
    private void seedMismatches() {
        SettlementMismatch cleared = SettlementMismatch.open(101L, SOLD_DATE.minusDays(2),
            new SettlementDetection("tgen_contract_0001", 9_000_000_001L, SettlementMismatchType.AMOUNT, 129_000, 100_000), CurrencyCode.KRW, NOW);
        SettlementMismatch statusOnly = SettlementMismatch.open(102L, SOLD_DATE.minusDays(1),
            new SettlementDetection("tgen_contract_0002", 9_000_000_002L, SettlementMismatchType.STATUS, 0, 129_000), CurrencyCode.KRW, NOW.plusSeconds(10));
        SettlementMismatch amount = SettlementMismatch.open(103L, SOLD_DATE,
            new SettlementDetection("tgen_contract_0003", 9_000_000_003L, SettlementMismatchType.AMOUNT, 129_000, 100_000), CurrencyCode.KRW, NOW.plusSeconds(10));
        SettlementMismatch orphan = SettlementMismatch.open(104L, SOLD_DATE,
            new SettlementDetection("tgen_contract_0004", null, SettlementMismatchType.MISSING_IN_LEDGER, 0, -5_000), CurrencyCode.KRW, NOW.plusSeconds(20));
        mismatchPort.saveAll(List.of(cleared, statusOnly, amount, orphan));
        em.flush();
        em.clear();
        SettlementMismatch loaded = mismatchPort.findByPaymentKeys(List.of("tgen_contract_0001")).getFirst();
        mismatchPort.saveAll(List.of(loaded.autoClear(NOW.plusSeconds(60))));
        em.flush();
        em.clear();
    }

    private static SettlementMismatch openAmount(long id, String paymentKey, long expected, long actual) {
        return SettlementMismatch.open(id, SOLD_DATE, new SettlementDetection(paymentKey, 9_000_000_000L + id, SettlementMismatchType.AMOUNT, expected, actual),
            CurrencyCode.KRW, NOW);
    }

    private List<SettlementMismatchResolutionEntity> histories() {
        return em.getEntityManager().createQuery("select h from SettlementMismatchResolutionEntity h order by h.resolvedAt, h.id",
            SettlementMismatchResolutionEntity.class).getResultList();
    }

    private Page<SettlementMismatchAdminQueryResult> search(SettlementMismatchStatus status, SettlementMismatchType type, LocalDate from, LocalDate to, int page,
        int size) {
        return adminQueryPort.searchMismatches(new SettlementMismatchSearchCriteria(status, type, from, to, page, size));
    }

    private static List<Long> ids(Page<SettlementMismatchAdminQueryResult> page) {
        return page.getContent().stream().map(SettlementMismatchAdminQueryResult::id).toList();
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
