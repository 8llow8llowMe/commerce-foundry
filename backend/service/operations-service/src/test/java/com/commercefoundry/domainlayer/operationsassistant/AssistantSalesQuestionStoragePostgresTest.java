package com.commercefoundry.domainlayer.operationsassistant;

import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.AVAILABLE;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.PARTIAL;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_JOB_MISSING;
import static com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Status.SOURCE_REPORT_UNVERIFIED;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.DAILY;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.WEEKLY;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.OperationsAdminAuditProcessor;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.JobRepositoryAdapter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.entity.JobEntity;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.JobRepository;
import com.commercefoundry.domainlayer.job.application.mapper.JobMapperImpl;
import com.commercefoundry.domainlayer.job.application.port.out.JobDispatchPort;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobConcurrentRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobFinishedEvent;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.domain.model.RetryPolicy;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter.AssistantSalesQuestionAdminPresenter;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.Scope;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView.SourceJobStatus;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Day;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence.Source;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionResultView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesSubmissionView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesSubmissionView.Status;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.Question;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionSourceFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesSnapshotProcessor;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.SalesReportRepositoryAdapter;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesReportEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesReportRepository;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.global.properties.OperationsAssistantProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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
@Import({OperationsServiceFeaturesConfig.class, JobRepositoryAdapter.class, JobMapperImpl.class, JobContextReadProcessor.class, JobRegistrationProcessor.class,
    JobConcurrentRegistrationProcessor.class,
    SalesReportRepositoryAdapter.class, SalesReportStoreProcessor.class, AssistantSalesQuestionFacade.class, AssistantSalesQuestionSourceFacade.class, AssistantSalesSnapshotProcessor.class,
    AssistantSalesQuestionAdminPresenter.class, AssistantSalesQuestionStoragePostgresTest.Fixtures.class})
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
    private static final long SUBMISSION_SOURCE_JOB = 505L;
    private static final long SUBMISSION_JOB = 701L;
    private static final long RESULT_QUESTION_JOB = 702L;
    private static final long RESULT_SOURCE_JOB = 506L;
    private static final long PARTIAL_REPORT = 603L;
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
    @MockitoBean private JobDispatchPort dispatch;
    @MockitoBean private JobHandlerProcessor handlers;
    @MockitoBean private SnowflakeIdGenerator ids;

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

    @Test
    void reviewsOnlyCommittedActiveRowsWithoutCreatingOrDispatchingAJob() {
        long rowsBefore = jobRows.count();
        var prepared = assistant.prepare(REQUESTER, question(SUBMISSION_SOURCE_JOB));
        var request = assistant.toJobRequest(REQUESTER, prepared);
        var awaitingPolicy = new AssistantSalesSubmissionView(Status.AWAITING_REGISTRATION_POLICY, null);
        var sourceScope = new Scope("DAILY", DAY, DAY, ZONE.getId(), KRW, SUBMISSION_SOURCE_JOB);
        var queuedSource = new AssistantSalesAnswerView(sourceScope, SourceJobStatus.QUEUED, null, null);

        try {
            transactions.executeWithoutResult(status -> jobs.insert(queued(SUBMISSION_SOURCE_JOB, REPORT_TYPE)));
            assertThat(assistant.readAnswer(REQUESTER, prepared)).isEqualTo(queuedSource);
            assertThat(assistant.reviewSubmission(REQUESTER, prepared)).isEqualTo(awaitingPolicy);

            transactions.executeWithoutResult(status -> {
                jobs.insert(Job.register(SUBMISSION_JOB, request.type(), request.payloadJson(), request.dedupKey(), request.requestedByMemberId(), 0, NOW, 1));
                assertThat(assistant.reviewSubmission(REQUESTER, prepared)).isEqualTo(awaitingPolicy);
            });
            var same = new AssistantSalesSubmissionView(Status.SAME_ACTIVE_REQUEST, SUBMISSION_JOB);
            assertThat(assistant.reviewSubmission(REQUESTER, prepared)).isEqualTo(same);
            assertThat(assistant.readAnswer(REQUESTER, prepared)).isEqualTo(queuedSource);

            var changed = assistant.prepare(REQUESTER, new Question(DAILY, DAY, USD, SUBMISSION_SOURCE_JOB, new UUID(0L, SUBMISSION_SOURCE_JOB)));
            assertThat(assistant.reviewSubmission(REQUESTER, changed)).isEqualTo(new AssistantSalesSubmissionView(Status.REQUEST_CONFLICT, null));

            transactions.executeWithoutResult(status -> jobs.update(jobs.findById(SUBMISSION_JOB).orElseThrow().claim(WORKER, NOW, LEASE)));
            assertThat(assistant.reviewSubmission(REQUESTER, prepared)).isEqualTo(same);
            transactions.executeWithoutResult(status -> jobs.update(jobs.findById(SUBMISSION_JOB).orElseThrow().cancel(NOW)));

            assertThat(assistant.reviewSubmission(REQUESTER, prepared)).isEqualTo(awaitingPolicy);
            assertThat(jobRows.findById(SUBMISSION_JOB)).hasValueSatisfying(row -> assertThat(row.getStatus()).isEqualTo(JobStatus.CANCELLED));
            assertThat(jobRows.count()).isEqualTo(rowsBefore + 2);
            assertThat(events.stream(JobFinishedEvent.class)).isEmpty();
            verifyNoInteractions(dispatch, handlers, ids);
        } finally {
            jobRows.deleteAllById(List.of(SUBMISSION_JOB, SUBMISSION_SOURCE_JOB));
        }
    }

    @Test
    void readsCommittedQuestionAndSourceResultsAsTheCurrentRequesterAfterTheActiveKeyIsReleased() {
        long jobsBefore = jobRows.count();
        long reportsBefore = reportRows.count();
        LocalDate sunday = DAY.minusDays(1);
        var prepared = assistant.prepare(REQUESTER, new Question(WEEKLY, sunday, KRW, RESULT_SOURCE_JOB, new UUID(0L, RESULT_QUESTION_JOB)));
        var request = assistant.toJobRequest(REQUESTER, prepared);
        var queued = new AssistantSalesQuestionResultView(AssistantSalesQuestionResultView.Status.QUEUED, null, null);
        var running = new AssistantSalesQuestionResultView(AssistantSalesQuestionResultView.Status.RUNNING, null, null);
        var formerRequester = new MemberPrincipal(REQUESTER.memberId(), MemberRole.STAFF, "synthetic-demoted-token", NOW);
        var otherRequester = new MemberPrincipal(99L, MemberRole.OWNER, "synthetic-other-token", NOW);
        var expectedScope = new Scope("WEEKLY", sunday.minusDays(6), sunday, ZONE.getId(), KRW, RESULT_SOURCE_JOB);

        try {
            transactions.executeWithoutResult(status -> {
                jobs.insert(Job.register(RESULT_QUESTION_JOB, request.type(), request.payloadJson(), request.dedupKey(),
                    request.requestedByMemberId(), 0, NOW, 2));
                jobs.insert(queued(RESULT_SOURCE_JOB, REPORT_TYPE));
                assertThat(assistant.readResult(REQUESTER, RESULT_QUESTION_JOB)).isEmpty();
            });
            assertThat(assistant.readResult(REQUESTER, RESULT_QUESTION_JOB)).contains(queued);
            var question = jobRows.findById(RESULT_QUESTION_JOB).orElseThrow();
            assertThat(question.getStatus()).isEqualTo(JobStatus.QUEUED);

            transactions.executeWithoutResult(status -> jobs.update(jobs.findById(RESULT_QUESTION_JOB).orElseThrow().claim(WORKER, NOW, LEASE)));
            assertThat(assistant.readResult(REQUESTER, RESULT_QUESTION_JOB)).contains(running);
            assertThatThrownBy(() -> assistant.readResult(formerRequester, RESULT_QUESTION_JOB)).isInstanceOf(AccessDeniedException.class);

            transactions.executeWithoutResult(status -> {
                jobs.update(jobs.findById(RESULT_QUESTION_JOB).orElseThrow().succeed(null, NOW));
                assertThat(assistant.readResult(REQUESTER, RESULT_QUESTION_JOB)).contains(running);
            });
            assertThat(jobRows.findByTypeAndActiveDedupKey(request.type(), request.dedupKey())).isEmpty();
            assertThat(assistant.readResult(otherRequester, RESULT_QUESTION_JOB)).isEmpty();
            assertThat(assistant.readResult(REQUESTER, RESULT_QUESTION_JOB)).contains(new AssistantSalesQuestionResultView(
                AssistantSalesQuestionResultView.Status.SUCCEEDED, null, new AssistantSalesAnswerView(expectedScope, SourceJobStatus.QUEUED, null, null)));

            transactions.executeWithoutResult(status -> {
                reports.save(new SalesReport(PARTIAL_REPORT, prepared.period(), SalesReport.Source.REQUESTED, RESULT_SOURCE_JOB, "v2", """
                    {"periodType":"WEEKLY","startDate":"2026-11-23","endDate":"2026-11-29","zone":"Asia/Seoul","currencies":[
                      {"currency":"KRW","totals":{"netAmount":0},"dailyNetSales":[{"date":"2026-11-29","netAmount":0}]}]}
                    """, NOW), false);
                var source = jobs.update(jobs.findById(RESULT_SOURCE_JOB).orElseThrow().claim(WORKER, NOW, LEASE));
                jobs.update(source.succeed("{\"reportId\":\"603\"}", NOW));
                assertThat(assistant.readResult(REQUESTER, RESULT_QUESTION_JOB).orElseThrow().source())
                    .isEqualTo(new AssistantSalesAnswerView(expectedScope, SourceJobStatus.QUEUED, null, null));
            });
            var answer = assistant.readResult(REQUESTER, RESULT_QUESTION_JOB).orElseThrow().source();
            assertThat(answer.sourceJobStatus()).isEqualTo(SourceJobStatus.SUCCEEDED);
            assertThat(answer.scope()).isEqualTo(expectedScope);
            assertThat(answer.evidence().status()).isEqualTo(PARTIAL);
            assertThat(answer.evidence().source()).isEqualTo(new Source(RESULT_SOURCE_JOB, PARTIAL_REPORT, NOW, "v2"));
            assertThat(answer.evidence().dailyNetSales()).containsExactly(new Day(sunday, 0L));
            assertThat(answer.evidence().periodNetSales()).isNull();
            assertThat(jobRows.count()).isEqualTo(jobsBefore + 2);
            assertThat(reportRows.count()).isEqualTo(reportsBefore + 1);
            assertThat(events.stream(JobFinishedEvent.class)).isEmpty();
            verifyNoInteractions(dispatch, handlers, ids);
        } finally {
            reportRows.deleteAllByIdInBatch(List.of(PARTIAL_REPORT));
            jobRows.deleteAllById(List.of(RESULT_QUESTION_JOB, RESULT_SOURCE_JOB));
        }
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
        OperationsAssistantProperties operationsAssistantProperties() {
            return new OperationsAssistantProperties(false);
        }

        @Bean
        OperationsAdminAuditProcessor operationsAdminAuditProcessor() {
            return new OperationsAdminAuditProcessor();
        }

        @Bean
        JsonMapper assistantJson() {
            return JsonMapper.builder().build();
        }
    }
}
