package com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 생성 DDL 스냅숏을 PG17 에 적용하고 validate 한 뒤, 공통 계약과 실제 NOWAIT · CHECK · 유니크 · 첫 INSERT 경합을 확인한다 (#224 P1-2). */
@SpringJUnitConfig(AssistantFindingPersistenceContract.Config.class)
@Testcontainers
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=operations",
    "spring.data.jpa.repositories.enabled=false", "spring.datasource.hikari.maximum-pool-size=4",
    "spring.datasource.hikari.data-source-properties.logServerErrorDetail=false"
})
@Execution(ExecutionMode.SAME_THREAD)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AssistantFindingPersistencePostgresTest extends AssistantFindingPersistenceContract {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Test
    void lockedScanRowMakesAnOverlappingScanFailImmediatelyWithNowait() throws Exception {
        record(scan(true, item(7L, 49, 1)));
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var holder = executor.submit(() -> transaction().executeWithoutResult(status -> {
                assertThat(port.findScanLocked(OVERDUE_FULFILLMENT)).isPresent();
                locked.countDown();
                await(release);
            }));
            await(locked);
            var before = findingRows();
            var scanBefore = scanRow();
            clock.now = NOW.plus(Duration.ofMinutes(10));
            long wallStarted = System.nanoTime();
            assertThatThrownBy(() -> record(scan(true, item(7L, 49, 2), item(8L, 60, 1))))
                .satisfies(error -> assertThat(sqlState(error)).isEqualTo("55P03"));
            assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - wallStarted)).isLessThan(5);
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
            assertThat(findingRows()).isEqualTo(before);
            assertThat(scanRow()).isEqualTo(scanBefore);
        } finally {
            release.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void twoFirstScansRaceAndOnlyOneCommitsWithoutUpsert() throws Exception {
        var empty = new CountDownLatch(2);
        var insert = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var tasks = new ArrayList<Future<Throwable>>();
            for (int i = 0; i < 2; i++) {
                tasks.add(executor.submit(() -> {
                    try {
                        transaction().executeWithoutResult(status -> {
                            assertThat(port.findScanLocked(OVERDUE_FULFILLMENT)).isEmpty();
                            empty.countDown();
                            await(insert);
                            port.insertScan(new AssistantFindingScan(OVERDUE_FULFILLMENT, NOW, NOW, null, null, null));
                        });
                        return null;
                    } catch (Throwable error) {
                        return error;
                    }
                }));
            }
            await(empty);
            insert.countDown();
            // 이긴 쪽은 null 을 돌려준다 — List.of 는 null 요소를 거부하므로 Stream.of 로 모은다.
            var failures = Stream.of(tasks.get(0).get(20, TimeUnit.SECONDS), tasks.get(1).get(20, TimeUnit.SECONDS))
                .filter(Objects::nonNull).toList();
            assertThat(failures).hasSize(1);
            assertThat(sqlState(failures.getFirst())).isEqualTo("23505");
            assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding_scan", Long.class)).isOne();
        } finally {
            insert.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void databaseConstraintsRejectInvalidRowsAndDuplicateSources() {
        record(scan(true, item(7L, 49, 1)));
        for (String update : List.of("update operations.assistant_finding set source_id = 0",
            "update operations.assistant_finding set stage = 0",
            "update operations.assistant_finding set resolved_at = last_seen_at",
            "update operations.assistant_finding set status = 'RESOLVED'",
            "update operations.assistant_finding set first_detected_at = last_seen_at + interval '1 microsecond'",
            "update operations.assistant_finding_scan set incomplete_reason = 'MAX_PAGES'",
            "update operations.assistant_finding_scan set last_complete_scan_at = null")) {
            assertThatThrownBy(() -> transaction().executeWithoutResult(status -> jdbc.update(update)))
                .satisfies(error -> assertThat(sqlState(error)).isEqualTo("23514"));
        }
        assertThatThrownBy(() -> transaction().executeWithoutResult(status -> jdbc.update(
            "insert into operations.assistant_finding (id, type, source_id, status, stage, severity, observed_count, occurred_at, first_detected_at,"
                + " last_seen_at, version, created_at, updated_at)"
                + " select id + 1, type, source_id, status, stage, severity, observed_count, occurred_at, first_detected_at, last_seen_at, 0,"
                + " created_at, updated_at from operations.assistant_finding")))
            .satisfies(error -> assertThat(sqlState(error)).isEqualTo("23505"));
    }

    private static String sqlState(Throwable error) {
        for (var cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch watchdog");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", error);
        }
    }
}
