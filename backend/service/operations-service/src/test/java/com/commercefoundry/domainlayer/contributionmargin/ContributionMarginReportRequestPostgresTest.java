package com.commercefoundry.domainlayer.contributionmargin;

import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportJob.TYPE;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.ContributionMarginSourceClientAdapter;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.PaymentFeeSnapshotClient;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.SkuCostSnapshotClient;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.SkuCostSnapshotClient.Point;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RecordedRefund;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RefundItem;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RestockState;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportAttempt;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportSnapshot;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.SaleLine;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.Cost;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.CostKey;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.Costs;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.FeeAvailability;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.PaymentFee;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort.Approval;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort.Cohort;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginCalculator;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Fee;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.FeeStatus;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Line;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Reason;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Totals;
import com.commercefoundry.domainlayer.job.adapter.out.event.JobDispatchEventAdapter;
import com.commercefoundry.domainlayer.job.application.info.JobDispatchResult;
import com.commercefoundry.domainlayer.job.application.port.in.JobWorkerUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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
    "operations.jobs.retry.base-delay=100ms",
    "operations.jobs.retry.jitter-ratio=0",
    "operations.jobs.planner.enabled=false",
    "operations.contribution-margin.report.execution-enabled=true",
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
    private static final String SKU_COST_PATH = "/internal/v1/sku-costs/query";
    private static final WireMockServer SKU_COST_SERVER = new WireMockServer(wireMockConfig().bindAddress("127.0.0.1").dynamicPort());

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private MockMvcTester mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobWorkerUseCase worker;
    @Autowired private JobContextReadProcessor jobReads;
    @Autowired private JobRunProcessor jobRuns;
    @Autowired private EventEnvelopeCodec envelopes;
    @Autowired private VerifiedContributionMarginCohortPort verifiedCohorts;
    @Autowired private TransactionTemplate transactions;
    @Autowired private SkuCostSnapshotClient skuCosts;
    @Autowired private ContributionMarginSourceInternalResponseSupport sourceResponses;
    @MockitoBean private ContributionMarginSourcesPort costsAndFees;
    @MockitoSpyBean private JobDispatchEventAdapter dispatch;

    @DynamicPropertySource
    static void skuCostUrl(DynamicPropertyRegistry registry) {
        SKU_COST_SERVER.start();
        registry.add("spring.cloud.openfeign.client.config.contributionMarginSkuCostClient.url", SKU_COST_SERVER::baseUrl);
    }

    @AfterAll
    static void closeSkuCostServer() {
        SKU_COST_SERVER.stop();
    }

    @BeforeEach
    void resetCohorts() {
        reset(verifiedCohorts);
    }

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
    void exposesWorkerStatesWithoutLeakingTheStoredResultAndPermitsNewWorkAfterCompletion() throws InterruptedException {
        String key = UUID.randomUUID().toString();
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, key, FROM, TO, null));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var all = new Query(Instant.parse(FROM), Instant.parse(TO), null);
        when(verifiedCohorts.load(attemptOf(Long.parseLong(jobId)), eq(all))).thenAnswer(call -> {
            entered.countDown();
            assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
            return new Cohort(all, Set.of(), List.of());
        });
        assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "QUEUED");
        try {
            deliver(signal(jobId));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "RUNNING");
            assertError(getReport(jobId, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
            assertThat(acceptedId(post(OWNER, MemberRole.OWNER, key, FROM, TO, null))).isEqualTo(jobId);
        } finally {
            release.countDown();
        }
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "SUCCEEDED"));
        assertThat(jobs.findSucceededResultJson(Long.parseLong(jobId), TYPE)).hasValueSatisfying(result ->
            assertThat(json.readTree(result).path("currencies").size()).isZero());
        assertThat(getReport(jobId, OWNER, MemberRole.OWNER)).hasStatusOk();
        verifyNoInteractions(costsAndFees);
        var visible = getJob(jobId, OWNER, MemberRole.OWNER);
        assertThat(visible).bodyJson().doesNotHavePath("$.dataBody.resultJson");
        assertThat(visible).bodyJson().doesNotHavePath("$.dataBody.reportId");
        assertThat(visible).bodyJson().doesNotHavePath("$.dataBody.salesReportId");
        assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED");
        assertOneNotice(OTHER_ADMIN, jobId, "JOB_SUCCEEDED", 0);

        String failed = acceptedId(post(OWNER, MemberRole.OWNER, key, FROM, TO, "USD"));
        assertThat(failed).isNotEqualTo(jobId);
        var usd = new Query(Instant.parse(FROM), Instant.parse(TO), CurrencyCode.USD);
        // 기간·통화·건수가 같아도 기대 결제와 다른 결제로 바꿔 보고할 수 없다.
        var unexpected = orderFacts(91, CurrencyCode.USD, 500, 1, List.of());
        var expected = new Approval(unexpected.orderId(), 92, unexpected.approvedAt(), CurrencyCode.USD);
        when(verifiedCohorts.load(attemptOf(Long.parseLong(failed)), eq(usd))).thenReturn(new Cohort(usd, Set.of(expected), List.of(unexpected)));
        deliver(signal(failed));
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertStatus(getJob(failed, OWNER, MemberRole.OWNER), "FAILED"));
        assertThat(getJob(failed, OWNER, MemberRole.OWNER)).bodyJson().extractingPath("$.dataBody.notice")
            .isEqualTo("승인 주문과 환불 근거의 완결성을 확인할 수 없습니다. 승인이 1000건을 넘거나 주문 상품이 많으면 기간을 나누고, "
                + "방금 끝난 기간이면 잠시 뒤 다시 만들어 주세요.");
        assertThat(jobs.findById(Long.parseLong(failed))).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.FAILED);
            assertThat(job.resultJson()).isNull();
        });
        assertOneNotice(OWNER, failed, "JOB_FAILED");
        verifyNoInteractions(costsAndFees);
        assertError(getReport(failed, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");

        String canceled = acceptedId(post(OWNER, MemberRole.OWNER, key, FROM, TO, null));
        assertThat(canceled).isNotEqualTo(failed);
        assertStatus(mvc.post().uri(JOBS + "/" + canceled + "/cancel")
            .header(HttpHeaders.AUTHORIZATION, bearer(OWNER, MemberRole.OWNER)).exchange(), "CANCELLED");
        assertStatus(getJob(canceled, OWNER, MemberRole.OWNER), "CANCELLED");
        assertError(getReport(canceled, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
    }

    @Test
    void retriesTheSameJobAndOnlyPublishesTheVerifiedCurrencySnapshotOnce() {
        var krw = CurrencyCode.KRW;
        var usd = CurrencyCode.USD;
        var approvedAt = Instant.parse(FROM);
        var query = new Query(approvedAt, Instant.parse(TO), null);
        var partial = new RecordedRefund(901, RefundKind.CANCELLATION, Money.of(400, krw), null, RestockState.NOT_APPLICABLE,
            List.of(new RefundItem(102, 1, null)));
        var orders = List.of(orderFacts(1, krw, 1_200, 1, List.of()), orderFacts(2, krw, 400, 2, List.of(partial, partial)),
            orderFacts(3, usd, 500, 1, List.of()));
        var cohort = new Cohort(query, Set.of(Approval.of(orders.get(0)), Approval.of(orders.get(1)), Approval.of(orders.get(2))), orders);
        // 테스트 안에서만 최초 관측을 고정하고, 이후 원천 읽기가 달라지는 경우를 재현한다.
        var latestCohort = new AtomicReference<>(cohort);
        var heldByJob = new ConcurrentHashMap<Long, Cohort>();
        when(verifiedCohorts.load(any(), eq(query))).thenAnswer(call ->
            heldByJob.computeIfAbsent(call.<ContributionMarginReportAttempt>getArgument(0).jobId(), ignored -> latestCohort.get()));
        String key = UUID.randomUUID().toString();
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, key, FROM, TO, null));
        long id = Long.parseLong(jobId);
        long registeredVersion = jobs.findById(id).orElseThrow().version();
        when(costsAndFees.findCosts(anyList())).thenReturn(Map.of(
            new CostKey(202, approvedAt), new Costs(cost(100, krw, approvedAt), cost(10, krw, approvedAt)),
            new CostKey(203, approvedAt), new Costs(cost(100, usd, approvedAt), cost(0, usd, approvedAt))));
        when(costsAndFees.findPaymentFees(anyList())).thenThrow(new ContributionMarginSourceFailure(Kind.UNAVAILABLE)).thenReturn(Map.of(
            1_001L, fee(FeeStatus.CONFIRMED, 20, krw), 1_002L, fee(FeeStatus.CONFIRMED, 10, krw), 1_003L, fee(FeeStatus.PROVISIONAL, 15, usd)));

        JobRunMessage first = signal(jobId);
        deliver(first);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jobs.findById(id)).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.QUEUED);
            assertThat(job.attempt()).isEqualTo(1);
            assertThat(job.version()).isGreaterThan(registeredVersion);
            assertThat(job.resultJson()).isNull();
            assertThat(job.scheduledAt()).isBeforeOrEqualTo(Instant.now());
        }));
        assertThat(jobs.findSucceededResultJson(id, TYPE)).isEmpty();
        assertThat(heldByJob).containsEntry(id, cohort);
        assertError(getReport(jobId, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
        assertOneNotice(OWNER, jobId, "JOB_FAILED", 0);
        assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED", 0);
        // 승인 참조가 같아도 이후의 주문 관측에는 추가 환불이 보일 수 있다.
        var laterRefund = new RecordedRefund(902, RefundKind.CANCELLATION, Money.of(1_200, krw), null, RestockState.NOT_APPLICABLE,
            List.of(new RefundItem(101, 1, null)));
        var laterCohort = new Cohort(query, cohort.includedApprovals(),
            List.of(orderFacts(1, krw, 1_200, 1, List.of(laterRefund)), orders.get(1), orders.get(2)));
        latestCohort.set(laterCohort);
        var retry = signals(jobId);
        assertThat(retry).extracting(JobRunMessage::attempt).containsExactlyInAnyOrder(0, 1);
        deliver(retry.stream().filter(message -> message.attempt() == 1).findFirst().orElseThrow());

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "SUCCEEDED"));
        assertThat(jobs.findById(id)).hasValueSatisfying(job -> assertThat(job.attempt()).isEqualTo(2));
        assertThat(worker.dispatch(id, first.attempt(), first.type())).isEqualTo(JobDispatchResult.SKIPPED);
        verify(verifiedCohorts, times(2)).load(attemptOf(id), eq(query));
        verify(costsAndFees, times(2)).findCosts(eq(List.of(new CostKey(201, approvedAt), new CostKey(202, approvedAt), new CostKey(203, approvedAt))));
        verify(costsAndFees, times(2)).findPaymentFees(eq(List.of(1_001L, 1_002L, 1_003L)));
        assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED");
        assertOneNotice(OTHER_ADMIN, jobId, "JOB_SUCCEEDED", 0);

        var detail = getReport(jobId, OTHER_ADMIN, MemberRole.ADMIN);
        assertThat(detail).hasStatusOk().bodyJson().extractingPath("$.dataBody.reportId").isEqualTo(jobId);
        assertThat(detail).bodyJson().extractingPath("$.dataBody.from").isEqualTo(FROM);
        assertThat(detail).bodyJson().extractingPath("$.dataBody.to").isEqualTo(TO);
        assertThat(detail).bodyJson().extractingPath("$.dataBody.currencies[*].currency").asArray().containsExactly("KRW", "USD");
        String won = "$.dataBody.currencies[0]";
        String dollar = "$.dataBody.currencies[1]";
        assertThat(detail).bodyJson().extractingPath(won + ".totals.merchandiseNetSales.amount").isEqualTo(1_600);
        assertThat(detail).bodyJson().extractingPath(won + ".totals.status.code").isEqualTo("INCOMPLETE");
        assertThat(detail).bodyJson().extractingPath(won + ".totals.reasons[*].code").asArray()
            .containsExactlyInAnyOrder("GOODS_COST_MISSING", "PACKAGING_COST_MISSING");
        assertThat(detail).bodyJson().extractingPath(won + ".totals.contributionMargin").isNull();
        assertThat(detail).bodyJson().extractingPath(won + ".salesRanking[*].productId").asArray().containsExactly("301", "302");
        assertThat(detail).bodyJson().extractingPath(won + ".marginRanking[*].productId").asArray().containsExactly("302");
        assertThat(detail).bodyJson().extractingPath(won + ".marginRanking[0].totals.contributionMargin.amount").isEqualTo(280);
        assertThat(detail).bodyJson().extractingPath(dollar + ".totals.status.code").isEqualTo("ESTIMATED");
        assertThat(detail).bodyJson().extractingPath(dollar + ".totals.contributionMargin.amount").isEqualTo(385);
        assertThat(detail).bodyJson().extractingPath(dollar + ".totals.contributionMargin.currency").isEqualTo("USD");
        assertThat(detail).bodyJson().extractingPath(dollar + ".marginRanking").asArray().isEmpty();

        String nextJobId = acceptedId(post(OWNER, MemberRole.OWNER, key, FROM, TO, null));
        assertThat(nextJobId).isNotEqualTo(jobId);
        deliver(signal(nextJobId));
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertStatus(getJob(nextJobId, OWNER, MemberRole.OWNER), "SUCCEEDED"));
        assertThat(heldByJob).hasSize(2).containsEntry(id, cohort).containsEntry(Long.parseLong(nextJobId), laterCohort);
        assertThat(getReport(nextJobId, OWNER, MemberRole.OWNER)).hasStatusOk().bodyJson()
            .extractingPath(won + ".totals.merchandiseNetSales.amount").isEqualTo(400);
        assertThat(getReport(jobId, OWNER, MemberRole.OWNER)).hasStatusOk().bodyJson()
            .extractingPath(won + ".totals.merchandiseNetSales.amount").isEqualTo(1_600);
    }

    @ParameterizedTest
    @EnumSource(CommitResolution.class)
    void waitsForACommitResolutionBeforeUsingOrRecapturingEvidence(CommitResolution resolution) {
        var krw = CurrencyCode.KRW;
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), krw);
        Instant checkedAt = query.to().plusSeconds(1);
        var original = singleOrderCohort(query, 1, 1_200);
        var later = singleOrderCohort(query, 2, 400);
        var rereads = new AtomicInteger();
        Supplier<Cohort> recapture = () -> {
            rereads.incrementAndGet();
            return later;
        };
        var checkpoint = new AtomicReference<>(new SyntheticCheckpoint(CheckpointRead.UNRESOLVED, null, null));
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, krw.name()));
        long id = Long.parseLong(jobId);
        when(verifiedCohorts.load(attemptOf(id), eq(query))).thenAnswer(call -> checkpoint.get().recoverAt(checkedAt, recapture));
        when(costsAndFees.findCosts(anyList())).thenReturn(Map.of());
        when(costsAndFees.findPaymentFees(anyList())).thenReturn(Map.of());

        deliver(signal(jobId));
        var retry = awaitFirstRetry(jobId, id);
        assertThat(rereads.get()).isZero();
        verifyNoInteractions(costsAndFees);

        boolean committed = resolution == CommitResolution.COMMITTED;
        checkpoint.set(committed
            ? new SyntheticCheckpoint(CheckpointRead.PINNED, checkedAt.plusSeconds(1), original)
            : new SyntheticCheckpoint(CheckpointRead.NEVER_PINNED, null, null));
        deliver(retry);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "SUCCEEDED"));
        assertThat(jobs.findById(id)).hasValueSatisfying(job -> assertThat(job.attempt()).isEqualTo(2));
        assertThat(rereads.get()).isEqualTo(committed ? 0 : 1);
        verify(verifiedCohorts, times(2)).load(attemptOf(id), eq(query));
        verify(costsAndFees).findCosts(List.of(new CostKey(committed ? 201 : 202, query.from())));
        assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED");
        assertOneNotice(OWNER, jobId, "JOB_FAILED", 0);
        assertThat(getReport(jobId, OWNER, MemberRole.OWNER)).hasStatusOk().bodyJson()
            .extractingPath("$.dataBody.currencies[0].totals.merchandiseNetSales.amount").isEqualTo(committed ? 1_200 : 400);
    }

    @ParameterizedTest
    @EnumSource(PinFailure.class)
    void refusesToRecaptureLostOrExpiredEvidenceForTheSameJob(PinFailure failure) {
        var krw = CurrencyCode.KRW;
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), krw);
        Instant checkedAt = query.to().plusSeconds(1);
        Instant laterThanCheck = checkedAt.plusSeconds(1);
        var original = singleOrderCohort(query, 1, 1_200);
        var checkpoint = new AtomicReference<>(new SyntheticCheckpoint(CheckpointRead.PINNED, laterThanCheck, original));
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, krw.name()));
        long id = Long.parseLong(jobId);
        when(verifiedCohorts.load(attemptOf(id), eq(query))).thenAnswer(call -> checkpoint.get().recoverAt(checkedAt,
            () -> { throw new AssertionError("A pinned job must not recapture its observations"); }));
        when(costsAndFees.findCosts(anyList())).thenThrow(new ContributionMarginSourceFailure(Kind.UNAVAILABLE));

        deliver(signal(jobId));
        var retry = awaitFirstRetry(jobId, id);
        checkpoint.set(failure == PinFailure.LOST
            ? new SyntheticCheckpoint(CheckpointRead.PINNED, laterThanCheck, null)
            : new SyntheticCheckpoint(CheckpointRead.PINNED, checkedAt, original));
        deliver(retry);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jobs.findById(id)).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.FAILED);
            assertThat(job.attempt()).isEqualTo(2);
            assertThat(job.errorCode()).isEqualTo("MARGIN_COHORT_REJECTED");
            assertThat(job.resultJson()).isNull();
        }));
        assertThat(jobs.findSucceededResultJson(id, TYPE)).isEmpty();
        assertError(getReport(jobId, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
        assertOneNotice(OWNER, jobId, "JOB_FAILED");
        assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED", 0);
        assertThat(signals(jobId)).extracting(JobRunMessage::attempt).containsExactlyInAnyOrder(0, 1);
        verify(verifiedCohorts, times(2)).load(attemptOf(id), eq(query));
        verify(costsAndFees).findCosts(List.of(new CostKey(201, query.from())));
        verifyNoMoreInteractions(costsAndFees);
    }

    private static Cohort singleOrderCohort(Query query, long orderId, long price) {
        var order = orderFacts(orderId, query.currency(), price, 1, List.of());
        return new Cohort(query, Set.of(Approval.of(order)), List.of(order));
    }

    private JobRunMessage awaitFirstRetry(String jobId, long id) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jobs.findById(id)).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.QUEUED);
            assertThat(job.attempt()).isEqualTo(1);
            assertThat(job.errorCode()).isEqualTo("MARGIN_SOURCE_UNAVAILABLE");
            assertThat(job.resultJson()).isNull();
            assertThat(job.scheduledAt()).isBeforeOrEqualTo(Instant.now());
        }));
        assertThat(jobs.findSucceededResultJson(id, TYPE)).isEmpty();
        assertError(getReport(jobId, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
        assertOneNotice(OWNER, jobId, "JOB_FAILED", 0);
        assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED", 0);
        var messages = signals(jobId);
        assertThat(messages).extracting(JobRunMessage::attempt).containsExactlyInAnyOrder(0, 1);
        return messages.stream().filter(signal -> signal.attempt() == 1).findFirst().orElseThrow();
    }

    private enum CommitResolution { COMMITTED, ROLLED_BACK }

    private enum PinFailure { LOST, EXPIRED }

    private enum CheckpointRead { UNRESOLVED, NEVER_PINNED, PINNED }

    /** 읽기 결과만 모사한다. 만료 시각은 실제 보존 정책과 독립된 시험값이다. */
    private record SyntheticCheckpoint(CheckpointRead status, Instant expiresAt, Cohort body) {

        Cohort recoverAt(Instant checkedAt, Supplier<Cohort> recapture) {
            return switch (status) {
                case UNRESOLVED -> throw new ContributionMarginSourceFailure(Kind.UNAVAILABLE);
                case NEVER_PINNED -> recapture.get();
                case PINNED -> {
                    if (body == null || !checkedAt.isBefore(expiresAt)) {
                        throw new ContributionMarginSourceFailure(Kind.REJECTED);
                    }
                    yield body;
                }
            };
        }
    }

    @Test
    void rollsBackTheJobSuccessResultAndCanPublishItOnlyAfterCommit() {
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), CurrencyCode.KRW);
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, "KRW"));
        long id = Long.parseLong(jobId);
        String workerId = "synthetic-roll-back";
        Job running = transactions.execute(status -> jobs.update(jobs.findById(id).orElseThrow()
            .claim(workerId, Instant.now(), Duration.ofSeconds(30))));
        var calculated = new ContributionMarginCalculator().calculate(List.of());
        String result = json.writeValueAsString(ContributionMarginReportSnapshot.capture(id, query, calculated));

        transactions.executeWithoutResult(status -> {
            assertThat(jobRuns.succeed(id, workerId, running.attempt(), result)).isTrue();
            assertThat(jobs.findSucceededResultJson(id, TYPE)).hasValue(result);
            assertThat(jobReads.findSucceededResult(id, TYPE)).isEmpty();
            assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED");
            status.setRollbackOnly();
        });

        assertThat(jobs.findById(id)).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.RUNNING);
            assertThat(job.version()).isEqualTo(running.version());
            assertThat(job.resultJson()).isNull();
        });
        assertThat(jobs.findSucceededResultJson(id, TYPE)).isEmpty();
        assertError(getReport(jobId, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
        assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED", 0);

        assertThat(jobRuns.succeed(id, workerId, running.attempt(), result)).isTrue();
        assertThat(getReport(jobId, OWNER, MemberRole.OWNER)).hasStatusOk();
        assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED");
    }

    @Test
    void blocksAnUnverifiedReturnEvenWhenItsApprovalIsInTheCohort() {
        var krw = CurrencyCode.KRW;
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), krw);
        var pendingRestock = new RecordedRefund(901, RefundKind.RETURN, Money.of(400, krw), Money.zero(krw), RestockState.UNKNOWN,
            List.of(new RefundItem(102, 1, null)));
        var order = orderFacts(2, krw, 400, 2, List.of(pendingRestock));
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, "KRW"));
        long id = Long.parseLong(jobId);
        when(verifiedCohorts.load(attemptOf(id), eq(query))).thenReturn(new Cohort(query, Set.of(Approval.of(order)), List.of(order)));

        deliver(signal(jobId));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "FAILED"));
        assertThat(jobs.findById(id)).hasValueSatisfying(job -> {
            assertThat(job.attempt()).isEqualTo(1);
            assertThat(job.errorCode()).isEqualTo("MARGIN_COHORT_REJECTED");
            assertThat(job.resultJson()).isNull();
        });
        assertThat(jobs.findSucceededResultJson(id, TYPE)).isEmpty();
        assertError(getReport(jobId, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
        assertOneNotice(OWNER, jobId, "JOB_FAILED");
        assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED", 0);
        verifyNoInteractions(costsAndFees);
    }

    @Test
    void preservesSignedFeeAllocationFromOriginalLineAmountsInEachStoredCurrency() {
        var krw = CurrencyCode.KRW;
        var usd = CurrencyCode.USD;
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), null);
        var canceled = new RecordedRefund(903, RefundKind.CANCELLATION, Money.of(1_000, krw), null, RestockState.NOT_APPLICABLE,
            List.of(new RefundItem(102, 1, null)));
        var wonOrder = allocationOrder(1, 101, query.from(), Money.of(1_000, krw), List.of(canceled));
        var centOrder = allocationOrder(2, 104, query.from(), Money.of(100, usd), List.of());
        var wonZero = cost(0, krw, query.from());
        var usdZero = cost(0, usd, query.from());
        var wonCosts = new Costs(wonZero, wonZero);
        var usdCosts = new Costs(usdZero, usdZero);
        when(costsAndFees.findCosts(anyList())).thenReturn(Map.of(
            new CostKey(201, query.from()), wonCosts, new CostKey(202, query.from()), wonCosts, new CostKey(203, query.from()), wonCosts,
            new CostKey(204, query.from()), usdCosts, new CostKey(205, query.from()), usdCosts, new CostKey(206, query.from()), usdCosts));
        when(costsAndFees.findPaymentFees(anyList())).thenReturn(Map.of(
            1_001L, fee(FeeStatus.CONFIRMED, -6, krw), 1_002L, fee(FeeStatus.PROVISIONAL, 6, usd)));
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, null));
        long id = Long.parseLong(jobId);
        when(verifiedCohorts.load(attemptOf(id), eq(query))).thenReturn(new Cohort(query, Set.of(Approval.of(wonOrder), Approval.of(centOrder)),
            List.of(centOrder, wonOrder)));

        deliver(signal(jobId));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "SUCCEEDED"));
        var saved = json.readValue(jobs.findSucceededResultJson(id, TYPE).orElseThrow(), ContributionMarginReportSnapshot.class);
        assertThat(saved.currencies()).extracting(ContributionMarginReportSnapshot.CurrencyRow::currency).containsExactly(krw, usd);
        var detail = getReport(jobId, OWNER, MemberRole.OWNER);
        assertThat(detail).hasStatusOk();
        assertFeeAllocation(saved.currencies().get(0), detail, "$.dataBody.currencies[0]", -6, Map.of(301L, -2, 302L, -1, 303L, -3));
        assertFeeAllocation(saved.currencies().get(1), detail, "$.dataBody.currencies[1]", 6, Map.of(301L, 2, 302L, 1, 303L, 3));
        // 부분취소 뒤 순매출이 줄어도 수수료 가중치에는 원 주문 수량을 쓴다.
        assertThat(detail).bodyJson().extractingPath("$.dataBody.currencies[0].totals.merchandiseNetSales.amount").isEqualTo(4_000);
        assertThat(detail).bodyJson().extractingPath("$.dataBody.currencies[1].totals.status.code").isEqualTo("ESTIMATED");
        assertThat(detail).bodyJson().extractingPath("$.dataBody.currencies[1].totals.reasons[*].code").asArray().containsExactly("FEE_PROVISIONAL");
    }

    private static ContributionMarginOrderFacts allocationOrder(long id, long firstLineId, Instant approvedAt, Money unitPrice,
        List<RecordedRefund> refunds) {
        // 입력 순서와 상품 ID 순서도 라인 ID와 달라 큰 나머지와 그 동률 기준을 구분할 수 있다.
        var sales = List.of(
            new SaleLine(firstLineId + 2, 301, firstLineId + 102, unitPrice.times(2), 1),
            new SaleLine(firstLineId, 302, firstLineId + 100, unitPrice, 1),
            new SaleLine(firstLineId + 1, 303, firstLineId + 101, unitPrice, 2));
        var lines = sales.stream().map(sale -> new ContributionMarginOrderFacts.Line(sale, sale.unitPrice().times(sale.quantity()))).toList();
        var total = unitPrice.times(5);
        return new ContributionMarginOrderFacts(id, id + 1_000, approvedAt, unitPrice.currency(), total, Money.zero(unitPrice.currency()),
            total, lines, refunds);
    }

    private static void assertFeeAllocation(ContributionMarginReportSnapshot.CurrencyRow saved, MvcTestResult detail, String path,
        int totalFee, Map<Long, Integer> productFees) {
        assertThat(saved.totals().pgFee()).isEqualTo(totalFee);
        assertThat(saved.totals().unallocatedFee()).isZero();
        assertThat(saved.products()).hasSize(productFees.size());
        assertThat(saved.products().stream().mapToLong(product -> product.totals().pgFee()).sum()).isEqualTo(totalFee);
        String currency = saved.currency().name();
        assertThat(detail).bodyJson().extractingPath(path + ".totals.knownNetPaymentFee.amount").isEqualTo(totalFee);
        assertThat(detail).bodyJson().extractingPath(path + ".totals.knownNetPaymentFee.currency").isEqualTo(currency);
        productFees.forEach((productId, fee) -> {
            assertThat(saved.products()).filteredOn(product -> product.productId() == productId).singleElement()
                .satisfies(product -> assertThat(product.totals().pgFee()).isEqualTo(fee.longValue()));
            String productFee = path + ".salesRanking[?(@.productId == '" + productId + "')].totals.knownNetPaymentFee";
            assertThat(detail).bodyJson().extractingPath(productFee + ".amount").asArray().containsExactly(fee);
            assertThat(detail).bodyJson().extractingPath(productFee + ".currency").asArray().containsExactly(currency);
        });
    }

    @Test
    void keepsPartialReturnEvidenceInSavedResultsWhenTheSamePeriodIsObservedAgain() {
        var krw = CurrencyCode.KRW;
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), krw);
        var returned = new RecordedRefund(902, RefundKind.RETURN, Money.of(920, krw), Money.of(80, krw), RestockState.NOT_REQUESTED,
            List.of(new RefundItem(101, 1, 0L)));
        var sale = new SaleLine(101, 301, 201L, Money.of(1_000, krw), 3);
        var lines = List.of(new ContributionMarginOrderFacts.Line(sale, Money.of(3_000, krw)));
        var first = new ContributionMarginOrderFacts(1, 1_001, query.from(), krw, Money.of(3_000, krw), Money.of(300, krw),
            Money.of(3_300, krw), lines, List.of(returned));
        var repeated = new ContributionMarginOrderFacts(first.orderId(), first.paymentId(), first.approvedAt(), krw, first.itemsAmount(),
            first.shippingFee(), first.totalAmount(), first.lines(), List.of(returned, returned));
        var key = new CostKey(201, query.from());
        var goods = cost(200, krw, query.from());
        when(costsAndFees.findCosts(List.of(key))).thenReturn(Map.of(key, new Costs(goods, null)))
            .thenReturn(Map.of(key, new Costs(goods, cost(30, krw, query.from()))));
        when(costsAndFees.findPaymentFees(List.of(1_001L))).thenReturn(Map.of(1_001L, fee(FeeStatus.CONFIRMED, -25, krw)));
        String requestKey = UUID.randomUUID().toString();

        String originalId = calculateWithVerifiedOrder(requestKey, query, first);
        long originalJobId = Long.parseLong(originalId);
        String originalJson = jobs.findSucceededResultJson(originalJobId, TYPE).orElseThrow();
        var originalDetail = getReport(originalId, OWNER, MemberRole.OWNER);
        assertPartialReturnAmounts(originalDetail);
        String totals = "$.dataBody.currencies[0].totals";
        assertThat(originalDetail).bodyJson().extractingPath(totals + ".knownPackagingCost.amount").isEqualTo(0);
        assertThat(originalDetail).bodyJson().extractingPath(totals + ".status.code").isEqualTo("INCOMPLETE");
        assertThat(originalDetail).bodyJson().extractingPath(totals + ".reasons[*].code").asArray()
            .containsExactly("PACKAGING_COST_MISSING");
        assertThat(originalDetail).bodyJson().extractingPath(totals + ".contributionMargin").isNull();

        // 같은 기간을 다시 계산할 때 원천은 같은 반품을 재전달하고 누락했던 포장비를 제공한다.
        String repeatedId = calculateWithVerifiedOrder(requestKey, query, repeated);
        assertThat(repeatedId).isNotEqualTo(originalId);
        String repeatedJson = jobs.findSucceededResultJson(Long.parseLong(repeatedId), TYPE).orElseThrow();
        assertThat(json.readValue(originalJson, ContributionMarginReportSnapshot.class).currencies().getFirst().totals())
            .isEqualTo(new Totals(2_000, 600, 0, -25, 0, 300, 80, Set.of(Reason.PACKAGING_COST_MISSING)));
        assertThat(json.readValue(repeatedJson, ContributionMarginReportSnapshot.class).currencies().getFirst().totals())
            .isEqualTo(new Totals(2_000, 600, 90, -25, 0, 300, 80, Set.of()));
        var repeatedDetail = getReport(repeatedId, OWNER, MemberRole.OWNER);
        assertPartialReturnAmounts(repeatedDetail);
        assertThat(repeatedDetail).bodyJson().extractingPath(totals + ".knownPackagingCost.amount").isEqualTo(90);
        assertThat(repeatedDetail).bodyJson().extractingPath(totals + ".status.code").isEqualTo("COMPLETE");
        assertThat(repeatedDetail).bodyJson().extractingPath(totals + ".reasons").asArray().isEmpty();
        assertThat(repeatedDetail).bodyJson().extractingPath(totals + ".contributionMargin.amount").isEqualTo(1_335);

        assertThat(jobs.findSucceededResultJson(originalJobId, TYPE)).hasValue(originalJson);
        var originalAgain = getReport(originalId, OWNER, MemberRole.OWNER);
        assertThat(originalAgain).hasStatusOk();
        assertThat(json.readTree(originalAgain.getResponse().getContentAsByteArray()).path("dataBody"))
            .isEqualTo(json.readTree(originalDetail.getResponse().getContentAsByteArray()).path("dataBody"));
        verify(verifiedCohorts).load(attemptOf(originalJobId), eq(query));
        verify(verifiedCohorts).load(attemptOf(Long.parseLong(repeatedId)), eq(query));
        verify(costsAndFees, times(2)).findCosts(List.of(key));
        verify(costsAndFees, times(2)).findPaymentFees(List.of(1_001L));
        verifyNoMoreInteractions(verifiedCohorts, costsAndFees);
        assertOneNotice(OWNER, originalId, "JOB_SUCCEEDED");
        assertOneNotice(OWNER, repeatedId, "JOB_SUCCEEDED");
    }

    @Test
    void finalizesGoodsCostOnlyInTheNewReportWhenTheApprovalTimeCostIsFilled() {
        var krw = CurrencyCode.KRW;
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), krw);
        var approvedAt = Instant.parse("2026-05-17T08:09:10.123456Z");
        var subtotal = Money.of(2_000, krw);
        var line = new SaleLine(101, 301, 201L, Money.of(1_000, krw), 2);
        var order = new ContributionMarginOrderFacts(1, 1_001, approvedAt, krw, subtotal, Money.zero(krw), subtotal,
            List.of(new ContributionMarginOrderFacts.Line(line, subtotal)), List.of());
        var adapter = new ContributionMarginSourceClientAdapter(skuCosts, mock(PaymentFeeSnapshotClient.class), sourceResponses);
        when(costsAndFees.findCosts(anyList())).thenAnswer(invocation -> adapter.findCosts(invocation.getArgument(0)));
        when(costsAndFees.findPaymentFees(List.of(1_001L))).thenReturn(Map.of(1_001L, fee(FeeStatus.CONFIRMED, 0, krw)));
        String requestBody = """
            {"items":[{"skuId":201,"at":"%s"}]}
            """.formatted(approvedAt);
        String packaging = """
            {"costType":{"code":"PACKAGING"},"amount":{"amount":0,"currency":"KRW"},
             "effectiveFrom":"2026-05-01T00:00:00Z","recordedAt":"2026-05-01T00:00:00Z"}
            """;
        respondToSkuCosts(requestBody, approvedAt, packaging);

        String requestKey = UUID.randomUUID().toString();
        String firstId = calculateWithVerifiedOrder(requestKey, query, order);
        long firstJobId = Long.parseLong(firstId);
        String firstJson = jobs.findSucceededResultJson(firstJobId, TYPE).orElseThrow();
        assertThat(json.readValue(firstJson, ContributionMarginReportSnapshot.class).currencies().getFirst().totals())
            .isEqualTo(new Totals(2_000, 0, 0, 0, 0, 0, 0, Set.of(Reason.GOODS_COST_MISSING)));
        var first = getReport(firstId, OWNER, MemberRole.OWNER);
        String currency = "$.dataBody.currencies[0]";
        String totals = currency + ".totals";
        assertThat(first).hasStatusOk().bodyJson().extractingPath(totals + ".status.code").isEqualTo("INCOMPLETE");
        assertThat(first).bodyJson().extractingPath(totals + ".contributionMargin").isNull();
        assertThat(first).bodyJson().extractingPath(currency + ".salesRanking[*].productId").asArray().containsExactly("301");
        assertThat(first).bodyJson().extractingPath(currency + ".marginRanking").asArray().isEmpty();

        // #361은 미입력 유형의 첫 행에만 과거 적용 시작을 허용한다.
        Instant recordedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String goods = """
            {"costType":{"code":"GOODS"},"amount":{"amount":250,"currency":"KRW"},
             "effectiveFrom":"%s","recordedAt":"%s"}
            """.formatted(approvedAt, recordedAt);
        respondToSkuCosts(requestBody, approvedAt, goods + "," + packaging);

        String nextId = calculateWithVerifiedOrder(requestKey, query, order);
        assertThat(nextId).isNotEqualTo(firstId);
        String nextJson = jobs.findSucceededResultJson(Long.parseLong(nextId), TYPE).orElseThrow();
        assertThat(json.readValue(nextJson, ContributionMarginReportSnapshot.class).currencies().getFirst().totals())
            .isEqualTo(new Totals(2_000, 500, 0, 0, 0, 0, 0, Set.of()));
        var next = getReport(nextId, OWNER, MemberRole.OWNER);
        assertThat(next).hasStatusOk().bodyJson().extractingPath(totals + ".status.code").isEqualTo("COMPLETE");
        assertThat(next).bodyJson().extractingPath(totals + ".contributionMargin.amount").isEqualTo(1_500);
        assertThat(next).bodyJson().extractingPath(currency + ".marginRanking[*].productId").asArray().containsExactly("301");
        assertThat(jobs.findSucceededResultJson(firstJobId, TYPE)).contains(firstJson);
        var firstAgain = getReport(firstId, OWNER, MemberRole.OWNER);
        assertThat(firstAgain).hasStatusOk();
        assertThat(json.readTree(firstAgain.getResponse().getContentAsByteArray()).path("dataBody"))
            .isEqualTo(json.readTree(first.getResponse().getContentAsByteArray()).path("dataBody"));
        SKU_COST_SERVER.verify(2, postRequestedFor(urlEqualTo(SKU_COST_PATH)));
        SKU_COST_SERVER.verify(2, postRequestedFor(urlEqualTo(SKU_COST_PATH)).withRequestBody(equalToJson(requestBody)));
    }

    private static void respondToSkuCosts(String requestBody, Instant approvedAt, String costs) {
        SKU_COST_SERVER.stubFor(WireMock.post(urlEqualTo(SKU_COST_PATH)).withRequestBody(equalToJson(requestBody)).willReturn(okJson("""
            {"dataHeader":{"success":true},"dataBody":{"items":[{"skuId":"201","at":"%s","costs":[%s]}]}}
            """.formatted(approvedAt, costs))));
    }

    @Test
    void preservesMissingAndConfirmedZeroCostsForPartialCancellationsInOneReport() {
        var krw = CurrencyCode.KRW;
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), krw);
        var approved = orderFacts(1, krw, 1_000, 1, List.of());
        var confirmedZero = partiallyCanceledOrder(2, krw, 1_200);
        var missingCosts = partiallyCanceledOrder(3, krw, 3_000);
        var missingFee = partiallyCanceledOrder(4, krw, 2_500);
        var costClient = mock(SkuCostSnapshotClient.class);
        var feeClient = mock(PaymentFeeSnapshotClient.class);
        var adapter = new ContributionMarginSourceClientAdapter(costClient, feeClient, sourceResponses);
        String zeroCosts = """
            {"costType":{"code":"GOODS"},"amount":{"amount":0,"currency":"KRW"},"effectiveFrom":"%1$s","recordedAt":"%1$s"},
            {"costType":{"code":"PACKAGING"},"amount":{"amount":0,"currency":"KRW"},"effectiveFrom":"%1$s","recordedAt":"%1$s"}
            """.formatted(FROM);
        when(costClient.query(any())).thenReturn(Response.success(json.readValue("""
            {"items":[{"skuId":"201","at":"%1$s","costs":[%2$s]},
                      {"skuId":"202","at":"%1$s","costs":[%2$s]},
                      {"skuId":"204","at":"%1$s","costs":[%2$s]}]}
            """.formatted(FROM, zeroCosts), SkuCostSnapshotClient.Snapshot.class)));
        when(feeClient.getFees(anyList())).thenReturn(Response.success(json.readValue("""
            {"settlementEnabled":true,"items":[
                {"paymentId":"1001","feeStatus":{"code":"CONFIRMED"},"feeAmount":{"amount":0,"currency":"KRW"}},
                {"paymentId":"1002","feeStatus":{"code":"CONFIRMED"},"feeAmount":{"amount":0,"currency":"KRW"}},
                {"paymentId":"1003","feeStatus":{"code":"CONFIRMED"},"feeAmount":{"amount":0,"currency":"KRW"}}]}
            """, PaymentFeeSnapshotClient.Snapshot.class)));
        when(costsAndFees.findCosts(anyList())).thenAnswer(invocation -> adapter.findCosts(invocation.getArgument(0)));
        when(costsAndFees.findPaymentFees(anyList())).thenAnswer(invocation -> adapter.findPaymentFees(invocation.getArgument(0)));
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, krw.name()));
        long id = Long.parseLong(jobId);
        when(verifiedCohorts.load(attemptOf(id), eq(query))).thenReturn(new Cohort(query,
            Set.of(Approval.of(approved), Approval.of(confirmedZero), Approval.of(missingCosts), Approval.of(missingFee)),
            List.of(approved, confirmedZero, missingCosts, missingFee)));

        deliver(signal(jobId));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "SUCCEEDED"));
        var stored = json.readValue(jobs.findSucceededResultJson(id, TYPE).orElseThrow(), ContributionMarginReportSnapshot.class);
        assertThat(stored.currencies()).containsExactly(new ContributionMarginReportSnapshot.CurrencyRow(krw,
            new Totals(7_700, 0, 0, 0, 0, 0, 0, Set.of(Reason.GOODS_COST_MISSING, Reason.PACKAGING_COST_MISSING, Reason.FEE_UNAVAILABLE)),
            List.of(new ContributionMarginReportSnapshot.ProductRow(301, new Totals(1_000, 0, 0, 0, 0, 0, 0, Set.of())),
                new ContributionMarginReportSnapshot.ProductRow(302, new Totals(1_200, 0, 0, 0, 0, 0, 0, Set.of())),
                new ContributionMarginReportSnapshot.ProductRow(303,
                    new Totals(3_000, 0, 0, 0, 0, 0, 0, Set.of(Reason.GOODS_COST_MISSING, Reason.PACKAGING_COST_MISSING))),
                new ContributionMarginReportSnapshot.ProductRow(304, new Totals(2_500, 0, 0, 0, 0, 0, 0, Set.of(Reason.FEE_UNAVAILABLE))))));

        var body = assertThat(getReport(jobId, OWNER, MemberRole.OWNER)).hasStatusOk().bodyJson();
        String section = "$.dataBody.currencies[0]";
        String sales = section + ".salesRanking";
        String margin = section + ".marginRanking";
        body.extractingPath(section + ".totals.status.code").isEqualTo("INCOMPLETE");
        body.extractingPath(section + ".totals.contributionMargin").isNull();
        body.extractingPath(sales + "[*].productId").asArray().containsExactly("303", "304", "302", "301");
        body.extractingPath(sales + "[*].totals.merchandiseNetSales.amount").asArray().containsExactly(3_000, 2_500, 1_200, 1_000);
        for (String field : List.of("knownGoodsCost", "knownPackagingCost", "knownNetPaymentFee")) {
            body.extractingPath(sales + "[*].totals." + field + ".amount").asArray().containsExactly(0, 0, 0, 0);
            body.extractingPath(sales + "[*].totals." + field + ".currency").asArray().containsExactly("KRW", "KRW", "KRW", "KRW");
        }
        body.extractingPath(sales + "[*].totals.status.code").asArray().containsExactly("INCOMPLETE", "INCOMPLETE", "COMPLETE", "COMPLETE");
        body.extractingPath(sales + "[0].totals.reasons[*].code").asArray().containsExactly("GOODS_COST_MISSING", "PACKAGING_COST_MISSING");
        body.extractingPath(sales + "[0].totals.contributionMargin").isNull();
        body.extractingPath(sales + "[1].totals.reasons[*].code").asArray().containsExactly("FEE_UNAVAILABLE");
        body.extractingPath(sales + "[1].totals.contributionMargin").isNull();
        body.extractingPath(sales + "[2].totals.reasons").asArray().isEmpty();
        body.extractingPath(margin + "[*].productId").asArray().containsExactly("302", "301");
        body.extractingPath(margin + "[*].totals.contributionMargin.amount").asArray().containsExactly(1_200, 1_000);

        var costQuery = ArgumentCaptor.forClass(SkuCostSnapshotClient.Query.class);
        verify(costClient).query(costQuery.capture());
        assertThat(costQuery.getValue().items()).containsExactlyInAnyOrder(
            new Point(201, query.from()), new Point(202, query.from()), new Point(203, query.from()), new Point(204, query.from()));
        var paymentIds = ArgumentCaptor.<List<Long>>captor();
        verify(feeClient).getFees(paymentIds.capture());
        assertThat(paymentIds.getValue()).containsExactlyInAnyOrder(1_001L, 1_002L, 1_003L, 1_004L);
        verifyNoMoreInteractions(costClient, feeClient);
    }

    private static ContributionMarginOrderFacts partiallyCanceledOrder(long id, CurrencyCode currency, long price) {
        var refund = new RecordedRefund(900 + id, RefundKind.CANCELLATION, Money.of(price, currency), null, RestockState.NOT_APPLICABLE,
            List.of(new RefundItem(100 + id, 1, null)));
        return orderFacts(id, currency, price, 2, List.of(refund));
    }

    @Test
    void keepsCostAvailabilitySeparateAcrossSavedApprovalWindowsAndCurrencyFilters() {
        CurrencyCode krw = CurrencyCode.KRW;
        CurrencyCode usd = CurrencyCode.USD;
        Instant boundary = Instant.parse(TO);
        Instant beforeBoundary = boundary.minus(1, ChronoUnit.MICROS);
        Instant followingEnd = boundary.plus(Duration.ofDays(1));
        var earlierKrw = new Query(Instant.parse(FROM), boundary, krw);
        var followingKrw = new Query(boundary, followingEnd, krw);
        var followingUsd = new Query(boundary, followingEnd, usd);
        // 같은 상품의 다른 SKU를 사용해 확정된 원가 이력을 지우지 않고 원천 누락을 만든다.
        var confirmed = scopedCostOrder(1, 201, beforeBoundary, krw, 1_000);
        var missing = scopedCostOrder(2, 203, boundary, krw, 2_200);
        var provisional = scopedCostOrder(3, 202, boundary, usd, 2_000);
        var confirmedKey = new CostKey(201, beforeBoundary);
        var missingKey = new CostKey(203, boundary);
        var provisionalKey = new CostKey(202, boundary);
        var confirmedZero = cost(0, krw, beforeBoundary);
        when(costsAndFees.findCosts(List.of(confirmedKey))).thenReturn(Map.of(confirmedKey, new Costs(confirmedZero, confirmedZero)));
        when(costsAndFees.findCosts(List.of(missingKey))).thenReturn(Map.of(missingKey, new Costs(null, cost(40, krw, boundary))));
        when(costsAndFees.findCosts(List.of(provisionalKey))).thenReturn(
            Map.of(provisionalKey, new Costs(cost(100, usd, boundary), cost(0, usd, boundary))));
        when(costsAndFees.findPaymentFees(List.of(1_001L))).thenReturn(Map.of(1_001L, fee(FeeStatus.CONFIRMED, 0, krw)));
        when(costsAndFees.findPaymentFees(List.of(1_002L))).thenReturn(
            Map.of(1_002L, new PaymentFee(FeeAvailability.PROVIDED, new Fee(FeeStatus.UNAVAILABLE, null, null))));
        when(costsAndFees.findPaymentFees(List.of(1_003L))).thenReturn(Map.of(1_003L, fee(FeeStatus.PROVISIONAL, 0, usd)));

        String missingId = calculateWithVerifiedOrder(UUID.randomUUID().toString(), followingKrw, missing);
        String confirmedId = calculateWithVerifiedOrder(UUID.randomUUID().toString(), earlierKrw, confirmed);
        String provisionalId = calculateWithVerifiedOrder(UUID.randomUUID().toString(), followingUsd, provisional);

        assertStoredCostEvidence(provisionalId, followingUsd,
            new Totals(2_000, 100, 0, 0, 0, 0, 0, Set.of(Reason.FEE_PROVISIONAL)), "ESTIMATED", 1_900);
        assertStoredCostEvidence(missingId, followingKrw,
            new Totals(2_200, 0, 40, 0, 0, 0, 0, Set.of(Reason.GOODS_COST_MISSING, Reason.FEE_UNAVAILABLE)), "INCOMPLETE", null);
        assertStoredCostEvidence(confirmedId, earlierKrw,
            new Totals(1_000, 0, 0, 0, 0, 0, 0, Set.of()), "COMPLETE", 1_000);

        verify(verifiedCohorts).load(attemptOf(Long.parseLong(confirmedId)), eq(earlierKrw));
        verify(verifiedCohorts).load(attemptOf(Long.parseLong(missingId)), eq(followingKrw));
        verify(verifiedCohorts).load(attemptOf(Long.parseLong(provisionalId)), eq(followingUsd));
        verify(costsAndFees).findCosts(List.of(confirmedKey));
        verify(costsAndFees).findCosts(List.of(missingKey));
        verify(costsAndFees).findCosts(List.of(provisionalKey));
        verify(costsAndFees).findPaymentFees(List.of(1_001L));
        verify(costsAndFees).findPaymentFees(List.of(1_002L));
        verify(costsAndFees).findPaymentFees(List.of(1_003L));
        verifyNoMoreInteractions(verifiedCohorts, costsAndFees);
    }

    @Test
    void appliesALateConfirmedFeeOnlyToTheNewReportOfThePartiallyCanceledPeriod() {
        CurrencyCode krw = CurrencyCode.KRW;
        Instant boundary = Instant.parse(TO);
        var period = new Query(Instant.parse(FROM), boundary, krw);
        var adjacent = new Query(boundary, boundary.plus(Duration.ofDays(1)), krw);
        // 2개 중 1개가 부분취소된 주문이다. 수수료는 원승인 결제 ID로만 대조한다.
        var canceled = partiallyCanceledOrder(1, krw, 1_200);
        // 재집계 때 원천은 같은 부분취소를 한 번 더 전달한다.
        var redelivered = new ContributionMarginOrderFacts(canceled.orderId(), canceled.paymentId(), canceled.approvedAt(), krw,
            canceled.itemsAmount(), canceled.shippingFee(), canceled.totalAmount(), canceled.lines(),
            List.of(canceled.refunds().getFirst(), canceled.refunds().getFirst()));
        // 인접 기간의 이미 발급된 리포트가 뒤 작업으로 바뀌지 않는지 함께 본다.
        var neighbor = scopedCostOrder(2, 202, boundary, krw, 2_000);
        var canceledKey = new CostKey(201, period.from());
        var neighborKey = new CostKey(202, boundary);
        when(costsAndFees.findCosts(List.of(canceledKey))).thenReturn(
            Map.of(canceledKey, new Costs(cost(300, krw, period.from()), cost(50, krw, period.from()))));
        when(costsAndFees.findCosts(List.of(neighborKey))).thenReturn(
            Map.of(neighborKey, new Costs(cost(100, krw, boundary), cost(0, krw, boundary))));
        // 부분취소가 PG 정산에 반영되기 전에는 잠정 수수료를 받고, 취소분 수수료 환급이 반영된 뒤 줄어든 순수수료가 확정된다.
        when(costsAndFees.findPaymentFees(List.of(1_001L))).thenReturn(Map.of(1_001L, fee(FeeStatus.PROVISIONAL, 45, krw)))
            .thenReturn(Map.of(1_001L, fee(FeeStatus.CONFIRMED, 30, krw)));
        when(costsAndFees.findPaymentFees(List.of(1_002L))).thenReturn(Map.of(1_002L, fee(FeeStatus.CONFIRMED, 40, krw)));
        String requestKey = UUID.randomUUID().toString();

        String provisionalId = calculateWithVerifiedOrder(requestKey, period, canceled);
        String neighborId = calculateWithVerifiedOrder(UUID.randomUUID().toString(), adjacent, neighbor);
        var provisionalTotals = new Totals(1_200, 300, 50, 45, 0, 0, 0, Set.of(Reason.FEE_PROVISIONAL));
        var neighborTotals = new Totals(2_000, 100, 0, 40, 0, 0, 0, Set.of());
        assertStoredCostEvidence(provisionalId, period, provisionalTotals, "ESTIMATED", 805);
        assertStoredCostEvidence(neighborId, adjacent, neighborTotals, "COMPLETE", 1_860);
        String provisionalJson = jobs.findSucceededResultJson(Long.parseLong(provisionalId), TYPE).orElseThrow();
        String neighborJson = jobs.findSucceededResultJson(Long.parseLong(neighborId), TYPE).orElseThrow();
        var provisionalDetail = getReport(provisionalId, OWNER, MemberRole.OWNER);
        var neighborDetail = getReport(neighborId, OWNER, MemberRole.OWNER);

        // 같은 승인 기간의 재집계는 새 작업이 되어 확정 수수료만 반영하고, 재전달된 부분취소를 다시 차감하지 않는다.
        String confirmedId = calculateWithVerifiedOrder(requestKey, period, redelivered);
        assertThat(confirmedId).isNotIn(provisionalId, neighborId);
        assertStoredCostEvidence(confirmedId, period, new Totals(1_200, 300, 50, 30, 0, 0, 0, Set.of()), "COMPLETE", 820);

        assertThat(jobs.findSucceededResultJson(Long.parseLong(provisionalId), TYPE)).hasValue(provisionalJson);
        assertThat(jobs.findSucceededResultJson(Long.parseLong(neighborId), TYPE)).hasValue(neighborJson);
        for (var issued : List.of(Map.entry(provisionalId, provisionalDetail), Map.entry(neighborId, neighborDetail))) {
            var again = getReport(issued.getKey(), OWNER, MemberRole.OWNER);
            assertThat(again).hasStatusOk();
            assertThat(json.readTree(again.getResponse().getContentAsByteArray()).path("dataBody"))
                .isEqualTo(json.readTree(issued.getValue().getResponse().getContentAsByteArray()).path("dataBody"));
        }

        // 상세 재조회는 저장 결과만 읽고 원천을 다시 부르지 않는다.
        verify(verifiedCohorts).load(attemptOf(Long.parseLong(provisionalId)), eq(period));
        verify(verifiedCohorts).load(attemptOf(Long.parseLong(neighborId)), eq(adjacent));
        verify(verifiedCohorts).load(attemptOf(Long.parseLong(confirmedId)), eq(period));
        verify(costsAndFees, times(2)).findCosts(List.of(canceledKey));
        verify(costsAndFees).findCosts(List.of(neighborKey));
        verify(costsAndFees, times(2)).findPaymentFees(List.of(1_001L));
        verify(costsAndFees).findPaymentFees(List.of(1_002L));
        verifyNoMoreInteractions(verifiedCohorts, costsAndFees);
        assertOneNotice(OWNER, provisionalId, "JOB_SUCCEEDED");
        assertOneNotice(OWNER, neighborId, "JOB_SUCCEEDED");
        assertOneNotice(OWNER, confirmedId, "JOB_SUCCEEDED");
    }

    private static ContributionMarginOrderFacts scopedCostOrder(long orderId, long skuId, Instant approvedAt, CurrencyCode currency, long sales) {
        var amount = Money.of(sales, currency);
        var line = new SaleLine(orderId + 100, 301, skuId, amount, 1);
        return new ContributionMarginOrderFacts(orderId, orderId + 1_000, approvedAt, currency, amount, Money.zero(currency), amount,
            List.of(new ContributionMarginOrderFacts.Line(line, amount)), List.of());
    }

    private void assertStoredCostEvidence(String jobId, Query query, Totals expected, String status, Integer margin) {
        long id = Long.parseLong(jobId);
        String stored = jobs.findSucceededResultJson(id, TYPE).orElseThrow();
        var snapshot = json.readValue(stored, ContributionMarginReportSnapshot.class);
        assertThat(snapshot.reportId()).isEqualTo(id);
        assertThat(snapshot.query()).isEqualTo(query);
        assertThat(snapshot.currencies()).containsExactly(new ContributionMarginReportSnapshot.CurrencyRow(query.currency(), expected,
            List.of(new ContributionMarginReportSnapshot.ProductRow(301, expected))));

        var detail = getReport(jobId, OWNER, MemberRole.OWNER);
        assertThat(detail).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = assertThat(detail).bodyJson();
        body.extractingPath("$.dataBody.reportId").isEqualTo(jobId);
        body.extractingPath("$.dataBody.from").isEqualTo(query.from().toString());
        body.extractingPath("$.dataBody.to").isEqualTo(query.to().toString());
        body.extractingPath("$.dataBody.currency").isEqualTo(query.currency().name());
        body.extractingPath("$.dataBody.currencies[*].currency").asArray().containsExactly(query.currency().name());
        String section = "$.dataBody.currencies[0]";
        String amounts = section + ".totals";
        body.extractingPath(amounts + ".merchandiseNetSales.amount").isEqualTo(Math.toIntExact(expected.merchandiseNetSales()));
        body.extractingPath(amounts + ".knownGoodsCost.amount").isEqualTo(Math.toIntExact(expected.goodsCost()));
        body.extractingPath(amounts + ".knownPackagingCost.amount").isEqualTo(Math.toIntExact(expected.packagingCost()));
        body.extractingPath(amounts + ".knownNetPaymentFee.amount").isEqualTo(Math.toIntExact(expected.pgFee()));
        for (String field : List.of("merchandiseNetSales", "knownGoodsCost", "knownPackagingCost", "knownNetPaymentFee")) {
            body.extractingPath(amounts + "." + field + ".currency").isEqualTo(query.currency().name());
        }
        body.extractingPath(amounts + ".status.code").isEqualTo(status);
        body.extractingPath(amounts + ".reasons[*].code").asArray()
            .containsExactlyInAnyOrderElementsOf(expected.reasons().stream().map(Reason::name).toList());
        if (margin == null) {
            body.extractingPath(amounts + ".contributionMargin").isNull();
        } else {
            body.extractingPath(amounts + ".contributionMargin.amount").isEqualTo(margin);
            body.extractingPath(amounts + ".contributionMargin.currency").isEqualTo(query.currency().name());
        }
        body.extractingPath(section + ".salesRanking[*].productId").asArray().containsExactly("301");
        var currencyDetail = json.readTree(detail.getResponse().getContentAsByteArray()).at("/dataBody/currencies/0");
        assertThat(currencyDetail.at("/salesRanking/0/totals")).isEqualTo(currencyDetail.path("totals"));
        var marginRanking = body.extractingPath(section + ".marginRanking[*].productId").asArray();
        if ("COMPLETE".equals(status)) {
            marginRanking.containsExactly("301");
        } else {
            marginRanking.isEmpty();
        }
    }

    @Test
    void rejectsTheWholeJobWhenAnOrderRequiresDiscountAllocation() {
        var krw = CurrencyCode.KRW;
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), krw);
        var valid = orderFacts(1, krw, 400, 1, List.of());
        var sale = new SaleLine(102, 302, 202L, Money.of(400, krw), 2);
        var discountedTotal = Money.of(750, krw);
        var discounted = new ContributionMarginOrderFacts(2, 1_002, query.from(), krw, discountedTotal, Money.zero(krw),
            discountedTotal, List.of(new ContributionMarginOrderFacts.Line(sale, discountedTotal)), List.of());
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, krw.name()));
        long id = Long.parseLong(jobId);
        when(verifiedCohorts.load(attemptOf(id), eq(query))).thenReturn(new Cohort(query, Set.of(Approval.of(valid), Approval.of(discounted)),
            List.of(valid, discounted)));

        deliver(signal(jobId));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jobs.findById(id)).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(JobStatus.FAILED);
            assertThat(job.attempt()).isEqualTo(1);
            assertThat(job.errorCode()).isEqualTo("MARGIN_COHORT_REJECTED");
            assertThat(job.resultJson()).isNull();
        }));
        assertThat(jobs.findSucceededResultJson(id, TYPE)).isEmpty();
        assertError(getReport(jobId, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
        assertOneNotice(OWNER, jobId, "JOB_FAILED");
        assertOneNotice(OWNER, jobId, "JOB_SUCCEEDED", 0);
        verifyNoInteractions(costsAndFees);
    }

    private String calculateWithVerifiedOrder(String requestKey, Query query, ContributionMarginOrderFacts order) {
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, requestKey, query.from().toString(), query.to().toString(), query.currency().name()));
        when(verifiedCohorts.load(attemptOf(Long.parseLong(jobId)), eq(query)))
            .thenReturn(new Cohort(query, Set.of(Approval.of(order)), List.of(order)));
        deliver(signal(jobId));
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertStatus(getJob(jobId, OWNER, MemberRole.OWNER), "SUCCEEDED"));
        return jobId;
    }

    private static void assertPartialReturnAmounts(MvcTestResult detail) {
        String totals = "$.dataBody.currencies[0].totals";
        assertThat(detail).hasStatusOk().bodyJson().extractingPath("$.dataBody.currencies[0].currency").isEqualTo("KRW");
        assertThat(detail).bodyJson().extractingPath(totals + ".merchandiseNetSales.amount").isEqualTo(2_000);
        assertThat(detail).bodyJson().extractingPath(totals + ".knownGoodsCost.amount").isEqualTo(600);
        assertThat(detail).bodyJson().extractingPath(totals + ".knownNetPaymentFee.amount").isEqualTo(-25);
        assertThat(detail).bodyJson().extractingPath(totals + ".netShippingRevenue.amount").isEqualTo(300);
        assertThat(detail).bodyJson().extractingPath(totals + ".returnDeductionRevenue.amount").isEqualTo(80);
    }

    private static ContributionMarginOrderFacts orderFacts(long id, CurrencyCode currency, long price, int quantity, List<RecordedRefund> refunds) {
        Money unitPrice = Money.of(price, currency);
        Money items = unitPrice.times(quantity);
        var line = new SaleLine(id + 100, id + 300, id + 200, unitPrice, quantity);
        return new ContributionMarginOrderFacts(id, id + 1_000, Instant.parse(FROM), currency, items, Money.zero(currency), items,
            List.of(new ContributionMarginOrderFacts.Line(line, items)), refunds);
    }

    private static ContributionMarginReportAttempt attemptOf(long jobId) {
        return argThat(attempt -> attempt != null && attempt.jobId() == jobId);
    }

    private static Cost cost(long amount, CurrencyCode currency, Instant at) {
        return new Cost(Money.of(amount, currency), at, at);
    }

    private static PaymentFee fee(FeeStatus status, long amount, CurrencyCode currency) {
        return new PaymentFee(FeeAvailability.PROVIDED, new Fee(status, amount, currency));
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
        assertThat(result).bodyJson().extractingPath(won + ".totals.merchandiseNetSales.amount").isEqualTo(5_450);
        assertThat(result).bodyJson().extractingPath(won + ".totals.knownGoodsCost.amount").isEqualTo(1_110);
        assertThat(result).bodyJson().extractingPath(won + ".totals.status.code").isEqualTo("INCOMPLETE");
        assertThat(result).bodyJson().extractingPath(won + ".totals.reasons[*].code").asArray()
            .containsExactlyInAnyOrder("GOODS_COST_MISSING", "FEE_PROVISIONAL");
        assertThat(result).bodyJson().extractingPath(won + ".totals.contributionMargin").isNull();

        String missing = won + ".salesRanking[0].totals";
        assertThat(result).bodyJson().extractingPath(missing + ".knownGoodsCost.amount").isEqualTo(0);
        assertThat(result).bodyJson().extractingPath(missing + ".status.code").isEqualTo("INCOMPLETE");
        assertThat(result).bodyJson().extractingPath(missing + ".reasons[*].code").asArray().containsExactly("GOODS_COST_MISSING");
        assertThat(result).bodyJson().extractingPath(missing + ".contributionMargin").isNull();

        String estimated = won + ".salesRanking[1].totals";
        assertThat(result).bodyJson().extractingPath(estimated + ".knownNetPaymentFee.amount").isEqualTo(20);
        assertThat(result).bodyJson().extractingPath(estimated + ".status.code").isEqualTo("ESTIMATED");
        assertThat(result).bodyJson().extractingPath(estimated + ".reasons[*].code").asArray().containsExactly("FEE_PROVISIONAL");
        assertThat(result).bodyJson().extractingPath(estimated + ".contributionMargin.amount").isEqualTo(1_120);

        String wonLeader = won + ".marginRanking[0].totals";
        assertThat(result).bodyJson().extractingPath(wonLeader + ".knownPackagingCost.amount").isEqualTo(0);
        assertThat(result).bodyJson().extractingPath(wonLeader + ".reasons").asArray().isEmpty();
        assertThat(result).bodyJson().extractingPath(wonLeader + ".contributionMargin.amount").isEqualTo(900);
        assertThat(result).bodyJson().extractingPath(wonLeader + ".contributionMargin.currency").isEqualTo("KRW");
        assertThat(result).bodyJson().extractingPath(won + ".marginRanking[2].totals.knownNetPaymentFee.amount").isEqualTo(-15);

        String dollar = "$.dataBody.currencies[1]";
        assertThat(result).bodyJson().extractingPath(dollar + ".salesRanking[*].productId").asArray().containsExactly("11");
        assertThat(result).bodyJson().extractingPath(dollar + ".marginRanking[*].productId").asArray().containsExactly("11");
        assertThat(result).bodyJson().extractingPath(dollar + ".totals.merchandiseNetSales.amount").isEqualTo(500);
        assertThat(result).bodyJson().extractingPath(dollar + ".totals.knownGoodsCost.amount").isEqualTo(800);
        assertThat(result).bodyJson().extractingPath(dollar + ".totals.knownGoodsCost.currency").isEqualTo("USD");
        assertThat(result).bodyJson().extractingPath(dollar + ".marginRanking[0].totals.contributionMargin.amount").isEqualTo(-300);
        assertThat(result).bodyJson().extractingPath(dollar + ".marginRanking[0].totals.contributionMargin.currency").isEqualTo("USD");
        assertThat(result).bodyJson().doesNotHavePath("$.dataBody.resultJson");
        assertThat(result).bodyJson().extractingPath("$.dataBody.notices").asArray().containsExactly(
            "광고비·고정비·실제 택배비·판매자 부담 반품 배송비는 집계에서 제외됩니다.", "공헌이익은 회계 순이익과 다른 지표입니다.",
            "이 리포트는 발급한 뒤 바뀌지 않습니다. 승인·환불이 늦게 반영되거나, 수수료가 확정되거나 다시 잠정이 되거나, 빠진 원가를 등록하면 "
                + "같은 기간으로 새 리포트를 만들어 주세요.");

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
        for (String defect : List.of("version", "period", "currency", "reportId", "trailing")) {
            String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, "KRW"));
            var valid = (ObjectNode) json.valueToTree(ContributionMarginReportSnapshot.capture(Long.parseLong(jobId), query, calculatedEmpty));
            String invalid = switch (defect) {
                case "version" -> valid.put("version", 2).toString();
                case "period" -> {
                    ((ObjectNode) valid.get("query")).put("from", Instant.parse(FROM).plus(1, ChronoUnit.MICROS).toString());
                    yield valid.toString();
                }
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
        assertThat(successfulEmpty).bodyJson().extractingPath("$.dataBody.notices").asArray().hasSize(3);
    }

    @Test
    void capturesBothTopTwentySetsFromTheEntireResult() {
        var krw = CurrencyCode.KRW;
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), krw);
        // 두 순위의 20위 동률에서 사전순과 상대 순위 기준은 모두 더 큰 상품 ID를 고른다.
        var orders = IntStream.rangeClosed(1, 50).mapToObj(id -> switch (id) {
            case 20 -> costOrder(id, 999, krw, 120, 40L, 0, FeeStatus.CONFIRMED);
            case 21 -> costOrder(id, 1_000, krw, 121, 41L, 0, FeeStatus.CONFIRMED);
            case 30 -> costOrder(id, 100, krw, 131, 61L, 0, FeeStatus.CONFIRMED);
            case 31 -> costOrder(id, 99, krw, 131, 62L, 0, FeeStatus.CONFIRMED);
            default -> costOrder(id, id, krw, 100 + id, 2L * id, 0, FeeStatus.CONFIRMED);
        }).toList();
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, "KRW"));
        long id = Long.parseLong(jobId);
        var snapshot = ContributionMarginReportSnapshot.capture(id, query, new ContributionMarginCalculator().calculate(orders));
        finishWithResult(jobId, json.writeValueAsString(snapshot));

        var salesProductIds = IntStream.concat(IntStream.iterate(50, productId -> productId - 1).limit(19), IntStream.of(99)).boxed().toList();
        var marginProductIds = IntStream.concat(IntStream.rangeClosed(1, 19), IntStream.of(999)).boxed().toList();
        var storedProductIds = Stream.concat(salesProductIds.stream(), marginProductIds.stream()).toList();
        assertThat(jobs.findSucceededResultJson(id, TYPE)).hasValueSatisfying(stored -> {
            var products = json.readTree(stored).at("/currencies/0/products");
            assertThat(products.valueStream().map(row -> row.path("productId").asInt()).toList())
                .containsExactlyInAnyOrderElementsOf(storedProductIds);
        });

        var result = getReport(jobId, OWNER, MemberRole.OWNER);
        String won = "$.dataBody.currencies[0]";
        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.dataBody.currency").isEqualTo("KRW");
        assertThat(result).bodyJson().extractingPath(won + ".totals.merchandiseNetSales.amount").isEqualTo(6_276);
        assertThat(result).bodyJson().extractingPath(won + ".totals.contributionMargin.amount").isEqualTo(3_726);
        assertThat(result).bodyJson().extractingPath(won + ".salesRanking[*].productId").asArray()
            .containsExactlyElementsOf(salesProductIds.stream().map(String::valueOf).toList());
        assertThat(result).bodyJson().extractingPath(won + ".marginRanking[*].productId").asArray()
            .containsExactlyElementsOf(marginProductIds.stream().map(String::valueOf).toList());
        assertThat(result).bodyJson().extractingPath(won + ".salesRanking[19].rank").isEqualTo(20);
        assertThat(result).bodyJson().extractingPath(won + ".marginRanking[19].rank").isEqualTo(20);

        String salesLeader = won + ".salesRanking[0].totals";
        String marginLeader = won + ".marginRanking[0].totals";
        assertThat(result).bodyJson().extractingPath(salesLeader + ".merchandiseNetSales.amount").isEqualTo(150);
        assertThat(result).bodyJson().extractingPath(salesLeader + ".knownGoodsCost.amount").isEqualTo(100);
        assertThat(result).bodyJson().extractingPath(salesLeader + ".contributionMargin.amount").isEqualTo(50);
        assertThat(result).bodyJson().extractingPath(marginLeader + ".merchandiseNetSales.amount").isEqualTo(101);
        assertThat(result).bodyJson().extractingPath(marginLeader + ".knownGoodsCost.amount").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath(marginLeader + ".contributionMargin.amount").isEqualTo(99);
    }

    @ParameterizedTest(name = "요청 통화 {0}, 추가 결과 통화 {1}")
    @CsvSource({"KRW, USD", ", KRW"})
    void rejectsOutOfScopeOrDuplicateCurrencyRowsInAStoredResult(CurrencyCode requestedCurrency, CurrencyCode extraCurrency) {
        var query = new Query(Instant.parse(FROM), Instant.parse(TO), requestedCurrency);
        var calculation = new ContributionMarginCalculator().calculate(List.of(
            costOrder(1, 11, CurrencyCode.KRW, 1_200, 800L, 0, FeeStatus.CONFIRMED)));
        String requested = requestedCurrency == null ? null : requestedCurrency.name();
        String jobId = acceptedId(post(OWNER, MemberRole.OWNER, UUID.randomUUID().toString(), FROM, TO, requested));
        long id = Long.parseLong(jobId);
        var snapshot = ContributionMarginReportSnapshot.capture(id, query, calculation);
        var stored = (ObjectNode) json.valueToTree(snapshot);
        var currencies = stored.withArray("currencies");
        var extraRow = (ObjectNode) currencies.get(0).deepCopy();
        currencies.add(extraRow.put("currency", extraCurrency.name()));
        String storedJson = stored.toString();
        finishWithResult(jobId, storedJson);

        assertThat(jobs.findSucceededResultJson(id, TYPE)).hasValueSatisfying(result ->
            assertThat(json.readTree(result)).isEqualTo(json.readTree(storedJson)));
        assertError(getReport(jobId, OWNER, MemberRole.OWNER), 404, "CONTRIBUTION_MARGIN_004");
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
        var messages = signals(jobId);
        assertThat(messages).hasSize(1);
        return messages.getFirst();
    }

    private List<JobRunMessage> signals(String jobId) {
        var payloads = jdbc.queryForList("select payload from operations.outbox where event_type = ? and aggregate_id = ?",
            String.class, JobRunMessage.EVENT_TYPE, jobId);
        List<JobRunMessage> messages = payloads.stream().map(payload -> envelopes.payload(envelopes.decode(payload), JobRunMessage.class)).toList();
        assertThat(messages).extracting(JobRunMessage::jobId).containsOnly(jobId);
        return messages;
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
        VerifiedContributionMarginCohortPort verifiedContributionMarginCohortPort() {
            return mock(VerifiedContributionMarginCohortPort.class);
        }
    }
}
