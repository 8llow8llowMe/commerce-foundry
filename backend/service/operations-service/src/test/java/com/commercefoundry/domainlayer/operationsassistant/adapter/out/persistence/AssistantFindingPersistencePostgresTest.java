package com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.persistence.util.ConstraintViolations;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.support.ChainedPersistenceExceptionTranslator;
import org.springframework.dao.support.PersistenceExceptionTranslator;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 생성 DDL 스냅숏을 PG17 에 적용하고 validate 한 뒤, 공통 계약과 실제 NOWAIT · CHECK · 유니크 · 첫 INSERT 경합(포트 · record 수준)을 확인한다 (#224 P1-2). */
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
    @Autowired ListableBeanFactory beans;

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
                .satisfies(error -> assertThat(sqlState(error)).isEqualTo("55P03"))
                // 운영은 Spring Data 리포지토리 프록시가 이 컨텍스트의 번역기(EntityManagerFactory)로 바꾼 예외를 Facade 가 받아 scan_busy 로 건너뛴다.
                // 이 조각은 리포지토리를 번역 없이 만들므로 같은 번역기를 직접 거쳐 PessimisticLockingFailureException 계열이 되는지 본다.
                .satisfies(error -> assertThat(translated(error)).isInstanceOf(PessimisticLockingFailureException.class));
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
    void twoFirstScansThroughRecordRaceOnlyOnTheScanPrimaryKey() throws Exception {
        // 원천 순서를 뒤집어 둔다 — 결과 행을 먼저 쓰면 서로의 유니크(uk_assistant_finding_type_source_id)를 기다리다 교착(40P01)할 수 있는 모양이다.
        var forward = scan(true, item(7L, 49, 1), item(8L, 60, 1));
        var reversed = scan(true, item(8L, 60, 1), item(7L, 49, 1));
        var seenEmpty = new CountDownLatch(2);
        var held = ThreadLocal.withInitial(() -> false);
        // 거절 판정의 첫 시각 조회는 빈 잠금 조회 바로 뒤다 — 둘 다 빈 조회를 지난 뒤에 함께 첫 스캔 쓰기로 보낸다.
        clock.onInstant = () -> {
            if (!held.get()) {
                held.set(true);
                seenEmpty.countDown();
                await(seenEmpty);
            }
        };
        var executor = Executors.newFixedThreadPool(2);
        try {
            var tasks = List.of(executor.submit(() -> attempt(forward)), executor.submit(() -> attempt(reversed)));
            var outcomes = new ArrayList<Object>();
            for (var task : tasks) {
                outcomes.add(task.get(30, TimeUnit.SECONDS));
            }
            clock.onInstant = null;

            assertThat(outcomes).filteredOn(AssistantFindingRecordResult.class::isInstance).singleElement()
                .satisfies(won -> assertThat(((AssistantFindingRecordResult) won).opened()).isEqualTo(2));
            // 진 쪽은 결과 행을 쓰기 전에 스캔 PK 에서 끝난다 — 결과 행 유니크 대기 · 교착이 아니다.
            assertThat(outcomes).filteredOn(Throwable.class::isInstance).singleElement().satisfies(lost -> {
                assertThat(sqlState((Throwable) lost)).isEqualTo("23505");
                assertThat(ConstraintViolations.constraintNameOf((Throwable) lost)).isEqualTo("assistant_finding_scan_pkey");
            });
            assertThat(statusBySource()).isEqualTo(Map.of(7L, "OPEN", 8L, "OPEN"));
            assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding_scan", Long.class)).isOne();
        } finally {
            clock.onInstant = null;
            seenEmpty.countDown();
            seenEmpty.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
    }

    private Object attempt(AssistantFindingObservation observation) {
        try {
            return record(observation);
        } catch (Throwable error) {
            return error;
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

    /** 운영 리포지토리 프록시(PersistenceExceptionTranslationInterceptor)와 같은 번역기 — 컨텍스트의 PersistenceExceptionTranslator 빈 — 로 바꾼다. */
    private DataAccessException translated(Throwable error) {
        if (error instanceof DataAccessException translated) {
            return translated;
        }
        var translator = new ChainedPersistenceExceptionTranslator();
        beans.getBeansOfType(PersistenceExceptionTranslator.class, false, false).values().forEach(translator::addDelegate);
        return translator.translateExceptionIfPossible((RuntimeException) error);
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
