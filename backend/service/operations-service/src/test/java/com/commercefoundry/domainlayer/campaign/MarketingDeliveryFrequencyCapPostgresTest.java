package com.commercefoundry.domainlayer.campaign;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.MarketingDeliveryRepositoryAdapter;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryRepositoryPort;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 회원별 발송 빈도 제한 집계 (#230) — 파생 쿼리의 회원 · 상태 · 경계({@code finished_at >= since}) 필터를 PostgreSQL 에서 본다. */
@DataJpaTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=operations"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({QuerydslConfigurer.class, OperationsServiceFeaturesConfig.class, MarketingDeliveryRepositoryAdapter.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@EnabledWithDockerOrOnCi
class MarketingDeliveryFrequencyCapPostgresTest {

    private static final Instant SINCE = Instant.parse("2026-11-22T03:00:00Z");
    private static final long MEMBER_ID = 230;
    private static final long OTHER_MEMBER_ID = 231;
    private static final long EMPTY_MEMBER_ID = 232;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private MarketingDeliveryRepositoryPort deliveries;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void removeFixtures() {
        jdbc.update("delete from operations.marketing_delivery where member_id in (?, ?, ?)", MEMBER_ID, OTHER_MEMBER_ID, EMPTY_MEMBER_ID);
    }

    @Test
    void countsOnlyChannelAttemptsOfTheMemberFinishedAtOrAfterSince() {
        // 센다 — 경계 포함, 시나리오 무관, 미확정 포함
        insert(1, MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.STUB_ACCEPTED, SINCE);
        insert(2, MEMBER_ID, MarketingScenario.ABANDONED_CART, MarketingDeliveryStatus.TEST_ACCEPTED, SINCE.plus(1, ChronoUnit.MICROS));
        insert(3, MEMBER_ID, MarketingScenario.NEW_PRODUCT, MarketingDeliveryStatus.OUTCOME_UNKNOWN, SINCE.plus(3, ChronoUnit.DAYS));
        // 세지 않는다 — 기간 밖 · 거절 · 미발송 종료 · 예약 중 · 다른 회원
        insert(4, MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.STUB_ACCEPTED, SINCE.minus(1, ChronoUnit.MICROS));
        insert(5, MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.CHANNEL_REJECTED, SINCE.plusSeconds(10));
        insert(6, MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.SKIPPED_NO_CONSENT, SINCE.plusSeconds(10));
        insert(7, MEMBER_ID, MarketingScenario.ABANDONED_CART, MarketingDeliveryStatus.SKIPPED_CART_INACTIVE, SINCE.plusSeconds(10));
        insert(8, MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.SCHEDULED, null);
        insert(9, OTHER_MEMBER_ID, MarketingScenario.RESTOCK, MarketingDeliveryStatus.STUB_ACCEPTED, SINCE.plusSeconds(10));

        assertThat(deliveries.countChannelAttemptsSince(MEMBER_ID, SINCE)).isEqualTo(3);
        assertThat(deliveries.countChannelAttemptsSince(MEMBER_ID, SINCE.plus(1, ChronoUnit.MICROS))).isEqualTo(2);
        assertThat(deliveries.countChannelAttemptsSince(MEMBER_ID, SINCE.minus(1, ChronoUnit.MICROS))).isEqualTo(4);
        assertThat(deliveries.countChannelAttemptsSince(OTHER_MEMBER_ID, SINCE)).isEqualTo(1);
        assertThat(deliveries.countChannelAttemptsSince(EMPTY_MEMBER_ID, SINCE)).isZero();
    }

    @Test
    void snapshotHasMemberFinishedAtIndex() {
        String definition = jdbc.queryForObject(
            "select indexdef from pg_indexes where schemaname = 'operations' and indexname = 'idx_marketing_delivery_member_id_finished_at'", String.class);

        assertThat(definition).contains("marketing_delivery").contains("(member_id, finished_at)");
    }

    private void insert(long id, long memberId, MarketingScenario scenario, MarketingDeliveryStatus status, Instant finishedAt) {
        Instant createdAt = SINCE.minus(10, ChronoUnit.DAYS);
        jdbc.update("""
            insert into operations.marketing_delivery
                (id, created_at, updated_at, member_id, scenario, subject_key, scheduled_at, status, finished_at, version)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
            """, id, Timestamp.from(createdAt), Timestamp.from(createdAt), memberId, scenario.name(), "synthetic:" + id, Timestamp.from(createdAt),
            status.name(), finishedAt == null ? null : Timestamp.from(finishedAt));
    }
}
