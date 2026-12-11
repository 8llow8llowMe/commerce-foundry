package com.commercefoundry.domainlayer.campaign;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.MarketingDeliveryRepositoryAdapter;
import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.repository.custom.MarketingDeliveryHistoryCustomRepositoryImpl;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery.Cursor;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage.Item;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryWithExecution;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryWithExecution.ExecutionStatus;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingDeliveryHistoryUseCase;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryRepositoryPort;
import com.commercefoundry.domainlayer.campaign.application.service.facade.MarketingDeliveryHistoryFacade;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryHistoryProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryJobProcessor;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingChannelResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.JobRepositoryAdapter;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.JobSystemObservationRepositoryAdapter;
import com.commercefoundry.domainlayer.job.application.mapper.JobMapperImpl;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobSystemObservationReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.RetryPolicy;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.lang.reflect.RecordComponent;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=operations"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({
    QuerydslConfigurer.class, OperationsServiceFeaturesConfig.class, MarketingDeliveryHistoryCustomRepositoryImpl.class,
    MarketingDeliveryHistoryFacade.class, MarketingDeliveryHistoryProcessor.class, MarketingDeliveryRepositoryAdapter.class,
    JobSystemObservationReadProcessor.class, JobSystemObservationRepositoryAdapter.class, JobRepositoryAdapter.class, JobMapperImpl.class
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@EnabledWithDockerOrOnCi
class MarketingDeliveryHistoryPostgresTest {

    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO = FROM.plus(31, ChronoUnit.DAYS);
    private static final Instant TIE = FROM.plusSeconds(1);
    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final RetryPolicy RETRY_POLICY = new RetryPolicy(Duration.ofSeconds(1), 2, Duration.ofMinutes(1), 0);
    private static final long FIXTURE_MEMBER_ID = 230;
    private static final long OTHER_FIXTURE_MEMBER_ID = 231;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private MarketingDeliveryHistoryUseCase history;
    @Autowired private MarketingDeliveryRepositoryPort deliveries;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    @MockitoSpyBean private MarketingDeliveryHistoryProcessor historyProcessor;

    @AfterEach
    void removeFixtures() {
        jdbc.update("delete from operations.job where id between ? and ?", 1001L, 1011L);
        jdbc.update("delete from operations.marketing_delivery where member_id in (?, ?)", FIXTURE_MEMBER_ID, OTHER_FIXTURE_MEMBER_ID);
    }

    @Test
    void creationRangeStatusAndCursorOnlyReadReservationFacts() {
        insert(99, FROM.minus(1, ChronoUnit.MICROS), MarketingDeliveryStatus.TEST_ACCEPTED);
        insert(100, TO, MarketingDeliveryStatus.TEST_ACCEPTED);
        insert(1, FROM, MarketingDeliveryStatus.SCHEDULED);
        insert(2, TIE, MarketingDeliveryStatus.STUB_ACCEPTED);
        insert(3, TIE, MarketingDeliveryStatus.TEST_ACCEPTED);
        insert(4, TIE, MarketingDeliveryStatus.CHANNEL_REJECTED);
        insert(5, TIE, MarketingDeliveryStatus.OUTCOME_UNKNOWN);
        insert(6, TO.minus(1, ChronoUnit.MICROS), MarketingDeliveryStatus.SKIPPED_NO_CONSENT);

        assertThat(Item.class.getRecordComponents()).extracting(RecordComponent::getName)
            .containsExactly("deliveryId", "scenario", "createdAt", "scheduledAt", "status", "finishedAt");
        var first = read(null, null, 2);
        assertThat(first.items()).extracting(Item::deliveryId).containsExactly(6L, 5L);
        assertThat(first.next()).isEqualTo(new Cursor(TIE, 5L));
        assertThat(first.items().getLast()).isEqualTo(new Item(
            5L, MarketingScenario.RESTOCK, TIE, TIE.plusSeconds(30), MarketingDeliveryStatus.OUTCOME_UNKNOWN, TIE.plusSeconds(31)));

        var second = read(null, first.next(), 2);
        assertThat(second.items()).extracting(Item::deliveryId).containsExactly(4L, 3L);
        assertThat(second.next()).isEqualTo(new Cursor(TIE, 3L));

        var last = read(null, second.next(), 2);
        assertThat(last.items()).extracting(Item::deliveryId).containsExactly(2L, 1L);
        assertThat(last.items().getLast().finishedAt()).isNull();
        assertThat(last.next()).isNull();

        assertThat(read(null, null, 100).items()).extracting(Item::status).containsExactly(
            MarketingDeliveryStatus.SKIPPED_NO_CONSENT, MarketingDeliveryStatus.OUTCOME_UNKNOWN, MarketingDeliveryStatus.CHANNEL_REJECTED,
            MarketingDeliveryStatus.TEST_ACCEPTED, MarketingDeliveryStatus.STUB_ACCEPTED, MarketingDeliveryStatus.SCHEDULED);
        assertThat(read(MarketingDeliveryStatus.TEST_ACCEPTED, null, 1).items()).extracting(Item::deliveryId).containsExactly(3L);
        var empty = read(MarketingDeliveryStatus.TEST_ACCEPTED, new Cursor(TIE, 3L), 1);
        assertThat(empty.items()).isEmpty();
        assertThat(empty.next()).isNull();
    }

