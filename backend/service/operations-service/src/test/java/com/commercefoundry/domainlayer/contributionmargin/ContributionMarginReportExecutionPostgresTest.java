package com.commercefoundry.domainlayer.contributionmargin;

import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportJob.TYPE;
import static com.commercefoundry.domainlayer.contributionmargin.support.ContributionMarginCohortFixtures.cancellation;
import static com.commercefoundry.domainlayer.contributionmargin.support.ContributionMarginCohortFixtures.discounted;
import static com.commercefoundry.domainlayer.contributionmargin.support.ContributionMarginCohortFixtures.observation;
import static com.commercefoundry.domainlayer.contributionmargin.support.ContributionMarginCohortFixtures.order;
import static com.commercefoundry.domainlayer.contributionmargin.support.ContributionMarginCohortFixtures.paymentIdOf;
import static com.commercefoundry.domainlayer.contributionmargin.support.ContributionMarginCohortFixtures.references;
import static com.commercefoundry.domainlayer.contributionmargin.support.ContributionMarginCohortFixtures.returnWithUnknownRestock;
import static com.commercefoundry.domainlayer.contributionmargin.support.ContributionMarginCohortFixtures.skuIdOf;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RecordedRefund;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RefundItem;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RestockState;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportAttempt;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Observation;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.Cost;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.CostKey;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.Costs;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.FeeAvailability;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.PaymentFee;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportExecutionGate;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Fee;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.FeeStatus;
import com.commercefoundry.domainlayer.job.application.info.JobDispatchResult;
import com.commercefoundry.domainlayer.job.application.port.in.JobLeaseSweepUseCase;
import com.commercefoundry.domainlayer.job.application.port.in.JobWorkerUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException.Reason;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 접수부터 실제 작업 엔진, 증거 고정, 상세 조회까지 잇는다. 결제 승인·주문 스냅숏·원가와 수수료 포트만 대역이다.
 * 회수 시점을 시험이 정하도록 정기 lease 회수는 시작하지 않게 미룬다.
 */
