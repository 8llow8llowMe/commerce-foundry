package com.commercefoundry.domainlayer.salesreport.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobFinishedEvent;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportAiSummaryEventUseCase;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportSummaryProcessor;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "operations.jobs.worker.enabled=false",
    "operations.jobs.planner.enabled=false",
    "commerce.messaging.outbox.relay.enabled=false",
    "operations.sales-report.ai-summary-enabled=true",
    "ai.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
class SalesReportAiSummaryPostgresTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
        .withInitScript("ddl/operations-schema.sql");

    private static final String SUMMARY_TYPE = SalesReportSummaryProcessor.TYPE;
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final Duration LEASE = Duration.ofMinutes(1);

    @Autowired
    private JobRepositoryPort jobs;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private SalesReportAiSummaryEventUseCase registration;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Test
    @DisplayName("같은 종류와 멱등 키의 시스템 성공 결과 중 JSON이 있고 ID가 가장 큰 결과를 읽는다")
    void readsHighestIdSuccessfulSystemResultForMatchingTypeAndDedupKey() {
        String key = SalesReportSummaryProcessor.dedupKey(82001L);
        String otherKey = SalesReportSummaryProcessor.dedupKey(82002L);
        String expected = "{\"fixture\":\"selected\"}";
        String excluded = "{\"fixture\":\"excluded\"}";
        transactions.executeWithoutResult(status -> {
            jobs.insert(successfulJob(82102L, SUMMARY_TYPE, key, null, expected));
            jobs.insert(successfulJob(82101L, SUMMARY_TYPE, key, null, "{\"fixture\":\"older-id\"}"));
            jobs.insert(successfulJob(82103L, SalesReportJobProcessor.TYPE, key, null, excluded));
            jobs.insert(successfulJob(82104L, SUMMARY_TYPE, otherKey, null, excluded));
            jobs.insert(successfulJob(82105L, SUMMARY_TYPE, key, 7L, excluded));
            jobs.insert(successfulJob(82106L, SUMMARY_TYPE, key, null, null));
            jobs.insert(Job.register(82107L, SUMMARY_TYPE, "{}", key, null, 0, NOW, 1).cancel(NOW));
            // 상태 조건을 독립적으로 확인하도록 취소 행에도 유효한 JSON을 넣는다.
            jdbcTemplate.update("update operations.job set result_json = ? where id = ?", excluded, 82107L);
        });

        assertThat(jobs.findSucceededSystemResultJson(SUMMARY_TYPE, key)).contains(expected);
        assertThat(jobs.findSucceededSystemResultJson(SUMMARY_TYPE, SalesReportSummaryProcessor.dedupKey(82003L))).isEmpty();
    }

    @Test
    @DisplayName("성공한 부모 행이 잠겨 있으면 자식 등록을 건너뛰고 잠금 해제 뒤 재전달에는 한 건만 등록한다")
    void lockedParentRemainsSuccessfulWithoutChildUntilReplayAfterUnlock() {
        Job parent = successfulJob(82011L, SalesReportJobProcessor.TYPE, null, null, "{\"reportId\":\"94001\"}");
        String key = SalesReportSummaryProcessor.dedupKey(parent.id());
        transactions.executeWithoutResult(status -> jobs.insert(parent));

        try (var executor = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(status -> {
                assertThat(jdbcTemplate.queryForObject(
                    "select id from operations.job where id = ? for update", Long.class, parent.id()
                )).isEqualTo(parent.id());

                CompletableFuture.runAsync(() -> {
                    assertThatThrownBy(() -> registration.registerAfterSuccess(parent.id())).rootCause()
                        .isInstanceOfSatisfying(SQLException.class, sql -> assertThat(sql.getSQLState()).isEqualTo("55P03"));
                    publishFinished(parent);
                }, executor).orTimeout(10, TimeUnit.SECONDS).join();

                assertThat(childCount(key)).isZero();
                assertThat(dispatchCount(key)).isZero();
            });
        }

        assertThat(jobs.findById(parent.id())).get()
            .satisfies(saved -> {
                assertThat(saved.status()).isEqualTo(JobStatus.SUCCEEDED);
                assertThat(saved.resultJson()).isEqualTo(parent.resultJson());
            });

        publishFinished(parent);
        assertThat(childCount(key)).isEqualTo(1);
        assertThat(dispatchCount(key)).isEqualTo(1);

        transactions.executeWithoutResult(status -> {
            Job child = jobs.findActiveByDedupKey(SUMMARY_TYPE, key).orElseThrow();
            Instant claimAt = child.scheduledAt();
            jobs.update(child.claim("summary-test-worker", claimAt, LEASE).succeed(null, claimAt));
        });
        publishFinished(parent);

        assertThat(childCount(key)).isEqualTo(1);
        assertThat(dispatchCount(key)).isEqualTo(1);
        assertThat(jobs.findActiveByDedupKey(SUMMARY_TYPE, key)).isEmpty();
    }

    private void publishFinished(Job parent) {
        transactions.executeWithoutResult(status -> events.publishEvent(JobFinishedEvent.of(parent)));
    }

    private long childCount(String key) {
        return jdbcTemplate.queryForObject(
            "select count(*) from operations.job where type = ? and dedup_key = ?", Long.class, SUMMARY_TYPE, key
        );
    }

    /** 이 부모의 자식 작업 실행 메시지만 센다 — 같은 클래스의 다른 시험이 남긴 outbox 행과 섞이지 않는다. */
    private long dispatchCount(String key) {
        return jdbcTemplate.queryForObject("""
            select count(*) from operations.outbox
            where aggregate_type = ? and event_type = ?
                and aggregate_id in (select cast(id as varchar(100)) from operations.job where type = ? and dedup_key = ?)
            """, Long.class, JobRunMessage.AGGREGATE_TYPE, JobRunMessage.EVENT_TYPE, SUMMARY_TYPE, key
        );
    }

    private static Job successfulJob(long id, String type, String key, Long memberId, String resultJson) {
        return Job.register(id, type, "{}", key, memberId, 0, NOW, 1)
            .claim("summary-test-worker", NOW, LEASE)
            .succeed(resultJson, NOW);
    }
}
