package com.commercefoundry.domainlayer.contributionmargin;

import static com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportRequestProcessor.TYPE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportSnapshot;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginCalculator;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Fee;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.FeeStatus;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Line;
import com.commercefoundry.domainlayer.job.adapter.out.event.JobDispatchEventAdapter;
import com.commercefoundry.domainlayer.job.application.info.JobDispatchResult;
import com.commercefoundry.domainlayer.job.application.port.in.JobWorkerUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "commerce.messaging.enabled=false",
    "operations.jobs.worker.enabled=true",
    "operations.jobs.planner.enabled=false",
    "ai.enabled=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ContributionMarginReportRequestPostgresTest {

    private static final String PATH = "/api/v1/admin/reports/contribution-margins";
    private static final String JOBS = "/api/v1/admin/jobs";
    private static final String FROM = "2026-05-01T00:00:00Z";
    private static final String TO = "2026-06-01T00:00:00Z";
    private static final long OWNER = 3621L;
    private static final long OTHER_ADMIN = 3622L;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private MockMvcTester mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobWorkerUseCase worker;
    @Autowired private EventEnvelopeCodec envelopes;
    @Autowired private SyntheticHandler execution;
    @Autowired private TransactionTemplate transactions;
    @MockitoSpyBean private JobDispatchEventAdapter dispatch;

    @Test
    void normalizesTheExact31DayWindowAndReusesOnlyTheSameActiveRequest() {
        String key = UUID.randomUUID().toString();
        var accepted = post(OWNER, MemberRole.OWNER, key.toUpperCase(Locale.ROOT), "2026-05-01T09:00:00+09:00", TO, "KRW");
        String jobId = acceptedId(accepted);
        assertThat(accepted).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store").hasHeader(HttpHeaders.LOCATION, JOBS + "/" + jobId);
        assertThat(accepted).bodyJson().extractingPath("$.dataBody.from").isEqualTo(FROM);
        assertThat(accepted).bodyJson().extractingPath("$.dataBody.to").isEqualTo(TO);
        assertThat(accepted).bodyJson().extractingPath("$.dataBody.currency").isEqualTo("KRW");

        assertThat(acceptedId(post(OWNER, MemberRole.OWNER, key, FROM, TO, "KRW"))).isEqualTo(jobId);
        assertError(post(OWNER, MemberRole.OWNER, key, FROM, TO, "USD"), 409, "CONTRIBUTION_MARGIN_002");
        assertError(post(OWNER, MemberRole.OWNER, key, "2026-05-02T00:00:00Z", TO, "KRW"), 409, "CONTRIBUTION_MARGIN_002");
        String otherId = acceptedId(post(OTHER_ADMIN, MemberRole.ADMIN, key, FROM, TO, "KRW"));
        assertThat(otherId).isNotEqualTo(jobId);

        assertThat(jobs.findById(Long.parseLong(jobId))).hasValueSatisfying(job -> {
            assertThat(job.requestedByMemberId()).isEqualTo(OWNER);
            assertThat(json.readTree(job.payloadJson())).isEqualTo(json.readTree("""
                {"version":1,"from":"2026-05-01T00:00:00Z","to":"2026-06-01T00:00:00Z","currency":"KRW"}
                """));
        });
        assertThat(signal(jobId).attempt()).isZero();
        assertThat(signal(otherId).type()).isEqualTo(TYPE);
        assertStatus(getJob(jobId, OTHER_ADMIN, MemberRole.ADMIN), "QUEUED");
        assertError(getJob(jobId, 3623L, MemberRole.MANAGER), 404, "JOB_001");
        assertThat(mvc.get().uri(JOBS).param("type", TYPE)
            .header(HttpHeaders.AUTHORIZATION, bearer(3623L, MemberRole.MANAGER)).exchange()).hasStatusOk()
            .bodyJson().extractingPath("$.dataBody.totalElements").isEqualTo(0);
    }

    @Test
    void rejectsInvalidPeriodsAndLackOfPermissionWithoutWriting() {
        int before = jobCount();
        String key = UUID.randomUUID().toString();
        assertError(post(OWNER, MemberRole.MANAGER, key, FROM, TO, null), 403, "SECURITY_005");
        assertError(post(OWNER, MemberRole.STAFF, key, FROM, TO, null), 403, "SECURITY_005");
        assertThat(mvc.post().uri(PATH).param("from", FROM).param("to", TO).header("Idempotency-Key", key).exchange()).hasStatus(401);
        assertError(post(OWNER, MemberRole.OWNER, key, TO, FROM, null), 400, "CONTRIBUTION_MARGIN_001");
        assertError(post(OWNER, MemberRole.OWNER, key, FROM, FROM, null), 400, "CONTRIBUTION_MARGIN_001");
        assertError(post(OWNER, MemberRole.OWNER, key, FROM, "2026-06-01T00:00:00.000001Z", null), 400, "CONTRIBUTION_MARGIN_001");
        assertError(post(OWNER, MemberRole.OWNER, key, "2026-05-01T00:00:00.000000001Z", TO, null), 400, "CONTRIBUTION_MARGIN_001");
        assertError(post(OWNER, MemberRole.OWNER, key, "1969-12-31T00:00:00Z", "1970-01-01T00:00:00Z", null), 400, "CONTRIBUTION_MARGIN_001");
        String now = Instant.now().truncatedTo(ChronoUnit.MICROS).toString();
        String tomorrow = Instant.parse(now).plus(Duration.ofDays(1)).toString();
        assertError(post(OWNER, MemberRole.OWNER, key, now, tomorrow, null), 400, "CONTRIBUTION_MARGIN_001");
        assertError(post(OWNER, MemberRole.OWNER, key, "bad-date", TO, null), 400, "CONTRIBUTION_MARGIN_198");
        assertError(post(OWNER, MemberRole.OWNER, key, FROM, TO, "EUR"), 400, "CONTRIBUTION_MARGIN_198");
        assertError(post(OWNER, MemberRole.OWNER, "1-1-1-1-1", FROM, TO, null), 400, "CONTRIBUTION_MARGIN_103");
        assertError(post(OWNER, MemberRole.OWNER, null, FROM, TO, null), 400, "CONTRIBUTION_MARGIN_199");
        assertError(post(OWNER, MemberRole.OWNER, key, FROM, null, null), 400, "CONTRIBUTION_MARGIN_199");
        assertThat(jobCount()).isEqualTo(before);
    }

    @Test
    void exposesWorkerStatesWithoutLeakingTheStoredResultAndPermitsNewWorkAfterCompletion() {
        String key = UUID.randomUUID().toString();
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, key, FROM, TO, null));
        assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "QUEUED");
        try {
            deliver(signal(jobId));
            await().atMost(Duration.ofSeconds(10)).until(() -> execution.entered.getCount() == 0);
            assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "RUNNING");
            assertError(getReport(jobId, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
            assertThat(acceptedId(post(OWNER, MemberRole.OWNER, key, FROM, TO, null))).isEqualTo(jobId);
        } finally {
            execution.release.countDown();
        }
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "SUCCEEDED"));
        assertThat(jobs.findSucceededResultJson(Long.parseLong(jobId), TYPE)).contains("{\"synthetic\":true}");
        var visible = getJob(jobId, OWNER, MemberRole.OWNER);
        assertThat(visible).bodyJson().doesNotHavePath("$.dataBody.resultJson");
        assertThat(visible).bodyJson().doesNotHavePath("$.dataBody.reportId");
        assertThat(visible).bodyJson().doesNotHavePath("$.dataBody.salesReportId");
        assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED");
        assertOneNotice(OTHER_ADMIN, jobId, "JOB_SUCCEEDED", 0);

        String failed = acceptedId(post(OWNER, MemberRole.OWNER, key, FROM, TO, "USD"));
        assertThat(failed).isNotEqualTo(jobId);
        deliver(signal(failed));
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertStatus(getJob(failed, OWNER, MemberRole.OWNER), "FAILED"));
        assertThat(getJob(failed, OWNER, MemberRole.OWNER)).bodyJson().extractingPath("$.dataBody.notice")
            .isEqualTo("승인 원천을 확인할 수 없습니다.");
        assertThat(jobs.findById(Long.parseLong(failed))).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.FAILED);
            assertThat(job.resultJson()).isNull();
        });
        assertOneNotice(OWNER, failed, "JOB_FAILED");
        assertError(getReport(failed, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");

        String canceled = acceptedId(post(OWNER, MemberRole.OWNER, key, FROM, TO, null));
        assertThat(canceled).isNotEqualTo(failed);
        assertStatus(mvc.post().uri(JOBS + "/" + canceled + "/cancel")
            .header(HttpHeaders.AUTHORIZATION, bearer(OWNER, MemberRole.OWNER)).exchange(), "CANCELLED");
        assertStatus(getJob(canceled, OWNER, MemberRole.OWNER), "CANCELLED");
        assertError(getReport(canceled, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
    }

    @Test
    void overlappingRequestsConvergeToOneJobAndOneSignal() throws Exception {
        String key = UUID.randomUUID().toString();
        long memberId = 3624L;
        try (var threads = Executors.newFixedThreadPool(2)) {
            var competing = transactions.execute(status -> {
                // SHARE 잠금은 두 요청의 조회를 허용하고 INSERT만 막는다.
                jdbc.execute("lock table operations.job in share mode");
                var first = threads.submit(() -> acceptedId(post(memberId, MemberRole.ADMIN, key, FROM, TO, "KRW")));
                var second = threads.submit(() -> acceptedId(post(memberId, MemberRole.ADMIN, key, FROM, TO, "KRW")));
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(jdbc.queryForObject("""
                    select count(distinct pid) from pg_locks
                    where relation = 'operations.job'::regclass and mode = 'RowExclusiveLock' and not granted
                    """, Integer.class)).isEqualTo(2));
                return List.of(first, second);
            });

            String jobId = competing.getFirst().get(20, TimeUnit.SECONDS);
            assertThat(competing.getLast().get(20, TimeUnit.SECONDS)).isEqualTo(jobId);
            assertThat(signal(jobId).type()).isEqualTo(TYPE);
            assertThat(jdbc.queryForObject("select count(*) from operations.job where requested_by_member_id = ? and type = ?",
                Integer.class, memberId, TYPE)).isOne();
        }
    }

    @Test
    void rollsBackJobAndOutboxWhenWritingTheDispatchFails() {
        long memberId = 3626L;
        int beforeJobs = jobCount();
        int beforeSignals = jdbc.queryForObject("select count(*) from operations.outbox where event_type = ?",
            Integer.class, JobRunMessage.EVENT_TYPE);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new TransientDataAccessResourceException("synthetic dispatch storage failure");
        }).when(dispatch).dispatch(argThat(job -> TYPE.equals(job.type()) && Long.valueOf(memberId).equals(job.requestedByMemberId())), any());

        var response = post(memberId, MemberRole.ADMIN, UUID.randomUUID().toString(), FROM, TO, "KRW");
        assertError(response, 503, "CONTRIBUTION_MARGIN_502");
        assertThat(response).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(new String(response.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8)).doesNotContain("synthetic dispatch storage failure");
        assertThat(jobCount()).isEqualTo(beforeJobs);
        assertThat(jdbc.queryForObject("select count(*) from operations.outbox where event_type = ?",
            Integer.class, JobRunMessage.EVENT_TYPE)).isEqualTo(beforeSignals);
    }

    @Test
    void readsCurrencyRankingsAndCostEvidenceOnlyWithBothPermissions() {
        CurrencyCode krw = CurrencyCode.KRW;
        CurrencyCode usd = CurrencyCode.USD;
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), null);
        var calculated = new ContributionMarginCalculator().calculate(List.of(
            costOrder(1, 14, krw, 1_000, 100L, 0, FeeStatus.CONFIRMED),
            costOrder(2, 12, krw, 1_200, null, 0, FeeStatus.CONFIRMED),
            costOrder(3, 13, krw, 1_150, 10L, 20, FeeStatus.PROVISIONAL),
            costOrder(4, 15, krw, 1_100, 900L, -15, FeeStatus.CONFIRMED),
            costOrder(5, 11, krw, 1_000, 100L, 0, FeeStatus.CONFIRMED),
            costOrder(6, 11, usd, 500, 800L, 0, FeeStatus.CONFIRMED)));
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, null));
        var snapshot = ContributionMarginReportSnapshot.capture(Long.parseLong(jobId), query, calculated);
        finishWithResult(jobId, json.writeValueAsString(snapshot));

        var result = getReport(jobId, OTHER_ADMIN, MemberRole.ADMIN);
        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody.reportId").isEqualTo(jobId);
        assertThat(result).bodyJson().extractingPath("$.dataBody.definitionVersion").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.dataBody.from").isEqualTo(FROM);
        assertThat(result).bodyJson().extractingPath("$.dataBody.to").isEqualTo(TO);
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencies[*].currency").asArray().containsExactly("KRW", "USD");

        String won = "$.dataBody.currencies[0]";
        assertThat(result).bodyJson().extractingPath(won + ".salesRanking[*].productId").asArray().containsExactly("12", "13", "15", "11", "14");
        assertThat(result).bodyJson().extractingPath(won + ".marginRanking[*].productId").asArray().containsExactly("11", "14", "15");
        assertThat(result).bodyJson().extractingPath(won + ".marginRanking[*].rank").asArray().containsExactly(1, 2, 3);
        assertThat(result).bodyJson().extractingPath(won + ".totals.status.code").isEqualTo("INCOMPLETE");
        assertThat(result).bodyJson().extractingPath(won + ".salesRanking[0].totals.reasons[0].code").isEqualTo("GOODS_COST_MISSING");
        assertThat(result).bodyJson().extractingPath(won + ".salesRanking[0].totals.contributionMargin").isNull();
        assertThat(result).bodyJson().extractingPath(won + ".salesRanking[1].totals.status.code").isEqualTo("ESTIMATED");
        assertThat(result).bodyJson().extractingPath(won + ".salesRanking[1].totals.contributionMargin.amount").isEqualTo(1_120);
        assertThat(result).bodyJson().extractingPath(won + ".marginRanking[0].totals.knownPackagingCost.amount").isEqualTo(0);
        assertThat(result).bodyJson().extractingPath(won + ".marginRanking[2].totals.knownNetPaymentFee.amount").isEqualTo(-15);
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencies[1].marginRanking[0].totals.contributionMargin.amount").isEqualTo(-300);
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencies[1].marginRanking[0].totals.contributionMargin.currency").isEqualTo("USD");
        assertThat(result).bodyJson().doesNotHavePath("$.dataBody.resultJson");

        assertThat(getReport(jobId, OWNER, MemberRole.OWNER)).hasStatusOk();
        assertError(getReport(jobId, 3623L, MemberRole.MANAGER), 403, "SECURITY_005");
        assertError(getReport(jobId, 3623L, MemberRole.STAFF), 403, "SECURITY_005");
        assertThat(mvc.get().uri(PATH + "/" + jobId).exchange()).hasStatus(401);
        assertThat(getJob(jobId, OWNER, MemberRole.OWNER)).bodyJson().doesNotHavePath("$.dataBody.currencies");
    }

    @Test
    void hidesUnpublishedWrongKindAndIncompatibleResults() {
        String queued = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, "KRW"));
        assertError(getReport(queued, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
        assertError(getReport("1", OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
        assertError(getReport("not-a-report", OWNER, MemberRole.OWNER), 400, "CONTRIBUTION_MARGIN_198");
        assertThat(getReport("0", OWNER, MemberRole.OWNER)).hasStatus(400);

        var query = new Query(Instant.parse(FROM), Instant.parse(TO), CurrencyCode.KRW);
        var calculatedEmpty = new ContributionMarginCalculator().calculate(List.of());
        String validJson = json.writeValueAsString(ContributionMarginReportSnapshot.capture(Long.parseLong(queued), query, calculatedEmpty));
        for (String defect : List.of("version", "currency", "reportId", "trailing")) {
            String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, "KRW"));
            var valid = (ObjectNode) json.valueToTree(ContributionMarginReportSnapshot.capture(Long.parseLong(jobId), query, calculatedEmpty));
            String invalid = switch (defect) {
                case "version" -> valid.put("version", 2).toString();
                case "currency" -> {
                    ((ObjectNode) valid.get("query")).put("currency", "USD");
                    yield valid.toString();
                }
                case "reportId" -> valid.put("reportId", Long.parseLong(queued)).toString();
                default -> valid + "{}";
            };
            finishWithResult(jobId, invalid);
            assertError(getReport(jobId, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
        }
        var unrelated = jobs.insert(Job.register(12436201L, "SYNTHETIC_OTHER_REPORT", jobs.findById(Long.parseLong(queued)).orElseThrow().payloadJson(),
            UUID.randomUUID().toString(), OWNER, 0, Instant.now(), 1));
        var unrelatedSnapshot = ContributionMarginReportSnapshot.capture(unrelated.id(), query, calculatedEmpty);
        finishWithResult(Long.toString(unrelated.id()), json.writeValueAsString(unrelatedSnapshot));
        assertError(getReport(Long.toString(unrelated.id()), OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");

        finishWithResult(queued, validJson);
        var successfulEmpty = getReport(queued, OWNER, MemberRole.OWNER);
        assertThat(successfulEmpty).hasStatusOk().bodyJson().extractingPath("$.dataBody.currency").isEqualTo("KRW");
        assertThat(successfulEmpty).bodyJson().extractingPath("$.dataBody.currencies").asArray().isEmpty();
    }

    @Test
    void capturesBothTopTwentySetsFromTheEntireResult() {
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), CurrencyCode.KRW);
        var orders = IntStream.rangeClosed(1, 40).mapToObj(id ->
            costOrder(id, id, CurrencyCode.KRW, 100 + id, 2L * id, 0, FeeStatus.CONFIRMED)).toList();
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, "KRW"));
        var snapshot = ContributionMarginReportSnapshot.capture(Long.parseLong(jobId), query, new ContributionMarginCalculator().calculate(orders));
        finishWithResult(jobId, json.writeValueAsString(snapshot));

        var result = getReport(jobId, OWNER, MemberRole.OWNER);
        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.dataBody.currencies[0].salesRanking").asArray().hasSize(20);
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencies[0].marginRanking").asArray().hasSize(20);
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencies[0].salesRanking[0].productId").isEqualTo("40");
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencies[0].marginRanking[0].productId").isEqualTo("1");
    }

    @Test
    void rejectsAStoredRankedSubtotalAboveTheCurrencyTotal() {
        CurrencyCode krw = CurrencyCode.KRW;
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), krw);
        var calculation = new ContributionMarginCalculator().calculate(List.of(costOrder(1, 11, krw, 100, 50L, 0, FeeStatus.CONFIRMED)));
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, "KRW"));
        var result = ContributionMarginReportSnapshot.capture(Long.parseLong(jobId), query, calculation);
        var stored = (ObjectNode) json.valueToTree(result);
        ((ObjectNode) stored.at("/currencies/0/totals")).put("merchandiseNetSales", 99);
        finishWithResult(jobId, stored.toString());

        assertError(getReport(jobId, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
    }

    private static ContributionMarginOrder costOrder(long id, long productId, CurrencyCode currency, long sales, Long goods, long fee, FeeStatus status) {
        var line = new Line(id, productId, 100L + productId, Money.of(sales, currency), 1, 0, 0, 0,
            goods == null ? null : Money.of(goods, currency), Money.of(0, currency));
        return new ContributionMarginOrder(id, id + 1000, currency, List.of(line), new Fee(status, fee, currency), Money.of(0, currency), Money.of(0, currency));
    }

    private void finishWithResult(String jobId, String result) {
        transactions.executeWithoutResult(status -> {
            Instant now = Instant.now();
            Job job = jobs.findById(Long.parseLong(jobId)).orElseThrow();
            jobs.update(job.claim("synthetic-report", now, Duration.ofSeconds(30)).succeed(result, now));
        });
    }

    private MvcTestResult getReport(String reportId, long memberId, MemberRole role) {
        return mvc.get().uri(PATH + "/" + reportId).header(HttpHeaders.AUTHORIZATION, bearer(memberId, role)).exchange();
    }

    private MvcTestResult post(long memberId, MemberRole role, String key, String from, String to, String currency) {
        var request = mvc.post().uri(PATH).header(HttpHeaders.AUTHORIZATION, bearer(memberId, role));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        if (from != null) {
            request.param("from", from);
        }
        if (to != null) {
            request.param("to", to);
        }
        if (currency != null) {
            request.param("currency", currency);
        }
        return request.exchange();
    }

    private MvcTestResult getJob(String jobId, long memberId, MemberRole role) {
        return mvc.get().uri(JOBS + "/" + jobId).header(HttpHeaders.AUTHORIZATION, bearer(memberId, role)).exchange();
    }

    private String acceptedId(MvcTestResult response) {
        assertThat(response).hasStatus(202);
        var id = json.readTree(response.getResponse().getContentAsByteArray()).path("dataBody").path("jobId");
        assertThat(id.isString()).isTrue();
        return id.stringValue();
    }

    private static void assertStatus(MvcTestResult response, String expected) {
        assertThat(response).hasStatusOk().bodyJson().extractingPath("$.dataBody.status.code").isEqualTo(expected);
    }

    private static void assertError(MvcTestResult response, int status, String error) {
        assertThat(response).hasStatus(status).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(error);
    }

    private static String bearer(long memberId, MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }

    private int jobCount() {
        return jdbc.queryForObject("select count(*) from operations.job where type = ?", Integer.class, TYPE);
    }

    private JobRunMessage signal(String jobId) {
        var payloads = jdbc.queryForList("select payload from operations.outbox where event_type = ? and aggregate_id = ?",
            String.class, JobRunMessage.EVENT_TYPE, jobId);
        assertThat(payloads).hasSize(1);
        JobRunMessage signal = envelopes.payload(envelopes.decode(payloads.getFirst()), JobRunMessage.class);
        assertThat(signal.jobId()).isEqualTo(jobId);
        return signal;
    }

    private void deliver(JobRunMessage signal) {
        assertThat(worker.dispatch(Long.parseLong(signal.jobId()), signal.attempt(), signal.type())).isEqualTo(JobDispatchResult.STARTED);
    }

    private void assertOneNotice(long memberId, String jobId, String kind) {
        assertOneNotice(memberId, jobId, kind, 1);
    }

    private void assertOneNotice(long memberId, String jobId, String kind, int count) {
        assertThat(jdbc.queryForObject("select count(*) from operations.notification where recipient_member_id = ? and kind = ? and link_path = ?",
            Integer.class, memberId, kind, "/admin/jobs/" + jobId)).isEqualTo(count);
    }

    @TestConfiguration
    static class Config {

        @Bean
        SyntheticHandler contributionMarginSyntheticHandler(ObjectMapper json) {
            return new SyntheticHandler(json);
        }
    }

    static final class SyntheticHandler implements JobHandler {

        private final ObjectMapper json;
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        SyntheticHandler(ObjectMapper json) {
            this.json = json;
        }

        @Override public String type() { return TYPE; }
        @Override public AdminPermission permission() { return AdminPermission.COST_READ; }
        @Override public String displayName() { return "공헌이익 리포트"; }

        @Override
        public String failureNotice(String errorCode) {
            return "SYNTHETIC_COHORT_INCOMPLETE".equals(errorCode) ? "승인 원천을 확인할 수 없습니다." : null;
        }

        @Override
        public JobOutcome execute(JobExecution job) {
            if ("USD".equals(json.readTree(job.payloadJson()).path("currency").asString())) {
                throw new JobExecutionException("SYNTHETIC_COHORT_INCOMPLETE", false);
            }
            entered.countDown();
            try {
                if (!release.await(15, TimeUnit.SECONDS)) {
                    throw new AssertionError("합성 실행 신호가 오지 않았습니다.");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            job.checkpoint(90, "합성 실행을 완료했습니다.");
            return new JobOutcome("{\"synthetic\":true}");
        }
    }
}
