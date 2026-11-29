package com.commercefoundry.domainlayer.settlement.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.commercefoundry.domainlayer.settlement.application.exception.SettlementErrorCode;
import com.commercefoundry.domainlayer.settlement.application.exception.SettlementException;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDay;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementDetection;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatch;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementMismatchType;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * PostgreSQL 17 — 스냅숏 DDL 을 init script 로 적용하고 {@code ddl-auto=validate} 로 엔티티와 대조한다. 유니크 키 위반의 409 변환과 NOWAIT 잠금은 여기서만 본다.
 * Docker 없는 로컬은 건너뛰고 CI 에서는 실패한다 ({@link EnabledWithDockerOrOnCi}). 제약 위반은 시험 하나에 하나만 낸다 — PostgreSQL 은 첫 오류 뒤 트랜잭션을 중단한다.
 */
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=payment"})
class SettlementPersistencePostgresTest extends SettlementPersistenceContract {

    /** NOWAIT 가 듣지 않아 잠금을 기다리면 시험이 끝없이 매달리지 않고 이 시간에 끊긴다. */
    private static final int LOCK_ATTEMPT_TIMEOUT_SECONDS = 5;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/payment-schema.sql");

    @Autowired PlatformTransactionManager transactionManager;

    @Test
    @DisplayName("같은 매출일 · 통화를 다른 실행이 먼저 만들었으면((매출일, 통화) 유니크 키) 409 SETTLEMENT_002")
    void soldDateCurrencyUniqueKeyIsConflict() {
        dayPort.save(SettlementDay.claimed(41L, SOLD_DATE, CurrencyCode.KRW, RUN, NOW));
        em.flush();

        assertThatThrownBy(() -> dayPort.save(SettlementDay.claimed(42L, SOLD_DATE, CurrencyCode.KRW, OTHER_RUN, NOW)))
            .isInstanceOfSatisfying(SettlementException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
    }

    @Test
    @DisplayName("다른 날짜의 대사가 같은 (결제키, 종류)를 먼저 넣었으면 409 SETTLEMENT_002 — 행이 둘이 되지 않는다")
    void paymentKeyTypeUniqueKeyIsConflict() {
        SettlementDetection detection = new SettlementDetection("tgen_contract_0001", 9_000_000_001L, SettlementMismatchType.AMOUNT, 129_000, 100_000);
        mismatchPort.saveAll(List.of(SettlementMismatch.open(51L, SOLD_DATE, detection, CurrencyCode.KRW, NOW)));
        em.flush();

        assertThatThrownBy(() -> mismatchPort.saveAll(List.of(SettlementMismatch.open(52L, SOLD_DATE.plusDays(1), detection, CurrencyCode.KRW, NOW))))
            .isInstanceOfSatisfying(SettlementException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("같은 매출일 행을 다른 실행이 잡고 있으면 기다리지 않고(NOWAIT) 바로 409 SETTLEMENT_002")
    void lockIsNowait() throws Exception {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        TransactionTemplate lockAttempt = new TransactionTemplate(transactionManager);
        lockAttempt.setTimeout(LOCK_ATTEMPT_TIMEOUT_SECONDS);
        transaction.executeWithoutResult(status -> dayPort.save(SettlementDay.claimed(61L, SOLD_DATE, CurrencyCode.KRW, RUN, NOW)));
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.executeQuery("select id from payment.settlement_day where sold_date = date '2026-11-20' and currency = 'KRW' for update").close();
                Instant started = Instant.now();
                Throwable thrown = catchThrowable(() -> lockAttempt.executeWithoutResult(status -> dayPort.lockBySoldDateAndCurrency(SOLD_DATE, CurrencyCode.KRW)));

                assertThat(thrown).isInstanceOfSatisfying(SettlementException.class,
                    exception -> assertThat(exception.getErrorCode()).isEqualTo(SettlementErrorCode.RECONCILE_CONFLICT));
                assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofSeconds(LOCK_ATTEMPT_TIMEOUT_SECONDS));
            } finally {
                blocker.rollback();
            }
        } finally {
            transaction.executeWithoutResult(status -> em.getEntityManager().createQuery("delete from SettlementDayEntity").executeUpdate());
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("스냅숏 DDL 의 check — MANUAL 은 관리자 · 사유가 모두 있어야 하고 그 밖의 해소는 둘 다 없어야 하며, resolution 은 AUTO_CLEARED · MANUAL 만 받는다")
    void manualFieldsAndResolutionChecksHoldInDatabase() throws Exception {
        // 별도 연결(자동 커밋) — 거절된 문장은 아무것도 남기지 않고, 앞 문장의 실패가 뒤 문장의 트랜잭션을 중단시키지도 않는다
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            for (String[] invalid : new String[][] {{"'MANUAL'", "null", "'확인함'"}, {"'MANUAL'", "9001", "null"}, {"'AUTO_CLEARED'", "9001", "null"},
                {"'AUTO_CLEARED'", "null", "'확인함'"}}) {
                assertThatThrownBy(() -> statement.executeUpdate(insertResolvedMismatch(invalid[0], invalid[1], invalid[2])))
                    .as("%s", String.join(" / ", invalid)).hasMessageContaining("ck_settlement_mismatch_manual_fields");
            }
            assertThatThrownBy(() -> statement.executeUpdate(insertResolvedMismatch("'OTHER'", "null", "null"))).hasMessageContaining("violates check constraint");
            try {
                assertThat(statement.executeUpdate(insertResolvedMismatch("'MANUAL'", "9001", "'확인함'"))).as("MANUAL 은 enum check 를 통과한다").isEqualTo(1);
                assertThat(statement.executeUpdate(insertResolvedMismatch("'AUTO_CLEARED'", "null", "null").replace("900001", "900002").replace("tgen_check_0001",
                    "tgen_check_0002"))).isEqualTo(1);
            } finally {
                statement.executeUpdate("delete from payment.settlement_mismatch where id in (900001, 900002)");
            }
        }
    }

    /** 해소한 행(RESOLVED)의 INSERT — 아이디 · 결제키는 고정 합성 값이다. 상태 check 는 통과하도록 resolved_at 을 채운다. */
    private static String insertResolvedMismatch(String resolution, String resolvedBy, String note) {
        return "insert into payment.settlement_mismatch (id, created_at, updated_at, actual_amount, currency, detected_at, expected_amount, type, payment_id, "
            + "payment_key, resolution, resolution_note, resolved_at, resolved_by, sold_date, status, version) values (900001, now(), now(), 1, 'KRW', now(), 2, "
            + "'AMOUNT', 5, 'tgen_check_0001', " + resolution + ", " + note + ", now(), " + resolvedBy + ", date '2026-11-20', 'RESOLVED', 0)";
    }
}
