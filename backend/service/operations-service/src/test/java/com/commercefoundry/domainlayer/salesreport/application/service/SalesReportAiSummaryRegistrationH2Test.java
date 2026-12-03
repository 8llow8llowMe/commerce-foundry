package com.commercefoundry.domainlayer.salesreport.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobFinishedEvent;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportAiSummaryEventUseCase;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportSummaryProcessor;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:sales-report-ai-registration;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
        + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "operations.jobs.worker.enabled=false",
    "operations.sales-report.ai-summary-enabled=true",
    "ai.enabled=false"
})
@ActiveProfiles("test")
class SalesReportAiSummaryRegistrationH2Test {

    private static final Duration LEASE = Duration.ofMinutes(1);

    @Autowired
    private SalesReportAiSummaryEventUseCase registration;

    @Autowired
    private JobRepositoryPort jobs;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ApplicationEventPublisher events;

    @Test
    @DisplayName("확정 리포트의 동시 등록과 자식 종료 후 성공 이벤트 재전달은 같은 부모에 자식 한 건만 남긴다")
    void concurrentRegistrationAndReplayAfterCompletionKeepOneChild() throws Exception {
        long parentId = 81001L;
        String key = SalesReportSummaryProcessor.dedupKey(parentId);
        Job parent = successfulJob(parentId);
        transactions.executeWithoutResult(status -> jobs.insert(parent));

        var ready = new CyclicBarrier(2);
        try (var threads = Executors.newFixedThreadPool(2)) {
            var first = threads.submit(() -> registerWhenReady(ready, parentId));
            var second = threads.submit(() -> registerWhenReady(ready, parentId));
            first.get(30, TimeUnit.SECONDS);
            second.get(30, TimeUnit.SECONDS);
        }

        assertThat(childCount(key)).isEqualTo(1);
        transactions.executeWithoutResult(status -> {
            Job child = jobs.findActiveByDedupKey(SalesReportSummaryProcessor.TYPE, key).orElseThrow();
            Instant now = Instant.now();
            jobs.update(child.claim("summary-test-worker", now, LEASE).succeed(null, now));
        });

        transactions.executeWithoutResult(status -> events.publishEvent(JobFinishedEvent.of(parent)));
        assertThat(childCount(key)).isEqualTo(1);
        assertThat(jobs.findActiveByDedupKey(SalesReportSummaryProcessor.TYPE, key)).isEmpty();
    }

    @Test
    @DisplayName("롤백된 성공 이벤트는 자식 작업을 등록하지 않는다")
    void rolledBackCompletionDoesNotRegisterChild() {
        long parentId = 81002L;
        Job parent = successfulJob(parentId);
        transactions.executeWithoutResult(status -> jobs.insert(parent));

        transactions.executeWithoutResult(status -> {
            events.publishEvent(JobFinishedEvent.of(parent));
            status.setRollbackOnly();
        });

        assertThat(childCount(SalesReportSummaryProcessor.dedupKey(parentId))).isZero();
    }

    @Test
    @DisplayName("부모의 성공 커밋 뒤 새 트랜잭션에 자식 작업이 저장된다")
    void committedCompletionRegistersAChild() {
        long parentId = 81003L;
        Job parent = successfulJob(parentId);
        String key = SalesReportSummaryProcessor.dedupKey(parentId);

        transactions.executeWithoutResult(status -> {
            jobs.insert(parent);
            events.publishEvent(JobFinishedEvent.of(parent));
            assertThat(childCount(key)).isZero();
        });

        assertThat(childCount(key)).isEqualTo(1);
    }

    private Void registerWhenReady(CyclicBarrier ready, long parentId) throws Exception {
        ready.await(10, TimeUnit.SECONDS);
        registration.registerAfterSuccess(parentId);
        return null;
    }

    private static Job successfulJob(long parentId) {
        Instant now = Instant.now();
        return Job.register(parentId, SalesReportJobProcessor.TYPE, "{}", null, null, 0, now, 1)
            .claim("report-test-worker", now, LEASE)
            .succeed("{\"reportId\":\"94001\"}", now);
    }

    private int childCount(String key) {
        Integer count = jdbcTemplate.queryForObject(
            "select count(*) from operations.job where type = ? and dedup_key = ?", Integer.class,
            SalesReportSummaryProcessor.TYPE, key
        );
        return count == null ? 0 : count;
    }
}
