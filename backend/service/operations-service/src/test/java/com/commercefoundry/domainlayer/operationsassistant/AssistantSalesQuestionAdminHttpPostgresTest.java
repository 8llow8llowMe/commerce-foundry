package com.commercefoundry.domainlayer.operationsassistant;

import static com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.JOB_TYPE;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.DAILY;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.WEEKLY;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.command.JobAdminSearchCommand;
import com.commercefoundry.domainlayer.job.application.port.in.JobAdminUseCase;
import com.commercefoundry.domainlayer.job.application.port.in.JobResultDownloadUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.RetryPolicy;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.Question;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantSalesQuestionJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '500ms'",
    "operations.jobs.lease-sweep.initial-delay=1h",
    // 접수 플래그(operations.assistant.question-submission-enabled)는 기본 OFF 그대로다 — 처리기는 등록돼 있어도 공개 POST 는 503 이어야 한다
    "operations.jobs.worker.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
class AssistantSalesQuestionAdminHttpPostgresTest {

    private static final String COLLECTION_PATH = "/api/v1/admin/assistant/questions";
    private static final String PATH = COLLECTION_PATH + "/";
    private static final long QUESTION = 9007199254740993L;
    private static final long SOURCE = QUESTION + 1;
    private static final long REPORT = QUESTION + 2;
    private static final long MEMBER = 71L;
    private static final long OTHER = 99L;
    private static final Instant NOW = Instant.parse("2020-01-13T12:00:00Z");
    private static final LocalDate FINAL_DAY = LocalDate.of(2020, 1, 12);
    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final RetryPolicy RETRY = new RetryPolicy(Duration.ofSeconds(30), 2, LEASE, 0);
    private static final String WORKER = "synthetic-private-worker";

    @Container
    @ServiceConnection
    private static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @LocalServerPort private int port;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobHandlerProcessor handlers;
    @Autowired private JobAdminUseCase jobAdmin;
    @Autowired private JobResultDownloadUseCase download;
    @Autowired private AssistantSalesQuestionFacade assistant;
    @Autowired private SalesReportStoreProcessor reports;
    @Autowired private TransactionTemplate transactions;
    @Autowired private DataSource dataSource;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper mapper;

    @AfterEach
    void removeFixtures() {
        jdbc.update("delete from operations.sales_report where id = ?", REPORT);
        jdbc.update("delete from operations.job where id in (?, ?)", QUESTION, SOURCE);
    }