    @Test
    void filtersChannelReceiptsIndependentlyOfTheJobFailureForTheSameMember() {
        long acceptedId = 41L;
        long rejectedId = 42L;
        long unknownId = 43L;
        insert(acceptedId, TIE, MarketingDeliveryStatus.TEST_ACCEPTED);
        insert(rejectedId, TIE, MarketingDeliveryStatus.CHANNEL_REJECTED);
        insert(unknownId, TIE, MarketingDeliveryStatus.OUTCOME_UNKNOWN);

        var accepted = insertJob(1001L, acceptedId, MarketingDeliveryJobProcessor.TYPE, null);
        var rejected = insertJob(1002L, rejectedId, MarketingDeliveryJobProcessor.TYPE, null);
        var unknown = insertJob(1003L, unknownId, MarketingDeliveryJobProcessor.TYPE, null);
        jobs.update(accepted.claim("synthetic-worker", accepted.scheduledAt(), LEASE).succeed("{}", accepted.scheduledAt().plusSeconds(1)));
        jobs.update(rejected.claim("synthetic-worker", rejected.scheduledAt(), LEASE)
            .fail("MARKETING_CHANNEL_REJECTED", null, false, rejected.scheduledAt().plusSeconds(1), RETRY_POLICY));
        jobs.update(unknown.claim("synthetic-worker", unknown.scheduledAt(), LEASE)
            .fail("MARKETING_CHANNEL_OUTCOME_UNKNOWN", null, false, unknown.scheduledAt().plusSeconds(1), RETRY_POLICY));

        var mixed = readWithExecution(null, null, 2);
        assertThat(mixed.page().items()).extracting(Item::deliveryId).containsExactly(unknownId, rejectedId);
        assertThat(mixed.page().next()).isEqualTo(new Cursor(TIE, rejectedId));
        assertThat(mixed.executionByDeliveryId())
            .containsExactlyInAnyOrderEntriesOf(Map.of(unknownId, ExecutionStatus.FAILED, rejectedId, ExecutionStatus.FAILED));
        var next = readWithExecution(null, mixed.page().next(), 2);
        assertThat(next.page().items()).extracting(Item::deliveryId).containsExactly(acceptedId);
        assertThat(next.page().next()).isNull();
        assertThat(next.executionByDeliveryId()).containsExactlyEntriesOf(Map.of(acceptedId, ExecutionStatus.SUCCEEDED));

        assertResultFilter(MarketingDeliveryStatus.TEST_ACCEPTED, acceptedId, ExecutionStatus.SUCCEEDED);
        assertResultFilter(MarketingDeliveryStatus.CHANNEL_REJECTED, rejectedId, ExecutionStatus.FAILED);
        assertResultFilter(MarketingDeliveryStatus.OUTCOME_UNKNOWN, unknownId, ExecutionStatus.FAILED);
    }

    private void assertResultFilter(MarketingDeliveryStatus status, long deliveryId, ExecutionStatus execution) {
        var result = readWithExecution(status, null, 2);
        assertThat(result.page().items()).containsExactly(new Item(
            deliveryId, MarketingScenario.RESTOCK, TIE, TIE.plusSeconds(30), status, TIE.plusSeconds(31)));
        assertThat(result.page().next()).isNull();
        assertThat(result.executionByDeliveryId()).containsExactlyEntriesOf(Map.of(deliveryId, execution));
    }

