package com.commercefoundry.domainlayer.operationsassistant;

import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.AVAILABLE;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_JOB_MISSING;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_REPORT_UNVERIFIED;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.DAILY;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.job.adapter.out.persistence.JobRepositoryAdapter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.entity.JobEntity;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.JobRepository;
import com.commercefoundry.domainlayer.job.application.mapper.JobMapperImpl;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobFinishedEvent;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.domain.model.RetryPolicy;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.Scope;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.SourceJobStatus;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Day;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.Question;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesSnapshotProcessor;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.SalesReportRepositoryAdapter;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesReportEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesReportRepository;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@EntityScan(basePackageClasses = {JobEntity.class, SalesReportEntity.class})
@EnableJpaRepositories(basePackageClasses = {JobRepository.class, SalesReportRepository.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=operations",
    "spring.cloud.discovery.enabled=false",
    "eureka.client.enabled=false"
})
@Import({OperationsServiceFeaturesConfig.class, JobRepositoryAdapter.class, JobMapperImpl.class, JobContextReadProcessor.class,
    SalesReportRepositoryAdapter.class, SalesReportStoreProcessor.class, AssistantSalesQuestionFacade.class, AssistantSalesSnapshotProcessor.class,
    AssistantSalesQuestionStoragePostgresTest.Fixtures.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@RecordApplicationEvents
class AssistantSalesQuestionStoragePostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final Instant NOW = Instant.parse("2026-12-01T01:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);
    private static final long SOURCE_JOB = 501L;
    private static final long OTHER_TYPE_JOB = 502L;
    private static final long WRONG_LINK_JOB = 503L;
    private static final long QUEUED_JOB = 504L;
    private static final long REPORT = 601L;
    private static final long NEWER_REPORT = 602L;
    private static final String REPORT_TYPE = "SALES_REPORT";
    private static final String WORKER = "synthetic-report-worker";
    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final RetryPolicy RETRY_POLICY = new RetryPolicy(Duration.ofSeconds(30), 2, LEASE, 0);
    private static final String POINTER = "{\"reportId\":\"601\"}";
    private static final MemberPrincipal REQUESTER = new MemberPrincipal(71L, MemberRole.MANAGER, "synthetic-token-id", NOW);

    @Autowired private AssistantSalesQuestionFacade assistant;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobRepository jobRows;
    @Autowired private SalesReportRepository reportRows;
    @Autowired private SalesReportStoreProcessor reports;
    @Autowired private TransactionTemplate transactions;
    @Autowired private ApplicationEvents events;

    @Test
    void readsTheCommittedSalesReportPointerAndOwnershipWithoutCreatingOrPublishingJobs() {
        transactions.executeWithoutResult(status -> {
            reports.save(report(REPORT, 0L, NOW), false);
            reports.save(report(NEWER_REPORT, 191L, NOW.plusSeconds(1)), false);
            jobs.insert(queued(SOURCE_JOB, REPORT_TYPE));
            jobs.insert(succeeded(OTHER_TYPE_JOB, "OTHER_TYPE"));
            jobs.insert(succeeded(WRONG_LINK_JOB, REPORT_TYPE));
            jobs.insert(queued(QUEUED_JOB, REPORT_TYPE));
        });

        var prepared = assistant.prepare(REQUESTER, question(SOURCE_JOB));
        var request = assistant.toJobRequest(REQUESTER, prepared);
        var scope = new Scope("DAILY", DAY, DAY, ZONE.getId(), KRW, SOURCE_JOB);
        var committedQueued = new AssistantSalesAnswerView(scope, SourceJobStatus.QUEUED, null, null);
        assertThat(assistant.readAnswer(REQUESTER, prepared)).isEqualTo(committedQueued);

        transactions.executeWithoutResult(status -> {
            Job uncommitted = jobs.update(jobs.findById(SOURCE_JOB).orElseThrow().claim(WORKER, NOW, LEASE));
            assertThat(uncommitted.status()).isEqualTo(JobStatus.RUNNING);
            assertThat(assistant.readAnswer(REQUESTER, prepared)).isEqualTo(committedQueued);
            status.setRollbackOnly();
        });

        transactions.executeWithoutResult(status -> jobs.update(jobs.findById(SOURCE_JOB).orElseThrow().claim(WORKER, NOW, LEASE)));
        assertThat(assistant.readAnswer(REQUESTER, prepared)).isEqualTo(new AssistantSalesAnswerView(scope, SourceJobStatus.RUNNING, null, null));

        Instant failedAt = NOW.plusSeconds(2);
        transactions.executeWithoutResult(status -> jobs.update(jobs.findById(SOURCE_JOB).orElseThrow()
            .fail("SYNTHETIC_RETRY", "synthetic-private-error", true, failedAt, RETRY_POLICY)));
        Instant retryAt = failedAt.plusSeconds(30);
        assertThat(assistant.readAnswer(REQUESTER, prepared))
            .isEqualTo(new AssistantSalesAnswerView(scope, SourceJobStatus.RETRY_WAITING, retryAt, null));

        transactions.executeWithoutResult(status -> jobs.update(jobs.findById(SOURCE_JOB).orElseThrow().claim(WORKER, retryAt, LEASE)));
        assertThat(assistant.readAnswer(REQUESTER, prepared)).isEqualTo(new AssistantSalesAnswerView(scope, SourceJobStatus.RUNNING, null, null));

        transactions.executeWithoutResult(status -> jobs.update(jobs.findById(SOURCE_JOB).orElseThrow().succeed(POINTER, retryAt)));
        var evidence = assistant.read(REQUESTER, prepared);

        assertThat(evidence.status()).isEqualTo(AVAILABLE);
        assertThat(evidence.source()).isEqualTo(new Source(SOURCE_JOB, REPORT, NOW, "v2"));
        assertThat(evidence.dailyNetSales()).containsExactly(new Day(DAY, 0L));
        assertThat(evidence.periodNetSales()).isZero();
        assertThat(assistant.readAnswer(REQUESTER, prepared)).isEqualTo(new AssistantSalesAnswerView(scope, SourceJobStatus.SUCCEEDED, null, evidence));
        assertThat(assistant.read(REQUESTER, assistant.prepare(REQUESTER, question(OTHER_TYPE_JOB))).status()).isEqualTo(SOURCE_JOB_MISSING);
        assertThat(assistant.read(REQUESTER, assistant.prepare(REQUESTER, question(QUEUED_JOB))).status()).isEqualTo(SOURCE_JOB_MISSING);
        assertThat(assistant.read(REQUESTER, assistant.prepare(REQUESTER, question(WRONG_LINK_JOB))).status()).isEqualTo(SOURCE_REPORT_UNVERIFIED);
        assertThat(jobRows.count()).isEqualTo(4);
        assertThat(reportRows.count()).isEqualTo(2);
        assertThat(jobRows.findByTypeAndActiveDedupKey(request.type(), request.dedupKey())).isEmpty();
        assertThat(events.stream(JobFinishedEvent.class)).isEmpty();
    }

    private static SalesReport report(long id, long netAmount, Instant generatedAt) {
        return new SalesReport(id, SalesReportPeriod.containing(DAILY, DAY), SalesReport.Source.REQUESTED, SOURCE_JOB, "v2", """
            {"periodType":"DAILY","startDate":"2026-11-30","endDate":"2026-11-30","zone":"Asia/Seoul","currencies":[
              {"currency":"KRW","totals":{"netAmount":%d},"dailyNetSales":[{"date":"2026-11-30","netAmount":%d}]}]}
            """.formatted(netAmount, netAmount), generatedAt);
    }

    private static Job queued(long id, String type) {
        return Job.register(id, type, "{}", null, 99L, 0, NOW, 2);
    }

    private static Job succeeded(long id, String type) {
        return queued(id, type).claim(WORKER, NOW, LEASE).succeed(POINTER, NOW);
    }

    private static Question question(long sourceJobId) {
        return new Question(DAILY, DAY, KRW, sourceJobId, new UUID(0L, sourceJobId));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {

        @Bean
        Clock assistantClock() {
            return Clock.fixed(NOW, ZONE);
        }

        @Bean
        SalesReportProperties salesReportProperties() {
            return new SalesReportProperties(false, ZONE, null, false);
        }

        @Bean
        JsonMapper assistantJson() {
            return JsonMapper.builder().build();
        }
    }
}
