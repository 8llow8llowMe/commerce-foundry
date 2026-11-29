package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.application.port.out.ClaimRefundRecordingFailurePort;
import com.commercefoundry.domainlayer.order.application.port.out.query.ClaimRefundRecordingObservationQueryResult;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 환불 기록 연속 실패 관측 저장소 (#727) — 실제 PostgreSQL 17 에서 횟수 올림 · 지움 · CHECK · 관측 집계(재시도 중 클레임만)를 본다. 값은 모두 가짜다. */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false"})
@Import({OrderServiceFeaturesConfig.class, QuerydslConfigurer.class, ClaimRefundRecordingFailureAdapter.class})
class ClaimRefundRecordingFailurePostgresTest {

    private static final Instant NOW = Instant.parse("2026-11-29T00:00:00.123456789Z");
    private static final Instant NOW_MICROS = Instant.parse("2026-11-29T00:00:00.123456Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    @Autowired
    ClaimRefundRecordingFailurePort port;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PlatformTransactionManager transactions;

    @BeforeEach
    void clean() {
        jdbc.update("delete from orders.claim_refund_recording_failure");
        jdbc.update("delete from orders.claim");
    }

    private <T> T tx(Supplier<T> work) {
        return new TransactionTemplate(transactions).execute(status -> work.get());
    }

    /** 결제 후 취소 클레임 — 재시도 중이면 REQUESTED + 다음 시각, 종결이면 REFUND_FAILED + 실패 코드 · 다음 시각 없음. */
    private void claim(long id, boolean retrying) {
        Timestamp now = Timestamp.from(NOW);
        jdbc.update("insert into orders.claim (id, order_id, request_key, type, status, attempt_count, payment_id, expected_refund_amount, "
                + "expected_refund_currency, next_attempt_at, failure_code, version, created_at, updated_at) values (?, ?, ?, 'CANCELLATION', ?, 0, 1, 1000, 'KRW', ?, ?, 0, ?, ?)",
            id, id + 1000, UUID.randomUUID(), retrying ? "REQUESTED" : "REFUND_FAILED", retrying ? now : null, retrying ? null : "PAYMENT_016", now, now);
    }

    @Test
    @DisplayName("처음이면 1 로 만들고 잇달아 올리며, 첫 시각은 그대로 · 마지막 시각은 마이크로초로 앞선다. 지우면 다시 1 부터다")
    void incrementsAndClears() {
        claim(1, true);
        assertThat(tx(() -> port.recordFailure(1, NOW))).isEqualTo(1);
        assertThat(tx(() -> port.recordFailure(1, NOW.plusSeconds(60)))).isEqualTo(2);
        assertThat(tx(() -> port.recordFailure(1, NOW.plusSeconds(180)))).isEqualTo(3);
        assertThat(jdbc.queryForObject("select first_failed_at from orders.claim_refund_recording_failure where claim_id = 1", Timestamp.class).toInstant())
            .isEqualTo(NOW_MICROS);
        assertThat(jdbc.queryForObject("select last_failed_at from orders.claim_refund_recording_failure where claim_id = 1", Timestamp.class).toInstant())
            .isEqualTo(NOW_MICROS.plusSeconds(180));

        tx(() -> {
            port.clear(1);
            return null;
        });
        tx(() -> {
            port.clear(1);
            return null;
        });
        assertThat(jdbc.queryForObject("select count(*) from orders.claim_refund_recording_failure", Long.class)).isZero();
        assertThat(tx(() -> port.recordFailure(1, NOW.plusSeconds(600)))).isEqualTo(1);
    }

    @Test
    @DisplayName("관측은 기준 이상 · 관측 시각 이전 시작 · 아직 재시도 중인 클레임만 세고, 없으면 0 과 null 이다")
    void observeCountsOnlyRetryingClaimsAtOrAboveThreshold() {
        assertThat(port.observe(3, NOW)).isEqualTo(new ClaimRefundRecordingObservationQueryResult(0, null));

        claim(1, true);
        claim(2, true);
        claim(3, false);
        claim(4, true);
        for (int i = 0; i < 3; i++) {
            Instant at = NOW.minusSeconds(600 - i);
            tx(() -> port.recordFailure(1, at));
            tx(() -> port.recordFailure(3, at.minusSeconds(3600)));
        }
        for (int i = 0; i < 4; i++) {
            Instant at = NOW.minusSeconds(300 - i);
            tx(() -> port.recordFailure(2, at));
        }
        tx(() -> port.recordFailure(4, NOW.minusSeconds(900)));
        tx(() -> port.recordFailure(4, NOW.minusSeconds(899)));

        ClaimRefundRecordingObservationQueryResult result = port.observe(3, NOW);

        assertThat(result.stuckCount()).as("1 · 2 만 — 3 은 종결, 4 는 기준 미만").isEqualTo(2);
        assertThat(result.oldestFirstFailedAt()).isEqualTo(NOW_MICROS.minusSeconds(600));
        assertThat(port.observe(3, NOW.minusSeconds(400)).stuckCount()).as("관측 시각 뒤에 시작된 연속은 세지 않는다").isEqualTo(1);
        assertThat(port.observe(2, NOW).stuckCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("횟수 · 시각 CHECK 가 있고, 쓰기는 호출자 트랜잭션 밖에서 부르면 거절한다")
    void checkConstraintAndMandatoryTransaction() {
        Timestamp now = Timestamp.from(NOW);
        assertThatThrownBy(() -> jdbc.update("insert into orders.claim_refund_recording_failure (claim_id, created_at, updated_at, consecutive_count, "
            + "first_failed_at, last_failed_at) values (1, ?, ?, 0, ?, ?)", now, now, now, now)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("insert into orders.claim_refund_recording_failure (claim_id, created_at, updated_at, consecutive_count, "
            + "first_failed_at, last_failed_at) values (1, ?, ?, 1, ?, ?)", now, now, now, Timestamp.from(NOW.minusSeconds(1))))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> port.recordFailure(1, NOW)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> port.clear(1)).isInstanceOf(IllegalTransactionStateException.class);
    }
}
