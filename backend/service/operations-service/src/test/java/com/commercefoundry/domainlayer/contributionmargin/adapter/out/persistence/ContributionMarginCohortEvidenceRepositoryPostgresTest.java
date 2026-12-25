package com.commercefoundry.domainlayer.contributionmargin.adapter.out.persistence;

import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortEvidence.MAX_BODY_BYTES;
import static com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.MAX_APPROVALS;
import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortComparison;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortEvidence;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.Line;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.SaleLine;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Decision;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Observation;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.RecordedResult;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Status;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort.Reference;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginCohortEvidenceProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginCohortEvidenceProcessor.DuplicateEvidence;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.util.ConstraintViolations;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=operations",
    "spring.cloud.discovery.enabled=false",
    "eureka.client.enabled=false"
})
@Import({QuerydslConfigurer.class, OperationsServiceFeaturesConfig.class, ContributionMarginCohortEvidenceRepositoryAdapter.class,
    ContributionMarginCohortEvidenceProcessor.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ContributionMarginCohortEvidenceRepositoryPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    private static final String TABLE = "operations.contribution_margin_cohort_evidence";
    private static final long JOB_ID = 700L;
    private static final Instant AT = Instant.parse("2026-12-01T12:00:00.123456Z");
    private static final Query QUERY = new Query(Instant.parse("2026-12-01T00:00:00.000001Z"), Instant.parse("2026-12-02T00:00:00.999999Z"), KRW);

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {

        @Bean
        SnowflakeIdGenerator snowflakeIdGenerator() {
            return new SnowflakeIdGenerator(0, 0);
        }
    }

    @Autowired private ContributionMarginCohortEvidenceProcessor processor;
    @Autowired private ContributionMarginCohortEvidenceRepositoryAdapter repository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void removeFixtures() {
        jdbc.update("delete from " + TABLE);
    }

    @Test
    @DisplayName("커밋한 증거를 마이크로초 시각과 본문까지 그대로 되읽는다")
    void readsBackTheCommittedEvidence() {
        var evidence = evidence(JOB_ID, QUERY, 1);
        insert(evidence);

        var found = processor.find(JOB_ID).orElseThrow();

        assertThat(found).isEqualTo(evidence);
        assertThat(found.from()).isEqualTo(QUERY.from());
        assertThat(found.orderReadStartedAt()).isEqualTo(Instant.parse("2026-12-02T00:00:01.234567Z"));
        assertThat(found.toCohort(JOB_ID, QUERY).orders()).containsExactly(order(1, 1));
        assertThat(jdbc.queryForObject("select created_at is not null and updated_at = created_at from " + TABLE, Boolean.class)).isTrue();
        assertThat(processor.find(JOB_ID + 1)).isEmpty();
    }

    @Test
    @DisplayName("전체 통화의 빈 코호트도 통화 null과 0건으로 구분해 되읽는다")
    void readsBackAnEmptyCohortForEveryCurrency() {
        var all = new Query(QUERY.from(), QUERY.to(), null);
        var evidence = evidence(JOB_ID, all, 0);
        insert(evidence);

        var found = processor.find(JOB_ID).orElseThrow();

        assertThat(found).isEqualTo(evidence);
        assertThat(found.toCohort(JOB_ID, all).orders()).isEmpty();
    }

    @Test
    @DisplayName("동시에 고정하면 한쪽만 커밋되고 진 쪽은 새 트랜잭션에서 승자의 증거를 읽는다")
    void onlyOneOfTwoConcurrentPinsCommits() throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = executor.submit(() -> pinAfterBothSawNothing(barrier, evidence(JOB_ID, QUERY, 1)));
            var right = executor.submit(() -> pinAfterBothSawNothing(barrier, evidence(JOB_ID, QUERY, 2)));

            var results = List.of(left.get(15, TimeUnit.SECONDS), right.get(15, TimeUnit.SECONDS));

            assertThat(results).containsExactlyInAnyOrder(true, false);
            assertThat(processor.find(JOB_ID).orElseThrow()).isEqualTo(evidence(JOB_ID, QUERY, results.getFirst() ? 1 : 2));
        }
        assertThat(rowCount()).isOne();
    }

    private boolean pinAfterBothSawNothing(CyclicBarrier barrier, ContributionMarginCohortEvidence evidence) {
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                assertThat(processor.find(JOB_ID)).isEmpty();
                await(barrier);
                processor.insert(evidence);
            });
            return true;
        } catch (DuplicateEvidence lost) {
            return false;
        }
    }

    @Test
    @DisplayName("롤백한 고정은 표식도 본문도 남기지 않아 다시 고정할 수 있다")
    void rolledBackPinLeavesNothing() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            processor.insert(evidence(JOB_ID, QUERY, 1));
            status.setRollbackOnly();
        });
        assertThat(processor.find(JOB_ID)).isEmpty();
        assertThat(rowCount()).isZero();

        var next = evidence(JOB_ID, QUERY, 2);
        insert(next);
        assertThat(processor.find(JOB_ID)).contains(next);
    }

    @Test
    @DisplayName("호출자가 연 트랜잭션이 없으면 고정하지 않는다")
    void refusesToPinWithoutACallerTransaction() {
        assertThatThrownBy(() -> processor.insert(evidence(JOB_ID, QUERY, 1))).isInstanceOf(IllegalTransactionStateException.class);
        assertThat(rowCount()).isZero();
    }

    @Test
    @DisplayName("본문이 소실된 행은 미고정이 아니라 읽을 수 없는 고정으로 남는다")
    void keepsTheMarkerWhenTheBodyIsLost() {
        insert(evidence(JOB_ID, QUERY, 1));
        jdbc.update("update " + TABLE + " set body_json = null");

        var marker = processor.find(JOB_ID).orElseThrow();

        assertThat(marker.bodyJson()).isNull();
        assertThatThrownBy(() -> marker.toCohort(JOB_ID, QUERY)).isInstanceOfSatisfying(ContributionMarginSourceFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(Kind.REJECTED));
        assertThatThrownBy(() -> insert(evidence(JOB_ID, QUERY, 1))).isInstanceOf(DuplicateEvidence.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("outOfRangeMarkers")
    @DisplayName("범위를 벗어난 표식은 DB 제약이 막는다")
    void rejectsOutOfRangeMarkers(String constraint, String change) {
        insert(evidence(JOB_ID, QUERY, 1));

        assertThatThrownBy(() -> jdbc.update("update " + TABLE + " set " + change)).isInstanceOfSatisfying(DataIntegrityViolationException.class,
            violation -> assertThat(ConstraintViolations.constraintNameOf(violation)).isEqualTo("ck_contribution_margin_cohort_evidence_" + constraint));
    }

    private static Stream<Arguments> outOfRangeMarkers() {
        return Stream.of(
            Arguments.of("period", "period_to = period_from"),
            Arguments.of("approval_count", "approval_count = -1"),
            Arguments.of("approval_count", "approval_count = " + (MAX_APPROVALS + 1)),
            Arguments.of("pinned_attempt", "pinned_attempt = 0"),
            Arguments.of("body_bytes", "body_bytes = 0"),
            Arguments.of("body_bytes", "body_bytes = " + (MAX_BODY_BYTES + 1)),
            Arguments.of("body_sha256", "body_sha256 = 'abc'")
        );
    }

    @Test
    @DisplayName("승인 상한과 1MiB에 가까운 본문도 잘리지 않고 그대로 되읽는다")
    void readsBackTheLargestEvidence() {
        var orders = LongStream.rangeClosed(1, MAX_APPROVALS).mapToObj(id -> order(id, 65)).toList();
        var evidence = capture(JOB_ID, 1, QUERY, orders);
        assertThat(evidence.approvalCount()).isEqualTo(MAX_APPROVALS);
        assertThat(evidence.bodyBytes()).isBetween(MAX_BODY_BYTES * 9 / 10, MAX_BODY_BYTES);
        insert(evidence);

        var found = processor.find(JOB_ID).orElseThrow();

        assertThat(found.equals(evidence)).isTrue();
        assertThat(found.toCohort(JOB_ID, QUERY).orders().equals(orders)).isTrue();
        // DB 상한이 코드 상한보다 작으면 여기서, 크면 범위를 벗어난 표식 시험에서 드러난다.
        assertThat(jdbc.update("update " + TABLE + " set body_bytes = ?", MAX_BODY_BYTES)).isOne();
    }

    @Test
    @DisplayName("작업 유일 키가 아닌 제약 위반은 경합이나 일시 장애로 바꾸지 않는다")
    void keepsOtherIntegrityViolations() {
        var invalidAttempt = capture(JOB_ID, 0, QUERY, 1);
        assertThatThrownBy(() -> insert(invalidAttempt)).isInstanceOf(DataIntegrityViolationException.class);

        var transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> repository.insert(1L, evidence(JOB_ID, QUERY, 1)));
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> repository.insert(1L, evidence(JOB_ID + 1, QUERY, 1))))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(rowCount()).isOne();
    }

    @Test
    @DisplayName("저장소를 읽거나 쓸 수 없으면 미고정으로 보지 않고 재시도할 수 있는 장애로 알린다")
    void reportsStorageFailureAsUnavailable() {
        jdbc.execute("alter table " + TABLE + " rename to contribution_margin_cohort_evidence_offline");
        try {
            assertUnavailable(() -> processor.find(JOB_ID));
            assertUnavailable(() -> insert(evidence(JOB_ID, QUERY, 1)));
        } finally {
            jdbc.execute("alter table operations.contribution_margin_cohort_evidence_offline rename to contribution_margin_cohort_evidence");
        }
    }

    private static void assertUnavailable(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ContributionMarginSourceFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(Kind.UNAVAILABLE));
    }

    private void insert(ContributionMarginCohortEvidence evidence) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> processor.insert(evidence));
    }

    private int rowCount() {
        return jdbc.queryForObject("select count(*) from " + TABLE, Integer.class);
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static ContributionMarginCohortEvidence evidence(long jobId, Query query, int orderCount) {
        return capture(jobId, 1, query, orderCount);
    }

    private static ContributionMarginCohortEvidence capture(long jobId, int attempt, Query query, int orderCount) {
        return capture(jobId, attempt, query, LongStream.rangeClosed(1, orderCount).mapToObj(id -> order(id, 1)).toList());
    }

    private static ContributionMarginCohortEvidence capture(long jobId, int attempt, Query query, List<ContributionMarginOrderFacts> orders) {
        var references = orders.stream().map(order -> new Reference(order.orderId(), order.paymentId(), order.approvedAt(), order.currency())).toList();
        var decisions = references.stream()
            .map(reference -> new Decision(reference, Status.APPLIED, 5000 + reference.orderId(), RecordedResult.PAID, false, null)).toList();
        var observation = new Observation(query, Instant.parse("2026-12-02T00:00:01.234567891Z"), orders, decisions);
        return ContributionMarginCohortEvidence.capture(jobId, attempt, query, new ContributionMarginCohortComparison(observation, Set.of()));
    }

    private static ContributionMarginOrderFacts order(long id, int lineCount) {
        var price = Money.of(100, KRW);
        var items = Money.of(100L * lineCount, KRW);
        var lines = LongStream.rangeClosed(1, lineCount).mapToObj(line -> new Line(new SaleLine(id * 1000 + line, 21, 11L, price, 1), price)).toList();
        return new ContributionMarginOrderFacts(id, 1000 + id, AT, KRW, items, Money.zero(KRW), items, lines, List.of());
    }
}