@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "commerce.messaging.enabled=false",
    "operations.jobs.worker.enabled=true",
    "operations.jobs.lease-sweep.initial-delay=1h",
    "operations.jobs.planner.enabled=false",
    "operations.contribution-margin.report.execution-enabled=true",
    "ai.enabled=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ContributionMarginReportExecutionPostgresTest {

    private static final String PATH = "/api/v1/admin/reports/contribution-margins";
    private static final String EVIDENCE = "operations.contribution_margin_cohort_evidence";
    private static final Instant FROM = Instant.parse("2026-05-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-06-01T00:00:00Z");
    private static final Query ALL = new Query(FROM, TO, null);
    private static final long OWNER = 3631L;
    private static final long BLOUSE = 1L;
    private static final long SKIRT = 2L;
    private static final Duration LEASE = Duration.ofMinutes(5);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private MockMvcTester mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobWorkerUseCase worker;
    @Autowired private JobLeaseSweepUseCase leases;
    @Autowired private JobRunProcessor jobRuns;
    @Autowired private TransactionTemplate transactions;
    @Autowired private VerifiedContributionMarginCohortPort cohorts;
    @MockitoBean private ContributionMarginPaymentApprovalSourcePort approvals;
    @MockitoBean private ContributionMarginOrderCohortSourcePort orders;
    @MockitoBean private ContributionMarginSourcesPort costsAndFees;
    @MockitoSpyBean private ContributionMarginReportExecutionGate gate;

    private volatile List<ContributionMarginOrderFacts> ledger;
    private volatile Map<Long, PaymentFee> fees;
    private volatile Map<CostKey, Costs> costs;

    @BeforeEach
    void confirmedSources() {
        ledger = List.of(blouse(), skirt());
        costs = Map.of(costKey(BLOUSE), costs(300, 10, KRW), costKey(SKIRT), costs(100, 10, KRW));
        fees = Map.of(paymentIdOf(BLOUSE), fee(FeeStatus.CONFIRMED, 36, KRW), paymentIdOf(SKIRT), fee(FeeStatus.CONFIRMED, 24, KRW));
        when(approvals.findApprovals(any())).thenAnswer(call -> references(ledger));
        onObserve(call -> observation(call.getArgument(0), call.getArgument(1), ledger));
        when(costsAndFees.findCosts(anyList())).thenAnswer(call -> costs);
        when(costsAndFees.findPaymentFees(anyList())).thenAnswer(call -> fees);
    }

    @Test
    @DisplayName("수수료 장애 뒤 재시도는 처음 고정한 주문으로 끝나 새 환불을 빼지 않고, 다음 리포트가 그 환불을 한 번만 뺀다")
    void retryKeepsThePinnedOrdersAndTheNextReportDeductsTheRefundOnce() {
        when(costsAndFees.findPaymentFees(anyList())).thenThrow(new ContributionMarginSourceFailure(Kind.UNAVAILABLE)).thenAnswer(call -> fees);
        long first = register();
        deliver(first, 0);
        awaitJob(first, job -> job.status() == JobStatus.QUEUED && job.attempt() == 1);
        String pinned = evidenceBody(first);
        assertNotices(first, 0, 0);

        // 재시도 사이에 블라우스가 전액 취소되고 PG 수수료도 돌아온다. 같은 취소가 원천에 두 번 실린다.
        var canceled = cancellation(901, BLOUSE, 1, Money.of(1_200, KRW));
        ledger = List.of(order(BLOUSE, FROM, KRW, 1_200, 1, canceled, canceled), skirt());
        fees = Map.of(paymentIdOf(BLOUSE), fee(FeeStatus.CONFIRMED, 0, KRW), paymentIdOf(SKIRT), fee(FeeStatus.CONFIRMED, 24, KRW));
        deliver(first, 1);

        awaitStatus(first, JobStatus.SUCCEEDED);
        assertThat(jobs.findById(first).orElseThrow().attempt()).isEqualTo(2);
        verify(orders, times(1)).observe(any(), anyList());
        assertThat(evidenceBody(first)).isEqualTo(pinned);
        assertThat(jdbc.queryForObject("select pinned_attempt from " + EVIDENCE + " where job_id = ?", Integer.class, first)).isOne();
        // 주문·환불은 고정하지만 수수료는 실행 시점 값이다. 환불 전 매출 2,000원에 환급된 수수료가 함께 놓인다.
        assertTotals(currency(detail(first), 0), "COMPLETE", 2_000, 500, 30, 24, 1_446);
        assertNotices(first, 1, 0);

        long next = register();
        run(next);
        assertTotals(currency(detail(next), 0), "COMPLETE", 800, 200, 20, 24, 556);
        assertTotals(currency(detail(first), 0), "COMPLETE", 2_000, 500, 30, 24, 1_446);
    }

    @Test
    @DisplayName("수수료가 다시 잠정이 되고 환불이 늦게 반영되거나 그 수수료가 확정돼도 발급한 리포트는 그대로이고 새 리포트에만 반영된다")
    void issuedReportsNeverChange() {
        long issued = register();
        run(issued);
        String stored = resultJson(issued);
        JsonNode shown = detail(issued);
        assertTotals(currency(shown, 0), "COMPLETE", 2_000, 500, 30, 60, 1_410);

        ledger = List.of(blouse(), order(SKIRT, FROM, KRW, 400, 2, cancellation(902, SKIRT, 1, Money.of(400, KRW))));
        fees = Map.of(paymentIdOf(BLOUSE), fee(FeeStatus.PROVISIONAL, 40, KRW), paymentIdOf(SKIRT), fee(FeeStatus.CONFIRMED, 12, KRW));
        long estimated = register();
        run(estimated);
        JsonNode estimatedDetail = detail(estimated);
        assertTotals(currency(estimatedDetail, 0), "ESTIMATED", 1_600, 400, 20, 52, 1_128);
        assertThat(reasons(currency(estimatedDetail, 0))).containsExactly("FEE_PROVISIONAL");

        fees = Map.of(paymentIdOf(BLOUSE), fee(FeeStatus.CONFIRMED, 38, KRW), paymentIdOf(SKIRT), fee(FeeStatus.CONFIRMED, 12, KRW));
        long settled = register();
        run(settled);
        assertTotals(currency(detail(settled), 0), "COMPLETE", 1_600, 400, 20, 50, 1_130);
        assertThat(reasons(currency(detail(settled), 0))).isEmpty();

        assertThat(resultJson(issued)).isEqualTo(stored);
        assertThat(detail(issued)).isEqualTo(shown);
        assertThat(detail(estimated)).isEqualTo(estimatedDetail);
        assertThat(shown.path("notices")).hasSize(3);
        assertThat(shown.path("notices").path(2).stringValue()).contains("발급한 뒤 바뀌지 않습니다", "새 리포트");
    }

    @Test
    @DisplayName("빠졌던 원가를 등록해도 발급한 미완성 리포트는 그대로이고 새 리포트가 확정된다")
    void registeredCostCompletesOnlyANewReport() {
        costs = Map.of(costKey(BLOUSE), new Costs(null, cost(10, KRW)), costKey(SKIRT), costs(100, 10, KRW));
        long incomplete = register();
        run(incomplete);
        JsonNode shown = detail(incomplete);
        var totals = currency(shown, 0).path("totals");
        assertThat(totals.path("status").path("code").stringValue()).isEqualTo("INCOMPLETE");
        assertThat(totals.path("knownGoodsCost").path("amount").longValue()).isEqualTo(200);
        assertThat(totals.path("contributionMargin").isNull()).isTrue();
        assertThat(reasons(currency(shown, 0))).containsExactly("GOODS_COST_MISSING");

        // 원가 이력이 없던 유형의 첫 행만 과거 시각으로 등록할 수 있다.
        costs = Map.of(costKey(BLOUSE), costs(300, 10, KRW), costKey(SKIRT), costs(100, 10, KRW));
        long completed = register();
        run(completed);

        assertTotals(currency(detail(completed), 0), "COMPLETE", 2_000, 500, 30, 60, 1_410);
        assertThat(detail(incomplete)).isEqualTo(shown);
    }

    @Test
    @DisplayName("부분반품은 재집계마다 클레임당 한 번만 반영하고 원가와 수수료는 새 리포트에서만 확정된다")
    void reconcilesPartialReturnsAndCostsOnlyInNewReports() {
        var returnedLine = new RefundItem(SKIRT + 100, 1, 0L);
        var firstReturn = new RecordedRefund(904, RefundKind.RETURN, Money.of(360, KRW), Money.of(40, KRW), RestockState.NOT_REQUESTED,
            List.of(returnedLine));
        var secondReturn = new RecordedRefund(905, RefundKind.RETURN, Money.of(350, KRW), Money.of(50, KRW), RestockState.NOT_REQUESTED,
            List.of(returnedLine));
        ledger = List.of(order(SKIRT, FROM, KRW, 400, 3, firstReturn));
        costs = Map.of(costKey(SKIRT), new Costs(null, cost(10, KRW)));
        fees = Map.of(paymentIdOf(SKIRT), fee(FeeStatus.PROVISIONAL, 24, KRW));

        long incomplete = register();
        run(incomplete);
        var incompleteDetail = detail(incomplete);
        var incompleteRow = currency(incompleteDetail, 0);
        var incompleteTotals = incompleteRow.path("totals");
        assertThat(incompleteTotals.path("status").path("code").stringValue()).isEqualTo("INCOMPLETE");
        assertThat(incompleteTotals.path("merchandiseNetSales").path("amount").longValue()).isEqualTo(800);
        assertThat(incompleteTotals.path("knownGoodsCost").path("amount").longValue()).isZero();
        assertThat(incompleteTotals.path("knownPackagingCost").path("amount").longValue()).isEqualTo(30);
        assertThat(incompleteTotals.path("knownNetPaymentFee").path("amount").longValue()).isEqualTo(24);
        assertThat(incompleteTotals.path("contributionMargin").isNull()).isTrue();
        assertThat(incompleteTotals.path("returnDeductionRevenue").path("amount").longValue()).isEqualTo(40);
        assertThat(reasons(incompleteRow)).containsExactlyInAnyOrder("GOODS_COST_MISSING", "FEE_PROVISIONAL");
        assertThat(incompleteRow.path("marginRanking")).isEmpty();
        String incompleteResult = resultJson(incomplete);
        String incompleteEvidence = evidenceBody(incomplete);

        // 주문 원천 포트 대역이 첫 반품을 재전달하고 같은 주문 라인의 별도 반품을 추가한다.
        ledger = List.of(order(SKIRT, FROM, KRW, 400, 3, firstReturn, firstReturn, secondReturn));
        costs = Map.of(costKey(SKIRT), costs(100, 10, KRW));
        long estimated = register();
        run(estimated);
        var estimatedDetail = detail(estimated);
        var estimatedRow = currency(estimatedDetail, 0);
        assertTotals(estimatedRow, "ESTIMATED", 400, 300, 30, 24, 46);
        assertThat(estimatedRow.path("totals").path("returnDeductionRevenue").path("amount").longValue()).isEqualTo(90);
        assertThat(reasons(estimatedRow)).containsExactly("FEE_PROVISIONAL");
        assertThat(estimatedRow.path("marginRanking")).isEmpty();
        String estimatedResult = resultJson(estimated);

        fees = Map.of(paymentIdOf(SKIRT), fee(FeeStatus.CONFIRMED, 18, KRW));
        long completed = register();
        run(completed);
        var completedRow = currency(detail(completed), 0);
        assertTotals(completedRow, "COMPLETE", 400, 300, 30, 18, 52);
        assertThat(completedRow.path("totals").path("returnDeductionRevenue").path("amount").longValue()).isEqualTo(90);
        assertThat(reasons(completedRow)).isEmpty();
        assertThat(completedRow.path("marginRanking")).hasSize(1);

        assertThat(evidenceBody(incomplete)).isEqualTo(incompleteEvidence);
        assertThat(resultJson(incomplete)).isEqualTo(incompleteResult);
        assertThat(resultJson(estimated)).isEqualTo(estimatedResult);
        assertThat(detail(incomplete)).isEqualTo(incompleteDetail);
        assertThat(detail(estimated)).isEqualTo(estimatedDetail);
    }

    @Test
    @DisplayName("결제와 주문이 모두 0건인 기간은 빈 증거를 고정하고 통화 행이 없는 리포트로 성공한다")
    void emptyPeriodSucceedsWithAnEmptyReport() {
        ledger = List.of();
        long id = register();
        run(id);

        assertThat(jdbc.queryForObject("select approval_count from " + EVIDENCE + " where job_id = ?", Integer.class, id)).isZero();
        JsonNode empty = detail(id);
        assertThat(empty.path("currencies").isArray()).isTrue();
        assertThat(empty.path("currencies")).isEmpty();
        assertThat(empty.path("notices")).hasSize(3);
        assertNotices(id, 1, 0);
        verify(approvals, times(2)).findApprovals(ALL);
        verify(orders).observe(ALL, List.of());
        verifyNoInteractions(costsAndFees);
    }

    @Test
    @DisplayName("승인 1,000건인 기간도 한 증거로 고정하고 원가와 수수료를 100건씩 조회해 합계가 맞는 리포트로 성공한다")
    void reportsTheWholePeriodUpToTheApprovalLimit() {
        int count = ContributionMarginOrderCohortSourcePort.MAX_APPROVALS;
        ledger = LongStream.rangeClosed(1, count).mapToObj(id -> order(id, FROM, KRW, 1_000 + id, 1)).toList();
        when(costsAndFees.findCosts(anyList())).thenAnswer(call -> call.<List<CostKey>>getArgument(0).stream()
            .collect(Collectors.toMap(Function.identity(), key -> costs(300, 10, KRW))));
        when(costsAndFees.findPaymentFees(anyList())).thenAnswer(call -> call.<List<Long>>getArgument(0).stream()
            .collect(Collectors.toMap(Function.identity(), paymentId -> fee(FeeStatus.CONFIRMED, 30, KRW))));
        long id = register();
        long started = System.nanoTime();
        run(id);
        System.out.println("#362 리포트 작업 approvals=" + count + " elapsedMs=" + Duration.ofNanos(System.nanoTime() - started).toMillis());

        // 판매액은 1,000 × 1,000원 + (1 + ... + 1,000)원이다.
        assertTotals(currency(detail(id), 0), "COMPLETE", 1_500_500, 300_000, 10_000, 30_000, 1_160_500);
        assertThat(jdbc.queryForObject("select approval_count from " + EVIDENCE + " where job_id = ?", Integer.class, id)).isEqualTo(count);
        verify(approvals, times(2)).findApprovals(ALL);
        verify(orders).observe(any(), anyList());
        verify(costsAndFees, times(10)).findCosts(anyList());
        verify(costsAndFees, times(10)).findPaymentFees(anyList());
        assertNotices(id, 1, 0);
    }

    @Test
    @DisplayName("원천을 읽는 동안 승인이 늘면 고정하지 않고 재시도해, 새로 읽은 집합 전체로 성공한다")
    void retriesWithTheNewApprovalsWhenTheyChangeDuringTheRead() {
        var late = order(3L, FROM, KRW, 700, 1);
        var grown = List.of(blouse(), skirt(), late);
        costs = Map.of(costKey(BLOUSE), costs(300, 10, KRW), costKey(SKIRT), costs(100, 10, KRW), costKey(3L), costs(200, 10, KRW));
        fees = Map.of(paymentIdOf(BLOUSE), fee(FeeStatus.CONFIRMED, 36, KRW), paymentIdOf(SKIRT), fee(FeeStatus.CONFIRMED, 24, KRW),
            paymentIdOf(3L), fee(FeeStatus.CONFIRMED, 21, KRW));
        onObserve(call -> {
            // 1차 결제 읽기 뒤에 확정된 승인이 주문 스냅숏에는 이미 반영돼 있다.
            ledger = grown;
            return observation(call.getArgument(0), call.getArgument(1), ledger);
        });
        long id = register();
        deliver(id, 0);

        awaitJob(id, job -> job.status() == JobStatus.QUEUED && job.attempt() == 1);
        assertThat(evidenceCount(id)).isZero();
        assertThat(jobs.findById(id).orElseThrow().resultJson()).isNull();
        verifyNoInteractions(costsAndFees);
        assertNotices(id, 0, 0);

        deliver(id, 1);
        awaitStatus(id, JobStatus.SUCCEEDED);
        assertThat(jdbc.queryForObject("select approval_count from " + EVIDENCE + " where job_id = ?", Integer.class, id)).isEqualTo(3);
        assertTotals(currency(detail(id), 0), "COMPLETE", 2_700, 700, 40, 81, 1_879);
        assertNotices(id, 1, 0);
    }

    @Test
    @DisplayName("시도마다 승인이 늘어 재시도 한도를 다 쓰면 부분 결과 없이 원천 미가용으로 실패한다")
    void failsWithoutAPartialResultWhenEveryAttemptSeesNewApprovals() {
        onObserve(call -> {
            var seen = observation(call.getArgument(0), call.getArgument(1), ledger);
            ledger = Stream.concat(ledger.stream(), Stream.of(order(ledger.size() + 1L, FROM, KRW, 700, 1))).toList();
            return seen;
        });
        long id = register();
        deliver(id, 0);
        awaitJob(id, job -> job.status() == JobStatus.QUEUED && job.attempt() == 1);
        deliver(id, 1);
        awaitJob(id, job -> job.status() == JobStatus.QUEUED && job.attempt() == 2);
        deliver(id, 2);
        awaitStatus(id, JobStatus.FAILED);

        assertThat(jobs.findById(id)).hasValueSatisfying(job -> {
            assertThat(job.errorCode()).isEqualTo("MARGIN_SOURCE_UNAVAILABLE");
            assertThat(job.resultJson()).isNull();
        });
        assertThat(evidenceCount(id)).isZero();
        verifyNoInteractions(costsAndFees);
        assertNotices(id, 0, 1);
    }

    @Test
    @DisplayName("원가 누락은 미완성, 잠정 수수료는 잠정으로 사유와 함께 보이고 0 이익으로 확정되지 않는다")
    void showsMissingAndProvisionalCostsInsteadOfZeroProfit() {
        long dollar = 3L;
        ledger = List.of(blouse(), order(dollar, FROM, USD, 500, 1));
        costs = Map.of(costKey(BLOUSE), new Costs(null, cost(10, KRW)), costKey(dollar), costs(480, 5, USD));
        fees = Map.of(paymentIdOf(BLOUSE), fee(FeeStatus.CONFIRMED, 36, KRW), paymentIdOf(dollar), fee(FeeStatus.PROVISIONAL, 15, USD));
        long id = register();
        run(id);

        var won = currency(detail(id), 0);
        assertThat(won.path("totals").path("status").path("code").stringValue()).isEqualTo("INCOMPLETE");
        assertThat(won.path("totals").path("contributionMargin").isNull()).isTrue();
        assertThat(reasons(won)).containsExactly("GOODS_COST_MISSING");
        // 실제로 0원인 추정치도 확정이 아니라 잠정으로 보인다.
        var usd = currency(detail(id), 1);
        assertTotals(usd, "ESTIMATED", 500, 480, 5, 15, 0);
        assertThat(reasons(usd)).containsExactly("FEE_PROVISIONAL");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"approval-not-in-orders, 0", "order-not-in-approvals, 0", "unknown-restock, 1", "discounted, 1"})
    @DisplayName("완결되지 않은 코호트와 계산할 수 없는 주문은 성공 결과나 성공 알림 없이 실패한다")
    void failsWithoutAResultWhenTheCohortCannotBeCalculated(String defect, int pinned) {
        switch (defect) {
            case "approval-not-in-orders" -> onObserve(call -> observation(call.getArgument(0), call.getArgument(1), List.of(skirt())));
            case "order-not-in-approvals" -> when(approvals.findApprovals(any())).thenReturn(references(List.of(skirt())));
            case "unknown-restock" -> ledger = List.of(blouse(),
                order(SKIRT, FROM, KRW, 400, 2, returnWithUnknownRestock(903, SKIRT, 1, Money.of(400, KRW))));
            default -> ledger = List.of(blouse(), discounted(skirt(), 100));
        }
        long id = register();
        deliver(id, 0);

        awaitStatus(id, JobStatus.FAILED);
        assertThat(jobs.findById(id)).hasValueSatisfying(job -> {
            assertThat(job.attempt()).isOne();
            assertThat(job.errorCode()).isEqualTo("MARGIN_COHORT_REJECTED");
            assertThat(job.resultJson()).isNull();
        });
        assertThat(evidenceCount(id)).isEqualTo(pinned);
        verifyNoInteractions(costsAndFees);
        assertNotices(id, 0, 1);
        assertError(get(id), 404, "CONTRIBUTION_MARGIN_004");
    }

    @Test
    @DisplayName("회수된 옛 시도는 고정하지 못하고 새 시도가 고정한다")
    void reclaimedAttemptCannotPin() {
        long id = register();
        var stale = claim(id, "old-worker", LEASE);
        var fresh = new ContributionMarginReportAttempt[1];
        onObserve(call -> {
            if (fresh[0] == null) {
                // 옛 시도가 주문을 읽는 동안 lease가 끝나 다른 워커가 이어받는다.
                expireLease(id);
                assertThat(leases.expireLease(id)).isTrue();
                fresh[0] = claim(id, "new-worker", LEASE);
            }
            return observation(call.getArgument(0), call.getArgument(1), ledger);
        });

        assertStopped(Reason.LEASE_LOST, stale);
        assertThat(evidenceCount(id)).isZero();

        assertThat(cohorts.load(fresh[0], ALL).orders()).containsExactlyElementsOf(ledger);
        assertThat(jdbc.queryForObject("select pinned_attempt from " + EVIDENCE + " where job_id = ?", Integer.class, id)).isEqualTo(2);
    }

    @Test
    @DisplayName("아직 회수되지 않았어도 lease가 끝난 시도는 lease를 되살리거나 증거를 고정하지 못한다")
    void expiredAttemptNeitherRevivesTheLeaseNorPins() {
        long id = register();
        var attempt = claim(id, "slow-worker", LEASE);
        expireLease(id);
        Instant expiredAt = jobs.findById(id).orElseThrow().leaseExpiresAt();

        assertStopped(Reason.LEASE_LOST, attempt);

        assertThat(evidenceCount(id)).isZero();
        assertThat(jobs.findById(id).orElseThrow().leaseExpiresAt()).isEqualTo(expiredAt);
    }

    @ParameterizedTest
    @EnumSource(value = Reason.class, names = {"CANCEL_REQUESTED", "LEASE_LOST"})
    @DisplayName("선검사를 지난 뒤 작업 행을 기다리는 동안 취소나 회수가 커밋되면 고정하지 않고 그 사유로 멈춘다")
    void rechecksTheJobAfterWaitingForItsRow(Reason reason) throws Exception {
        long id = register();
        var attempt = claim(id, "waiting-worker", LEASE);
        try (var threads = Executors.newSingleThreadExecutor()) {
            var waiting = transactions.execute(status -> {
                int holder = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                if (reason == Reason.CANCEL_REQUESTED) {
                    jobRuns.requestCancel(id, OWNER);
                } else {
                    var running = jobs.findById(id).orElseThrow();
                    jobs.update(running.expireLease(running.leaseExpiresAt().plusSeconds(1)));
                }
                // 아직 커밋하지 않아 선검사는 이전 행을 보고 지나가고, heartbeat의 UPDATE가 이 트랜잭션을 기다린다.
                var load = threads.submit(() -> cohorts.load(attempt, ALL));
                awaitWaiterOf(holder);
                return load;
            });

            assertThatThrownBy(() -> waiting.get(10, TimeUnit.SECONDS)).cause().isInstanceOfSatisfying(JobCancelledException.class,
                stopped -> assertThat(stopped.getReason()).isEqualTo(reason));
        }
        verify(orders).observe(any(), anyList());
        assertThat(evidenceCount(id)).isZero();
    }

    @Test
    @DisplayName("원천을 읽는 동안 취소하면 증거와 결과 없이 취소로 끝난다")
    void cancelDuringTheObservationLeavesNoEvidence() throws InterruptedException {
        var observing = new CountDownLatch(1);
        var canceled = new CountDownLatch(1);
        onObserve(call -> {
            observing.countDown();
            assertThat(canceled.await(10, TimeUnit.SECONDS)).isTrue();
            return observation(call.getArgument(0), call.getArgument(1), ledger);
        });
        long id = register();
        deliver(id, 0);
        assertThat(observing.await(10, TimeUnit.SECONDS)).isTrue();
        try {
            assertThat(mvc.post().uri("/api/v1/admin/jobs/" + id + "/cancel").header(HttpHeaders.AUTHORIZATION, bearer()).exchange()).hasStatusOk();
        } finally {
            canceled.countDown();
        }

        awaitStatus(id, JobStatus.CANCELLED);
        assertThat(evidenceCount(id)).isZero();
        assertError(get(id), 404, "CONTRIBUTION_MARGIN_004");
    }

    @Test
    @DisplayName("서로 다른 관측으로 동시에 고정해도 증거는 하나이고 양쪽이 같은 코호트를 쓴다")
    void concurrentPinsConvergeToOneEvidence() throws Exception {
        long id = register();
        var attempt = claim(id, "racing-worker", LEASE);
        var barrier = new CyclicBarrier(2);
        var reads = new AtomicInteger();
        onObserve(call -> {
            var seen = reads.getAndIncrement() == 0 ? List.of(blouse(), skirt())
                : List.of(order(BLOUSE, FROM, KRW, 1_200, 1, cancellation(904, BLOUSE, 1, Money.of(1_200, KRW))), skirt());
            barrier.await(10, TimeUnit.SECONDS);
            return observation(call.getArgument(0), call.getArgument(1), seen);
        });

        try (var threads = Executors.newFixedThreadPool(2)) {
            var left = threads.submit(() -> cohorts.load(attempt, ALL));
            var right = threads.submit(() -> cohorts.load(attempt, ALL));
            assertThat(left.get(20, TimeUnit.SECONDS)).isEqualTo(right.get(20, TimeUnit.SECONDS));
        }
        assertThat(reads).hasValue(2);
        assertThat(evidenceCount(id)).isOne();
    }

    @Test
    @DisplayName("접수를 끄면 작업과 신호를 만들지 않고 503으로 답하지만 이미 접수한 작업은 끝까지 실행한다")
    void closingTheGateOnlyStopsNewRequests() {
        long accepted = register();
        doReturn(false).when(gate).enabled();
        int jobsBefore = count("operations.job");
        int signalsBefore = count("operations.outbox");

        assertError(post(), 503, "CONTRIBUTION_MARGIN_501");
        assertError(post(MemberRole.MANAGER, FROM.toString()), 403, "SECURITY_005");
        assertError(post(MemberRole.OWNER, TO.toString()), 400, "CONTRIBUTION_MARGIN_001");

        assertThat(count("operations.job")).isEqualTo(jobsBefore);
        assertThat(count("operations.outbox")).isEqualTo(signalsBefore);
        verifyNoInteractions(approvals, orders, costsAndFees);

        run(accepted);
        assertTotals(currency(detail(accepted), 0), "COMPLETE", 2_000, 500, 30, 60, 1_410);
        assertNotices(accepted, 1, 0);
    }

    private void onObserve(Answer<Observation> answer) {
        doAnswer(answer).when(orders).observe(any(), anyList());
    }

    private static ContributionMarginOrderFacts blouse() {
        return order(BLOUSE, FROM, KRW, 1_200, 1);
    }

    private static ContributionMarginOrderFacts skirt() {
        return order(SKIRT, FROM, KRW, 400, 2);
    }

    private static CostKey costKey(long orderId) {
        return new CostKey(skuIdOf(orderId), FROM);
    }

    private static Costs costs(long goods, long packaging, CurrencyCode currency) {
        return new Costs(cost(goods, currency), cost(packaging, currency));
    }

    private static Cost cost(long amount, CurrencyCode currency) {
        return new Cost(Money.of(amount, currency), FROM, FROM);
    }

    private static PaymentFee fee(FeeStatus status, long amount, CurrencyCode currency) {
        return new PaymentFee(FeeAvailability.PROVIDED, new Fee(status, amount, currency));
    }

    private long register() {
        var response = post();
        assertThat(response).hasStatus(202);
        return Long.parseLong(json.readTree(response.getResponse().getContentAsByteArray()).path("dataBody").path("jobId").stringValue());
    }

    private void run(long jobId) {
        deliver(jobId, 0);
        awaitStatus(jobId, JobStatus.SUCCEEDED);
    }

    private void deliver(long jobId, int attempt) {
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            assertThat(worker.dispatch(jobId, attempt, TYPE)).isEqualTo(JobDispatchResult.STARTED));
    }

    private void awaitStatus(long jobId, JobStatus status) {
        awaitJob(jobId, job -> job.status() == status);
    }

    private void awaitJob(long jobId, Predicate<Job> expected) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jobs.findById(jobId)).hasValueSatisfying(job ->
            assertThat(expected.test(job)).as("status=%s, attempt=%d, errorCode=%s", job.status(), job.attempt(), job.errorCode()).isTrue()));
    }

    /** 워커 대신 실행을 가져간다. 정기 heartbeat가 없어 lease 시각을 시험이 정한다. */
    private ContributionMarginReportAttempt claim(long jobId, String workerId, Duration lease) {
        return transactions.execute(status -> {
            var claimed = jobs.update(jobs.findById(jobId).orElseThrow().claim(workerId, Instant.now(), lease));
            return new ContributionMarginReportAttempt(jobId, workerId, claimed.attempt(), claimed.payloadJson(), () -> { });
        });
    }

    private void expireLease(long jobId) {
        assertThat(jdbc.update("update operations.job set lease_expires_at = ? where id = ?", Timestamp.from(Instant.now().minusSeconds(1)), jobId)).isOne();
    }

    /** Awaitility의 별도 스레드가 새 연결로 읽는다. pg_stat_activity는 한 트랜잭션 안에서 처음 읽은 값이 유지된다. */
    private void awaitWaiterOf(int holder) {
        await().pollInterval(Duration.ofMillis(20)).atMost(Duration.ofSeconds(4)).untilAsserted(() -> assertThat(jdbc.queryForObject("""
            select count(*) from pg_stat_activity
            where datname = current_database() and wait_event_type = 'Lock' and ? = any(pg_blocking_pids(pid))
            """, Integer.class, holder)).isOne());
    }

    private void assertStopped(Reason reason, ContributionMarginReportAttempt attempt) {
        assertThatThrownBy(() -> cohorts.load(attempt, ALL)).isInstanceOfSatisfying(JobCancelledException.class,
            stopped -> assertThat(stopped.getReason()).isEqualTo(reason));
    }

    private JsonNode detail(long reportId) {
        var response = get(reportId);
        assertThat(response).hasStatusOk();
        return json.readTree(response.getResponse().getContentAsByteArray()).path("dataBody");
    }

    private static JsonNode currency(JsonNode detail, int index) {
        return detail.path("currencies").path(index);
    }

    private static void assertTotals(JsonNode currency, String status, long sales, long goods, long packaging, long fee, long margin) {
        var totals = currency.path("totals");
        assertThat(totals.path("status").path("code").stringValue()).isEqualTo(status);
        assertThat(List.of("merchandiseNetSales", "knownGoodsCost", "knownPackagingCost", "knownNetPaymentFee", "contributionMargin").stream()
            .map(name -> totals.path(name).path("amount").longValue())).containsExactly(sales, goods, packaging, fee, margin);
    }

    private static List<String> reasons(JsonNode currency) {
        return currency.path("totals").path("reasons").valueStream().map(reason -> reason.path("code").stringValue()).toList();
    }

    private MvcTestResult get(long reportId) {
        return mvc.get().uri(PATH + "/" + reportId).header(HttpHeaders.AUTHORIZATION, bearer()).exchange();
    }

    private MvcTestResult post() {
        return post(MemberRole.OWNER, FROM.toString());
    }

    private MvcTestResult post(MemberRole role, String from) {
        return mvc.post().uri(PATH).param("from", from).param("to", TO.toString()).header("Idempotency-Key", UUID.randomUUID().toString())
            .header(HttpHeaders.AUTHORIZATION, bearer(role)).exchange();
    }

    private static String bearer() {
        return bearer(MemberRole.OWNER);
    }

    private static String bearer(MemberRole role) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(OWNER, role).tokenValue();
    }

    private static void assertError(MvcTestResult response, int status, String error) {
        assertThat(response).hasStatus(status).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(error);
    }

    private void assertNotices(long jobId, int succeeded, int failed) {
        for (var expected : Map.of("JOB_SUCCEEDED", succeeded, "JOB_FAILED", failed).entrySet()) {
            assertThat(jdbc.queryForObject("select count(*) from operations.notification where recipient_member_id = ? and kind = ? and link_path = ?",
                Integer.class, OWNER, expected.getKey(), "/admin/jobs/" + jobId)).as(expected.getKey()).isEqualTo(expected.getValue());
        }
    }

    private String resultJson(long jobId) {
        return jobs.findSucceededResultJson(jobId, TYPE).orElseThrow();
    }

    private String evidenceBody(long jobId) {
        return jdbc.queryForObject("select body_json from " + EVIDENCE + " where job_id = ?", String.class, jobId);
    }

    private int evidenceCount(long jobId) {
        return jdbc.queryForObject("select count(*) from " + EVIDENCE + " where job_id = ?", Integer.class, jobId);
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }
}
