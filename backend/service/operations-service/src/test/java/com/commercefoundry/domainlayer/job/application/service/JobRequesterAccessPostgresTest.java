package com.commercefoundry.domainlayer.job.application.service;

import static com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess.ASSISTANT_SALES_QUESTION;
import static com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess.REORDER_EXPLANATION;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.handler;
import static com.commercefoundry.domainlayer.job.support.JobFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.job.adapter.in.admin.dto.item.JobAdminItem;
import com.commercefoundry.domainlayer.job.adapter.in.admin.presenter.JobAdminPresenter;
import com.commercefoundry.domainlayer.job.adapter.in.admin.presenter.JobResultDownloadPresenter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.JobRepositoryAdapter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.JobRepository;
import com.commercefoundry.domainlayer.job.application.command.JobAdminSearchCommand;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.mapper.JobMapperImpl;
import com.commercefoundry.domainlayer.job.application.model.JobStatusFilter;
import com.commercefoundry.domainlayer.job.application.port.in.JobAdminUseCase;
import com.commercefoundry.domainlayer.job.application.port.in.JobResultDownloadUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobDispatchPort;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.port.out.JobResultAuditPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobAdminAuditProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobQueryProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultAuditProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultDownloadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobFinishedEvent;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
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

/** 실제 PostgreSQL에서 페이지와 총건수, 관리 트랜잭션의 소유자 판정과 부수 효과를 검증한다. */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=operations",
    "spring.cloud.discovery.enabled=false",
    "eureka.client.enabled=false"
})
@Import({
    QuerydslConfigurer.class, OperationsServiceFeaturesConfig.class, JobRepositoryAdapter.class, JobMapperImpl.class,
    JobAdminFacade.class, JobAdminPresenter.class, JobQueryProcessor.class, JobHandlerProcessor.class, JobRunProcessor.class,
    JobAdminAuditProcessor.class, JobResultDownloadFacade.class, JobResultDownloadPresenter.class, JobResultAuditProcessor.class,
    JobRequesterAccessPostgresTest.Fixtures.class
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@RecordApplicationEvents
@ExtendWith(OutputCaptureExtension.class)
class JobRequesterAccessPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final long REQUESTER = 7L;
    private static final long OTHER = 9L;
    private static final String REPORT = "REPORT";
    private static final Set<AdminPermission> BOTH_TYPES = Set.of(AdminPermission.REPORT_READ, AdminPermission.INVENTORY_READ);

    @Autowired private JobAdminUseCase admin;
    @Autowired private JobResultDownloadUseCase download;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobRepository entities;
    @Autowired private TransactionTemplate transaction;
    @Autowired private ApplicationEvents events;
    @MockitoBean private JobDispatchPort dispatch;
    @MockitoBean private JobResultFileProcessor files;
    @MockitoBean private JobResultDownloadProcessor signing;
    @MockitoBean private JobResultAuditPort downloadAudit;
    @MockitoBean private SalesReportStoreProcessor salesReportStore;

    @AfterEach
    void cleanUp() {
        entities.deleteAllInBatch();
    }

    @Test
    void ownerFilterPrecedesPaginationAndTotalForMixedTypesAndStatus() {
        insert(1, REPORT, OTHER);
        insert(2, REORDER_EXPLANATION, REQUESTER);
        insert(3, REORDER_EXPLANATION, OTHER);
        insert(4, REORDER_EXPLANATION, null);
        insert(5, REORDER_EXPLANATION, REQUESTER);
        insert(6, REPORT, null);
        transitionToRunning(5);

        var first = admin.getJobs(new JobAdminSearchCommand(null, null, 0, 2), REQUESTER, BOTH_TYPES);
        var second = admin.getJobs(new JobAdminSearchCommand(null, null, 1, 2), REQUESTER, BOTH_TYPES);
        var beyond = admin.getJobs(new JobAdminSearchCommand(null, null, 2, 2), REQUESTER, BOTH_TYPES);
        assertThat(first.contents()).extracting(JobAdminItem::jobId).containsExactly("6", "5");
        assertThat(second.contents()).extracting(JobAdminItem::jobId).containsExactly("2", "1");
        assertThat(beyond.contents()).isEmpty();
        assertThat(beyond.totalElements()).isEqualTo(4);
        assertThat(first.totalElements()).isEqualTo(4);
        assertThat(first.totalPages()).isEqualTo(2);

        var queued = admin.getJobs(new JobAdminSearchCommand(JobStatusFilter.QUEUED, REORDER_EXPLANATION, 0, 1), REQUESTER, BOTH_TYPES);
        assertThat(queued.contents()).extracting(JobAdminItem::jobId).containsExactly("2");
        assertThat(queued.totalElements()).isOne();

        var other = admin.getJobs(new JobAdminSearchCommand(null, REORDER_EXPLANATION, 0, 1), OTHER, BOTH_TYPES);
        assertThat(other.contents()).extracting(JobAdminItem::jobId).containsExactly("3");
        assertThat(other.totalElements()).isOne();
    }

    @Test
    void detailRetainsTypePermissionsWithExplanationHandlerOff() {
        insert(10, REORDER_EXPLANATION, REQUESTER);
        insert(11, REORDER_EXPLANATION, null);
        insert(12, REPORT, OTHER);
        transitionToRunning(10);
        transaction.executeWithoutResult(ignored -> jobs.update(jobs.findById(10).orElseThrow().succeed("{}", NOW)));

        var completed = admin.getJob(10, REQUESTER, BOTH_TYPES);
        assertThat(completed.jobId()).isEqualTo("10");
        assertThat(completed.status().code()).isEqualTo("SUCCEEDED");
        assertThat(admin.getJob(12, REQUESTER, BOTH_TYPES).jobId()).isEqualTo("12");
        assertError(() -> admin.getJob(10, OTHER, BOTH_TYPES), JobErrorCode.NOT_FOUND_JOB);
        assertError(() -> admin.getJob(11, REQUESTER, BOTH_TYPES), JobErrorCode.NOT_FOUND_JOB);
        assertError(() -> admin.getJob(99, REQUESTER, BOTH_TYPES), JobErrorCode.NOT_FOUND_JOB);

        var reportOnly = Set.of(AdminPermission.REPORT_READ);
        assertError(() -> admin.getJob(10, REQUESTER, reportOnly), JobErrorCode.NOT_FOUND_JOB);
        var page = admin.getJobs(new JobAdminSearchCommand(null, REORDER_EXPLANATION, 0, 2), REQUESTER, reportOnly);
        assertThat(page.totalElements()).isZero();
        assertThat(jobs.findById(10)).hasValueSatisfying(job -> assertThat(job.requestedByMemberId()).isEqualTo(REQUESTER));
        assertThat(jobs.findById(11)).hasValueSatisfying(job -> assertThat(job.requestedByMemberId()).isNull());
    }

    @Test
    void assistantQuestionRequiresOwnershipAndReportReadForListAndDetail() {
        insert(13, ASSISTANT_SALES_QUESTION, REQUESTER);
        insert(14, ASSISTANT_SALES_QUESTION, OTHER);
        insert(15, ASSISTANT_SALES_QUESTION, null);
        insert(16, ASSISTANT_SALES_QUESTION, REQUESTER);
        transitionToRunning(16);

        var reportRead = Set.of(AdminPermission.REPORT_READ);
        var page = admin.getJobs(new JobAdminSearchCommand(null, ASSISTANT_SALES_QUESTION, 0, 1), REQUESTER, reportRead);
        assertThat(page.contents()).extracting(JobAdminItem::jobId).containsExactly("16");
        assertThat(page.totalElements()).isEqualTo(2);
        var queued = admin.getJobs(new JobAdminSearchCommand(JobStatusFilter.QUEUED, ASSISTANT_SALES_QUESTION, 0, 1), REQUESTER, reportRead);
        assertThat(queued.contents()).extracting(JobAdminItem::jobId).containsExactly("13");
        assertThat(queued.totalElements()).isOne();

        assertThat(admin.getJob(13, REQUESTER, reportRead).jobId()).isEqualTo("13");
        assertError(() -> admin.getJob(13, OTHER, reportRead), JobErrorCode.NOT_FOUND_JOB);
        assertError(() -> admin.getJob(15, REQUESTER, reportRead), JobErrorCode.NOT_FOUND_JOB);
        var otherPermission = Set.of(AdminPermission.INVENTORY_READ);
        assertError(() -> admin.getJob(13, REQUESTER, otherPermission), JobErrorCode.NOT_FOUND_JOB);
        assertError(() -> download.download(13, REQUESTER, otherPermission), JobErrorCode.NOT_FOUND_JOB);
        verifyNoInteractions(files, signing);
        var hidden = admin.getJobs(new JobAdminSearchCommand(null, ASSISTANT_SALES_QUESTION, 0, 2), REQUESTER, otherPermission);
        assertThat(hidden.totalElements()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {REORDER_EXPLANATION, ASSISTANT_SALES_QUESTION})
    void unauthorizedCancelHasNoStateChangeOrEventAndKeepsAudit(String type, CapturedOutput output) {
        insert(20, type, REQUESTER);
        insert(21, type, null);
        insert(22, type, REQUESTER);
        insert(23, type, REQUESTER);
        insert(24, REPORT, OTHER);
        transitionToRunning(22);
        transitionToRunning(23);
        transaction.executeWithoutResult(ignored -> jobs.update(jobs.findById(23).orElseThrow().succeed("{}", NOW)));

        var queued = jobs.findById(20).orElseThrow();
        var running = jobs.findById(22).orElseThrow();
        var finished = jobs.findById(23).orElseThrow();
        assertError(() -> admin.cancel(20, OTHER), JobErrorCode.NOT_FOUND_JOB);
        assertError(() -> admin.cancel(21, OTHER), JobErrorCode.NOT_FOUND_JOB);
        assertError(() -> admin.cancel(22, OTHER), JobErrorCode.NOT_FOUND_JOB);
        assertError(() -> admin.cancel(23, OTHER), JobErrorCode.NOT_FOUND_JOB);
        assertError(() -> admin.cancel(99, OTHER), JobErrorCode.NOT_FOUND_JOB);
        assertError(() -> admin.cancel(23, REQUESTER), JobErrorCode.JOB_ALREADY_FINISHED);
        assertThat(jobs.findById(20)).contains(queued);
        assertThat(jobs.findById(22)).contains(running);
        assertThat(jobs.findById(23)).contains(finished);
        assertThat(jobs.findById(21)).hasValueSatisfying(job -> assertThat(job.status()).isEqualTo(JobStatus.QUEUED));
        assertThat(events.stream(JobFinishedEvent.class)).isEmpty();

        assertThat(admin.cancel(20, REQUESTER).status().code()).isEqualTo("CANCELLED");
        assertThat(jobs.findById(20)).hasValueSatisfying(job -> assertThat(job.status()).isEqualTo(JobStatus.CANCELLED));
        assertThat(admin.cancel(22, REQUESTER).status().code()).isEqualTo("RUNNING");
        assertThat(jobs.findById(22)).hasValueSatisfying(job -> assertThat(job.cancelRequestedByMemberId()).isEqualTo(REQUESTER));
        assertThat(admin.cancel(24, REQUESTER).status().code()).isEqualTo("CANCELLED");
        assertThat(events.stream(JobFinishedEvent.class).map(JobFinishedEvent::jobId)).containsExactly(20L, 24L);
        assertThat(output).contains("action=JOB_CANCEL actorMemberId=9 target=job:20 result=FAILURE", "action=JOB_CANCEL actorMemberId=9 target=job:99 result=FAILURE",
            "action=JOB_CANCEL actorMemberId=7 target=job:20 result=SUCCESS", "action=JOB_CANCEL actorMemberId=7 target=job:24 result=SUCCESS");
    }

    @ParameterizedTest
    @ValueSource(strings = {REORDER_EXPLANATION, ASSISTANT_SALES_QUESTION})
    void resultDownloadDeniesOtherAndNullOwnersBeforeFileAccess(String type) {
        insert(30, type, REQUESTER);
        insert(31, type, null);

        assertError(() -> download.download(30, OTHER, BOTH_TYPES), JobErrorCode.NOT_FOUND_JOB);
        assertError(() -> download.download(31, OTHER, BOTH_TYPES), JobErrorCode.NOT_FOUND_JOB);
        assertError(() -> download.download(99, OTHER, BOTH_TYPES), JobErrorCode.NOT_FOUND_JOB);
        verifyNoInteractions(files, signing);
        verify(downloadAudit).downloaded(OTHER, 30, false);
        verify(downloadAudit).downloaded(OTHER, 31, false);
        verify(downloadAudit).downloaded(OTHER, 99, false);
    }

    private void insert(long id, String type, Long requester) {
        transaction.executeWithoutResult(ignored -> jobs.insert(Job.register(id, type, "{}", null, requester, 0, NOW, 3)));
    }

    private void transitionToRunning(long id) {
        transaction.executeWithoutResult(ignored -> jobs.update(jobs.findById(id).orElseThrow().claim("test-worker", NOW, Duration.ofMinutes(1))));
    }

    private static void assertError(Runnable request, JobErrorCode expected) {
        assertThatThrownBy(request::run)
            .isInstanceOfSatisfying(JobException.class, error -> assertThat(error.getErrorCode()).isEqualTo(expected));
    }

    @TestConfiguration
    static class Fixtures {

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        JobProperties jobProperties() {
            return properties();
        }

        @Bean
        JobHandler reportHandler() {
            return handler(REPORT);
        }

        @Bean
        JobHandler assistantQuestionHandler() {
            return handler(ASSISTANT_SALES_QUESTION);
        }

    }
}