    @Test
    void maximumPageReadsAcrossScenariosAndTargetsWithoutCampaignScope() {
        var status = MarketingDeliveryStatus.SCHEDULED;
        insert(21, TIE, status, FIXTURE_MEMBER_ID, MarketingScenario.RESTOCK, "synthetic:shared-target");
        insert(22, TIE, status, OTHER_FIXTURE_MEMBER_ID, MarketingScenario.RESTOCK, "synthetic:other-target");
        insert(23, TIE, status, FIXTURE_MEMBER_ID, MarketingScenario.ABANDONED_CART, "synthetic:shared-target");
        for (long id = 24; id <= 121; id++) {
            insert(id, TIE, status);
        }

        var first = read(status, null, 100);
        assertThat(first.items()).hasSize(100).endsWith(
            new Item(23L, MarketingScenario.ABANDONED_CART, TIE, TIE.plusSeconds(30), status, null),
            new Item(22L, MarketingScenario.RESTOCK, TIE, TIE.plusSeconds(30), status, null));
        assertThat(first.next()).isEqualTo(new Cursor(TIE, 22L));

        var last = read(status, first.next(), 100);
        assertThat(last.items()).containsExactly(new Item(21L, MarketingScenario.RESTOCK, TIE, TIE.plusSeconds(30), status, null));
        assertThat(last.next()).isNull();
    }

