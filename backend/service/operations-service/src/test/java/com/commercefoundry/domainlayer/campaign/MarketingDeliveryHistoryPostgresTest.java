package com.commercefoundry.domainlayer.campaign;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.MarketingDeliveryRepositoryAdapter;
import com.commercefoundry.domainlayer.campaign.adapter.out.persistence.repository.custom.MarketingDeliveryHistoryCustomRepositoryImpl;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery.Cursor;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage.Item;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingDeliveryHistoryUseCase;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryRepositoryPort;
import com.commercefoundry.domainlayer.campaign.application.service.facade.MarketingDeliveryHistoryFacade;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryHistoryProcessor;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingChannelResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.global.config.OperationsServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.lang.reflect.RecordComponent;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import org.springframework.transaction.PlatformTransactionManager;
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
    MarketingDeliveryHistoryFacade.class, MarketingDeliveryHistoryProcessor.class, MarketingDeliveryRepositoryAdapter.class
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@EnabledWithDockerOrOnCi
class MarketingDeliveryHistoryPostgresTest {

    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO = FROM.plus(31, ChronoUnit.DAYS);
    private static final Instant TIE = FROM.plusSeconds(1);
    private static final long FIXTURE_MEMBER_ID = 230;
    private static final long OTHER_FIXTURE_MEMBER_ID = 231;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private MarketingDeliveryHistoryUseCase history;
    @Autowired private MarketingDeliveryRepositoryPort deliveries;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    @AfterEach
    void removeFixtures() {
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