    /**
     * 배포 구성은 처리기를 등록하지만 접수 플래그가 꺼져 있다. 공개 POST 는 같은 키 · 새 키 모두 작업 행 · outbox 없이 503 이고,
     * 이미 있는 질문 행은 등록된 처리기 덕에 공용 작업 목록 · 상세에서 요청자에게만 보인다. 처리기가 없는 인스턴스의 거절(UNKNOWN_JOB_TYPE)은
     * {@code AssistantSalesQuestionFacadeTest} · {@code JobWorkerFacadeTest} · {@code AssistantSalesQuestionAdminControllerTest} 가 본다.
     */
    @Test
    void closedSubmissionRejectsPostWithoutJobOrOutboxWritesWhileTheRegisteredHandlerShowsOnlyTheRequestersQuestion() throws Exception {
        var requester = new MemberPrincipal(MEMBER, MemberRole.MANAGER, "synthetic-requester", NOW);
        var prepared = assistant.prepare(requester, new Question(DAILY, FINAL_DAY, KRW, SOURCE, new UUID(0L, 1L)));
        var request = assistant.toJobRequest(requester, prepared);
        var existing = Job.register(QUESTION, request.type(), request.payloadJson(), request.dedupKey(), request.requestedByMemberId(), 0, NOW, 2);
        insert(existing);

        assertThat(handlers.find(JOB_TYPE)).hasValueSatisfying(registered -> {
            assertThat(registered.handler()).isInstanceOf(AssistantSalesQuestionJobProcessor.class);
            assertThat(registered.permission()).isEqualTo(AdminPermission.REPORT_READ);
        });
        long jobCount = jdbc.queryForObject("select count(*) from operations.job", Long.class);
        long outboxCount = jdbc.queryForObject("select count(*) from operations.outbox", Long.class);
        var permissions = Set.of(AdminPermission.REPORT_READ);
        var page = jobAdmin.getJobs(new JobAdminSearchCommand(null, JOB_TYPE, 0, 1), MEMBER, permissions);
        assertThat(page.totalElements()).isOne();
        assertThat(page.contents()).singleElement().satisfies(item -> {
            assertThat(item.jobId()).isEqualTo(Long.toString(QUESTION));
            assertThat(item.typeName()).isEqualTo("매출 질문 확인");
        });
        assertThat(jobAdmin.getJob(QUESTION, MEMBER, permissions).typeName()).isEqualTo("매출 질문 확인");
        var foreign = jobAdmin.getJobs(new JobAdminSearchCommand(null, JOB_TYPE, 0, 1), OTHER, permissions);
        assertThat(foreign.contents()).isEmpty();
        assertThat(foreign.totalElements()).isZero();
        assertThatThrownBy(() -> jobAdmin.getJob(QUESTION, OTHER, permissions)).isInstanceOfSatisfying(JobException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(JobErrorCode.NOT_FOUND_JOB));
        assertThatThrownBy(() -> jobAdmin.getJob(QUESTION, MEMBER, Set.of(AdminPermission.INVENTORY_READ))).isInstanceOfSatisfying(JobException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(JobErrorCode.NOT_FOUND_JOB));
        assertThatThrownBy(() -> download.download(QUESTION, OTHER, permissions)).isInstanceOfSatisfying(JobException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(JobErrorCode.NOT_FOUND_JOB));
        assertThat(read(QUESTION, MemberRole.MANAGER, MEMBER).at("/dataBody/status/code").asString()).isEqualTo("QUEUED");

        var token = TestTokens.issuer(Instant.now()).issueAccessToken(MEMBER, MemberRole.MANAGER);
        String body = "{\"periodType\":\"DAILY\",\"date\":\"%s\",\"currency\":\"KRW\",\"sourceSalesReportJobId\":\"%d\"}".formatted(FINAL_DAY, SOURCE);
        for (UUID key : new UUID[] {new UUID(0L, 3L), new UUID(0L, 1L)}) {
            var post = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + COLLECTION_PATH))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token.tokenValue())
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", key.toString())
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
            try (var client = HttpClient.newHttpClient()) {
                var response = client.send(post, HttpResponse.BodyHandlers.ofString());
                assertError(response, 503, "OPERATIONS_ASSISTANT_502");
                assertThat(response.body()).doesNotContain(JOB_TYPE, "JOB_002", Long.toString(QUESTION));
            }
        }

        assertThat(jdbc.queryForObject("select count(*) from operations.job", Long.class)).isEqualTo(jobCount);
        assertThat(jdbc.queryForObject("select count(*) from operations.outbox", Long.class)).isEqualTo(outboxCount);
        assertThat(jobs.findById(QUESTION)).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(existing.status());
            assertThat(job.attempt()).isZero();
            assertThat(job.workerId()).isNull();
        });
    }

    @Test
    void requiresCurrentReportPermissionAndConcealsTheQuestionFromOtherOperators() throws Exception {
        insert(question(SalesReportPeriod.containing(DAILY, FINAL_DAY)));
        insert(sourceJob());

        assertThat(read(QUESTION, MemberRole.MANAGER, MEMBER).at("/dataBody/status/code").asString()).isEqualTo("QUEUED");
        assertError(get(Long.toString(QUESTION), MemberRole.STAFF, MEMBER), 403, "SECURITY_005");
        assertError(get(Long.toString(QUESTION), MemberRole.CUSTOMER, MEMBER), 403, "SECURITY_005");
        assertError(get(Long.toString(QUESTION), null, MEMBER), 401, "SECURITY_001");

        var foreign = get(Long.toString(QUESTION), MemberRole.OWNER, OTHER);
        assertError(foreign, 404, "OPERATIONS_ASSISTANT_001");
        var missing = get(Long.toString(REPORT), MemberRole.OWNER, OTHER);
        var wrongKind = get(Long.toString(SOURCE), MemberRole.OWNER, OTHER);
        assertThat(foreign.body()).isEqualTo(missing.body()).isEqualTo(wrongKind.body());
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(wrongKind.statusCode()).isEqualTo(404);
        assertError(get("0", MemberRole.MANAGER, MEMBER), 400, "OPERATIONS_ASSISTANT_101");
        assertError(get("not-an-id", MemberRole.MANAGER, MEMBER), 400, "OPERATIONS_ASSISTANT_101");
        assertError(get("0", MemberRole.STAFF, MEMBER), 403, "SECURITY_005");
        assertError(get("not-an-id", MemberRole.STAFF, MEMBER), 403, "SECURITY_005");
    }

    @Test
    void returnsStringIdentifiersAndFullyConfirmedZeroThroughHttp() throws Exception {
        var period = SalesReportPeriod.containing(DAILY, FINAL_DAY);
        insert(completed(question(period), "{\"syntheticPrivateAnswer\":true}"));
        insert(completed(sourceJob(), "{\"reportId\":\"%d\"}".formatted(REPORT)));
        recordSnapshot(period);

        JsonNode response = read(QUESTION, MemberRole.MANAGER, MEMBER).get("dataBody");
        assertThat(response.get("questionId").isString()).isTrue();
        assertThat(response.get("questionId").asString()).isEqualTo(Long.toString(QUESTION));
        assertThat(response.at("/status/code").asString()).isEqualTo("SUCCEEDED");
        assertThat(response.get("retryScheduledAt").isNull()).isTrue();
        JsonNode source = response.get("source");
        assertThat(source.get("jobId").isString()).isTrue();
        assertThat(source.get("jobId").asString()).isEqualTo(Long.toString(SOURCE));
        assertThat(source.at("/status/code").asString()).isEqualTo("SUCCEEDED");
        assertThat(source.at("/periodType/code").asString()).isEqualTo("DAILY");
        assertThat(source.get("zone").asString()).isEqualTo("Asia/Seoul");
        JsonNode evidence = source.get("evidence");
        assertThat(evidence.get("reportId").isString()).isTrue();
        assertThat(evidence.get("reportId").asString()).isEqualTo(Long.toString(REPORT));
        assertThat(evidence.at("/status/code").asString()).isEqualTo("AVAILABLE");
        assertThat(evidence.at("/dailyNetSales/0/netSales/amount").isNumber()).isTrue();
        assertThat(evidence.at("/dailyNetSales/0/netSales/amount").longValue()).isZero();
        assertThat(evidence.at("/periodNetSales/amount").isNumber()).isTrue();
        assertThat(evidence.at("/periodNetSales/amount").longValue()).isZero();
        assertThat(evidence.at("/periodNetSales/currency").asString()).isEqualTo("KRW");
        assertThat(response.toString()).doesNotContain("syntheticPrivateAnswer", "payloadJson", "requestedByMemberId", WORKER);
    }

    @Test
    void keepsQuestionStateSeparateFromSourceStateAndPreservesPartialZero() throws Exception {
        var period = SalesReportPeriod.containing(WEEKLY, FINAL_DAY);
        insert(question(period));
        insert(sourceJob());

        JsonNode queued = read(QUESTION, MemberRole.ADMIN, MEMBER).get("dataBody");
        assertThat(queued.at("/status/code").asString()).isEqualTo("QUEUED");
        assertThat(queued.get("source").isNull()).isTrue();

        transactions.executeWithoutResult(status -> jobs.update(jobs.findById(QUESTION).orElseThrow().claim(WORKER, NOW, LEASE)));
        JsonNode running = read(QUESTION, MemberRole.ADMIN, MEMBER).get("dataBody");
        assertThat(running.at("/status/code").asString()).isEqualTo("RUNNING");
        assertThat(running.get("source").isNull()).isTrue();

        transactions.executeWithoutResult(status -> {
            jobs.update(jobs.findById(QUESTION).orElseThrow().succeed(null, NOW));
            var source = jobs.update(jobs.findById(SOURCE).orElseThrow().claim(WORKER, NOW, LEASE));
            jobs.update(source.fail("SYNTHETIC_RETRY", "synthetic-private-error", true, NOW, RETRY));
        });
        JsonNode waiting = read(QUESTION, MemberRole.ADMIN, MEMBER).get("dataBody");
        assertThat(waiting.at("/status/code").asString()).isEqualTo("SUCCEEDED");
        assertThat(waiting.at("/source/status/code").asString()).isEqualTo("RETRY_WAITING");
        assertThat(waiting.at("/source/retryScheduledAt").asString()).isEqualTo(NOW.plusSeconds(30).toString());
        assertThat(waiting.at("/source/evidence").isNull()).isTrue();
        assertThat(waiting.toString()).doesNotContain("SYNTHETIC_RETRY", "synthetic-private-error");

        recordSnapshot(period);
        transactions.executeWithoutResult(status -> {
            Instant retryAt = NOW.plusSeconds(30);
            var source = jobs.update(jobs.findById(SOURCE).orElseThrow().claim(WORKER, retryAt, LEASE));
            jobs.update(source.succeed("{\"reportId\":\"%d\"}".formatted(REPORT), retryAt));
        });
        JsonNode evidence = read(QUESTION, MemberRole.ADMIN, MEMBER).at("/dataBody/source/evidence");
        assertThat(evidence.at("/status/code").asString()).isEqualTo("PARTIAL");
        assertThat(evidence.get("dailyNetSales").size()).isOne();
        assertThat(evidence.at("/dailyNetSales/0/netSales/amount").isNumber()).isTrue();
        assertThat(evidence.at("/dailyNetSales/0/netSales/amount").longValue()).isZero();
        assertThat(evidence.get("periodNetSales").isNull()).isTrue();
    }

    @Test
    void distinguishesMissingEvidenceFromARealPostgresReadFailureAndRecovers() throws Exception {
        var period = SalesReportPeriod.containing(DAILY, FINAL_DAY);
        insert(completed(question(period), null));
        insert(completed(sourceJob(), "{\"reportId\":\"%d\"}".formatted(REPORT)));

        JsonNode unverified = read(QUESTION, MemberRole.MANAGER, MEMBER).at("/dataBody/source/evidence");
        assertThat(unverified.at("/status/code").asString()).isEqualTo("UNVERIFIED");
        assertThat(unverified.get("reportId").isNull()).isTrue();
        assertThat(unverified.get("dailyNetSales").isEmpty()).isTrue();
        assertThat(unverified.get("periodNetSales").isNull()).isTrue();

        recordSnapshot(period);
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute("lock table operations.sales_report in access exclusive mode");
                var response = get(Long.toString(QUESTION), MemberRole.MANAGER, MEMBER);
                assertError(response, 503, "OPERATIONS_ASSISTANT_501");
                assertThat(response.body()).doesNotContain("sales_report", "lock timeout", "SQLSTATE");

                // 요청자 판정은 장애 난 원천을 읽기 전에 끝난다.
                assertError(get(Long.toString(QUESTION), MemberRole.OWNER, OTHER), 404, "OPERATIONS_ASSISTANT_001");
                assertError(get(Long.toString(QUESTION), MemberRole.STAFF, MEMBER), 403, "SECURITY_005");
            } finally {
                connection.rollback();
            }
        }
        assertThat(read(QUESTION, MemberRole.MANAGER, MEMBER).at("/dataBody/source/evidence/status/code").asString()).isEqualTo("AVAILABLE");
    }

    @Test
    void omitsTheSavedReportWhenItsSourceExhaustsTheLastLease() throws Exception {
        var period = SalesReportPeriod.containing(DAILY, FINAL_DAY);
        insert(completed(question(period), null));
        insert(Job.register(SOURCE, "SALES_REPORT", "{}", null, OTHER, 0, NOW, 1).claim(WORKER, NOW, LEASE));
        recordSnapshot(period);

        JsonNode running = read(QUESTION, MemberRole.MANAGER, MEMBER).get("dataBody");
        assertThat(running.at("/status/code").asString()).isEqualTo("SUCCEEDED");
        assertThat(running.at("/source/status/code").asString()).isEqualTo("RUNNING");
        assertThat(running.at("/source/evidence").isNull()).isTrue();

        transactions.executeWithoutResult(status -> jobs.update(jobs.findById(SOURCE).orElseThrow().expireLease(NOW.plus(LEASE).plusSeconds(1))));

        JsonNode expired = read(QUESTION, MemberRole.MANAGER, MEMBER).get("dataBody");
        assertThat(expired.at("/status/code").asString()).isEqualTo("SUCCEEDED");
        assertThat(expired.at("/source/status/code").asString()).isEqualTo("LEASE_EXPIRED");
        assertThat(expired.at("/source/retryScheduledAt").isNull()).isTrue();
        assertThat(expired.at("/source/evidence").isNull()).isTrue();
        assertError(get(Long.toString(QUESTION), MemberRole.STAFF, MEMBER), 403, "SECURITY_005");
        assertError(get(Long.toString(QUESTION), MemberRole.OWNER, OTHER), 404, "OPERATIONS_ASSISTANT_001");
    }

    private void insert(Job job) {
        transactions.executeWithoutResult(status -> jobs.insert(job));
    }

    private static Job question(SalesReportPeriod period) {
        return Job.register(QUESTION, JOB_TYPE, """
            {"metric":"NET_SALES","periodType":"%s","startDate":"%s","endDate":"%s","zone":"Asia/Seoul","currency":"KRW","sourceSalesReportJobId":"%d"}
            """.formatted(period.type(), period.startDate(), period.endDate(), SOURCE), "synthetic-private-key", MEMBER, 0, NOW, 2);
    }

    private static Job sourceJob() {
        return Job.register(SOURCE, "SALES_REPORT", "{}", null, OTHER, 0, NOW, 2);
    }

    private static Job completed(Job job, String result) {
        return job.claim(WORKER, NOW, LEASE).succeed(result, NOW);
    }

    private void recordSnapshot(SalesReportPeriod period) {
        reports.save(new SalesReport(REPORT, period, SalesReport.Source.REQUESTED, SOURCE, "v2", """
            {"periodType":"%s","startDate":"%s","endDate":"%s","zone":"Asia/Seoul","currencies":[
              {"currency":"KRW","totals":{"netAmount":0},"dailyNetSales":[{"date":"%s","netAmount":0}]}]}
            """.formatted(period.type(), period.startDate(), period.endDate(), FINAL_DAY), NOW), false);
    }

    private JsonNode read(long id, MemberRole role, long memberId) throws Exception {
        var response = get(Long.toString(id), role, memberId);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        return mapper.readTree(response.body());
    }

    private HttpResponse<String> get(String id, MemberRole role, long memberId) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + PATH + id)).timeout(Duration.ofSeconds(10)).GET();
        if (role != null) {
            var token = TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role);
            request.header("Authorization", "Bearer " + token.tokenValue());
        }
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private void assertError(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Cache-Control").orElseThrow()).contains("no-store");
        assertThat(mapper.readTree(response.body()).at("/dataHeader/resultCode").asString()).isEqualTo(code);
        assertThat(mapper.readTree(response.body()).get("dataBody").isNull()).isTrue();
    }
}