    @Test
    void invalidRangePageAndCursorAreRejected() {
        assertThatThrownBy(() -> new MarketingDeliveryHistoryQuery(TO, FROM, null, null, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MarketingDeliveryHistoryQuery(FROM, FROM, null, null, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MarketingDeliveryHistoryQuery(FROM, TO.plusSeconds(1), null, null, 1))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MarketingDeliveryHistoryQuery(FROM.plusNanos(1), TO, null, null, 1))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MarketingDeliveryHistoryQuery(FROM, TO.minusNanos(1), null, null, 1))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Cursor(TIE.plusNanos(1), 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> read(null, null, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> read(null, null, 101)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Cursor(TIE, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> read(null, new Cursor(TO, 1), 1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void concurrentResultWriteStaysInvisibleUntilCommitAndKeepsCursorPosition() throws Exception {
        insert(11, TIE, MarketingDeliveryStatus.OUTCOME_UNKNOWN);
        insert(12, TIE, MarketingDeliveryStatus.SCHEDULED);
        var cursor = read(null, null, 1).next();
        var before = read(null, cursor, 1);
        var flushed = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        Instant acceptedAt = TIE.plusSeconds(35);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var writer = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                var delivery = deliveries.findById(11L).orElseThrow();
                deliveries.update(delivery.recordChannelResult(MarketingChannelResult.TEST_ACCEPTED, acceptedAt));
                assertThat(read(null, cursor, 1)).isEqualTo(before);
                flushed.countDown();
                await(commit);
            }));
            try {
                await(flushed);
                assertThat(executor.submit(() -> read(null, cursor, 1)).get(10, SECONDS)).isEqualTo(before);
                assertThat(read(MarketingDeliveryStatus.TEST_ACCEPTED, null, 1).items()).isEmpty();
            } finally {
                commit.countDown();
            }
            writer.get(10, SECONDS);
            assertThat(before.items()).extracting(Item::status).containsExactly(MarketingDeliveryStatus.OUTCOME_UNKNOWN);
            assertThat(read(null, null, 1).next()).isEqualTo(cursor);
            assertThat(read(null, cursor, 1).items()).singleElement().satisfies(item -> {
                assertThat(item.deliveryId()).isEqualTo(11L);
                assertThat(item.status()).isEqualTo(MarketingDeliveryStatus.TEST_ACCEPTED);
                assertThat(item.finishedAt()).isEqualTo(acceptedAt);
            });
            assertThat(read(MarketingDeliveryStatus.OUTCOME_UNKNOWN, null, 1).items()).isEmpty();
        }
    }

    @Test
    void retryAndExhaustionAreObservedWhileTheReservationStaysScheduled() {
        assertThat(jdbc.queryForObject("select current_setting('server_version_num')::int / 10000", Integer.class)).isEqualTo(17);
        long deliveryId = 31L;
        insert(deliveryId, TIE, MarketingDeliveryStatus.SCHEDULED);
        var page = read(MarketingDeliveryStatus.SCHEDULED, null, 1);
        var job = insertJob(1001L, deliveryId, MarketingDeliveryJobProcessor.TYPE, null);
        assertExecution(page, deliveryId, ExecutionStatus.QUEUED);

        for (var next : List.of(ExecutionStatus.RETRY_WAITING, ExecutionStatus.RETRY_WAITING, ExecutionStatus.FAILED)) {
            job = jobs.update(job.claim("synthetic-worker", job.scheduledAt(), LEASE));
            assertExecution(page, deliveryId, ExecutionStatus.RUNNING);
            job = jobs.update(job.fail("SYNTHETIC_RETRY", null, true, job.startedAt().plusSeconds(1), RETRY_POLICY));
            assertExecution(page, deliveryId, next);
        }
    }

    @Test
    void onlyUniqueSystemJobsForReturnedReservationsAreObserved() {
        for (long id = 32; id <= 38; id++) {
            insert(id, TIE, id == 36 ? MarketingDeliveryStatus.OUTCOME_UNKNOWN : MarketingDeliveryStatus.SCHEDULED);
        }
        insertJob(1002L, 33L, "OTHER_SYSTEM_JOB", null);
        insertJob(1003L, 34L, MarketingDeliveryJobProcessor.TYPE, FIXTURE_MEMBER_ID);
        var duplicate = insertJob(1004L, 35L, MarketingDeliveryJobProcessor.TYPE, null);
        jobs.update(duplicate.cancel(duplicate.scheduledAt()));
        insertJob(1005L, 35L, MarketingDeliveryJobProcessor.TYPE, null);

        var unknown = insertJob(1006L, 36L, MarketingDeliveryJobProcessor.TYPE, null);
        unknown = jobs.update(unknown.claim("synthetic-worker", unknown.scheduledAt(), LEASE));
        unknown = jobs.update(unknown.fail("SYNTHETIC_RETRY", null, true, unknown.startedAt().plusSeconds(1), RETRY_POLICY));
        var unknownPage = read(MarketingDeliveryStatus.OUTCOME_UNKNOWN, null, 1);
        var waiting = readWithExecution(MarketingDeliveryStatus.OUTCOME_UNKNOWN, null, 1);
        assertThat(waiting).isEqualTo(new MarketingDeliveryHistoryWithExecution(unknownPage, Map.of(36L, ExecutionStatus.RETRY_WAITING)));
        unknown = jobs.update(unknown.claim("synthetic-worker", unknown.scheduledAt(), LEASE));
        jobs.update(unknown.fail("SYNTHETIC_TERMINAL_FAILURE", null, false, unknown.startedAt().plusSeconds(1), RETRY_POLICY));

        var userJob = insertJob(1007L, 37L, MarketingDeliveryJobProcessor.TYPE, FIXTURE_MEMBER_ID);
        jobs.update(userJob.cancel(userJob.scheduledAt()));
        var successful = insertJob(1008L, 37L, MarketingDeliveryJobProcessor.TYPE, null);
        successful = jobs.update(successful.claim("synthetic-worker", successful.scheduledAt(), LEASE));
        jobs.update(successful.succeed("{}", successful.startedAt().plusSeconds(1)));
        insertJob(1010L, 37L, "OTHER_SYSTEM_JOB", null);
        var cancelled = insertJob(1009L, 38L, MarketingDeliveryJobProcessor.TYPE, null);
        jobs.update(cancelled.cancel(cancelled.scheduledAt()));

        var first = readWithExecution(null, null, 1);
        assertThat(first.page()).isEqualTo(read(null, null, 1));
        assertThat(first.executionByDeliveryId()).containsExactlyEntriesOf(Map.of(38L, ExecutionStatus.CANCELLED));
        var next = readWithExecution(null, first.page().next(), 100);
        assertThat(next.page()).isEqualTo(read(null, first.page().next(), 100));
        assertThat(next.page().items()).extracting(Item::deliveryId).containsExactly(37L, 36L, 35L, 34L, 33L, 32L);
        assertThat(next.executionByDeliveryId()).containsExactlyInAnyOrderEntriesOf(Map.of(37L, ExecutionStatus.SUCCEEDED, 36L, ExecutionStatus.FAILED));
        assertThat(readWithExecution(MarketingDeliveryStatus.OUTCOME_UNKNOWN, null, 1))
            .isEqualTo(new MarketingDeliveryHistoryWithExecution(unknownPage, Map.of(36L, ExecutionStatus.FAILED)));
        assertThat(readWithExecution(MarketingDeliveryStatus.SCHEDULED, first.page().next(), 100).executionByDeliveryId())
            .containsExactlyEntriesOf(Map.of(37L, ExecutionStatus.SUCCEEDED));
        assertThat(readWithExecution(MarketingDeliveryStatus.TEST_ACCEPTED, null, 1))
            .isEqualTo(new MarketingDeliveryHistoryWithExecution(read(MarketingDeliveryStatus.TEST_ACCEPTED, null, 1), Map.of()));
        assertThatThrownBy(() -> first.executionByDeliveryId().put(38L, ExecutionStatus.FAILED)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void executionAndReservationShareTheSnapshotWhenBothChangeBetweenSelects() {
        long deliveryId = 39L;
        insert(deliveryId, TIE, MarketingDeliveryStatus.OUTCOME_UNKNOWN);
        var queued = insertJob(1011L, deliveryId, MarketingDeliveryJobProcessor.TYPE, null);
        var running = jobs.update(queued.claim("synthetic-worker", queued.scheduledAt(), LEASE));
        Instant acceptedAt = TIE.plusSeconds(35);
        var query = new MarketingDeliveryHistoryQuery(FROM, TO, null, null, 1);
        var writer = new TransactionTemplate(transactions);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        doAnswer(invocation -> {
            var page = invocation.callRealMethod();
            writer.executeWithoutResult(tx -> {
                var delivery = deliveries.findById(deliveryId).orElseThrow();
                deliveries.update(delivery.recordChannelResult(MarketingChannelResult.TEST_ACCEPTED, acceptedAt));
                jobs.update(running.succeed("{}", acceptedAt));
            });
            return page;
        }).doCallRealMethod().when(historyProcessor).read(query);

        var first = history.readWithExecution(query);
        assertThat(first.page().items()).extracting(Item::status).containsExactly(MarketingDeliveryStatus.OUTCOME_UNKNOWN);
        assertThat(first.executionByDeliveryId()).containsExactlyEntriesOf(Map.of(deliveryId, ExecutionStatus.RUNNING));

        var next = history.readWithExecution(query);
        assertThat(next.page().items()).singleElement().satisfies(item -> {
            assertThat(item.status()).isEqualTo(MarketingDeliveryStatus.TEST_ACCEPTED);
            assertThat(item.finishedAt()).isEqualTo(acceptedAt);
        });
        assertThat(next.executionByDeliveryId()).containsExactlyEntriesOf(Map.of(deliveryId, ExecutionStatus.SUCCEEDED));
    }

    private void assertExecution(MarketingDeliveryHistoryPage page, long deliveryId, ExecutionStatus status) {
        assertThat(readWithExecution(MarketingDeliveryStatus.SCHEDULED, null, 1))
            .isEqualTo(new MarketingDeliveryHistoryWithExecution(page, Map.of(deliveryId, status)));
    }

    private MarketingDeliveryHistoryWithExecution readWithExecution(MarketingDeliveryStatus status, Cursor after, int size) {
        return history.readWithExecution(new MarketingDeliveryHistoryQuery(FROM, TO, status, after, size));
    }

    private Job insertJob(long id, long deliveryId, String type, Long requesterId) {
        return jobs.insert(Job.register(id, type, MarketingDeliveryJobProcessor.payloadOf(deliveryId),
            MarketingDeliveryJobProcessor.dedupKeyOf(deliveryId), requesterId, 0, TIE.plusSeconds(30), 3));
    }

    private MarketingDeliveryHistoryPage read(MarketingDeliveryStatus status, Cursor after, int size) {
        return history.read(new MarketingDeliveryHistoryQuery(FROM, TO, status, after, size));
    }

    private void insert(long id, Instant createdAt, MarketingDeliveryStatus status) {
        insert(id, createdAt, status, FIXTURE_MEMBER_ID, MarketingScenario.RESTOCK, "synthetic:" + id);
    }

    private void insert(long id, Instant createdAt, MarketingDeliveryStatus status, long memberId, MarketingScenario scenario, String subjectKey) {
        Instant scheduledAt = createdAt.plusSeconds(30);
        jdbc.update("""
            insert into operations.marketing_delivery
                (id, created_at, updated_at, member_id, scenario, subject_key, scheduled_at, status, finished_at, version)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
            """, id, Timestamp.from(createdAt), Timestamp.from(createdAt), memberId, scenario.name(), subjectKey, Timestamp.from(scheduledAt),
            status.name(), status.finished() ? Timestamp.from(scheduledAt.plusSeconds(1)) : null);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, SECONDS)).isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }
}
