package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.adapter.out.client.ManualRefundCandidateClientAdapter;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.ManualRefundReconciliationClient;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.ManualRefundObservationRepository;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.exception.PaymentQueryException;
import com.commercefoundry.domainlayer.order.application.info.ManualRefundAlertObservationInfo.Bucket;
import com.commercefoundry.domainlayer.order.application.info.ManualRefundReconciliationAdminInfo;
import com.commercefoundry.domainlayer.order.application.mapper.OrderMapperImpl;
import com.commercefoundry.domainlayer.order.application.service.ManualRefundReconciliationFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundAlertObservationProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundCandidateProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundReconciliationAdminProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundReconciliationProcessor;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage.Candidate;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundCandidatePage.SourceStatus;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservation;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundScanCursor;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.global.properties.ManualRefundReconciliationProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ManualRefundReconciliationPersistenceContract.Config.class, QuerydslConfigurer.class, OrderServiceFeaturesConfig.class,
    ManualRefundReconciliationAdapter.class, ManualRefundReconciliationProcessor.class, ManualRefundReconciliationFacade.class,
    ManualRefundCandidateProcessor.class, ManualRefundCandidateClientAdapter.class, ManualRefundReconciliationAdminQueryAdapter.class,
    ManualRefundReconciliationAdminProcessor.class, ManualRefundAlertQueryAdapter.class, ManualRefundAlertObservationProcessor.class})
@TestPropertySource(properties = {
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false",
    "commerce.messaging.enabled=false"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
abstract class ManualRefundReconciliationPersistenceContract {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    static final Duration GRACE = Duration.ofMinutes(1);
    static final Instant NOW = Instant.parse("2026-11-01T00:00:00Z");
    private static final SourceStatus SOURCE = SourceStatus.EXTERNAL_PG_REFUNDED;

    @Autowired ManualRefundReconciliationFacade facade;
    @Autowired ManualRefundReconciliationProcessor processor;
    @Autowired ManualRefundAlertObservationProcessor alertObservation;
    @Autowired ManualRefundReconciliationAdminProcessor admin;
    @Autowired ManualRefundObservationRepository observations;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean ManualRefundReconciliationClient payment;
    @MockitoBean Clock clock;

    @BeforeEach
    void reset() {
        jdbc.update("delete from orders.manual_refund_observation");
        jdbc.update("delete from orders.manual_refund_scan_cursor");
        jdbc.update("delete from orders.claim");
        jdbc.update("delete from orders.orders");
        when(clock.instant()).thenReturn(NOW);
    }

    @Test
    void alertSnapshotRequiresInitializedCursorButAcceptsAnEmptyCommittedScan() {
        assertThatThrownBy(alertObservation::observe).isInstanceOfSatisfying(OrderException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.MANUAL_REFUND_OBSERVATION_UNAVAILABLE));

        processor.apply(processor.cursor(), finalPage(0), GRACE);
        when(clock.instant()).thenReturn(NOW.plusNanos(123_456_789));

        var observation = alertObservation.observe();

        assertThat(observation.observedAt()).isEqualTo(NOW.plusNanos(123_456_000));
        assertThat(observation.scanGeneration()).isEqualTo(processor.cursor().generation()).isPositive();
        assertThat(observation.permanentDivergence()).isEqualTo(new Bucket(0, null));
        assertThat(observation.restorationFailed()).isEqualTo(new Bucket(0, null));
        assertThat(observation.orderCleanupFailed()).isEqualTo(new Bucket(0, null));
    }

    @Test
    void alertSnapshotCountsOnlyVisibleAlertReasonsAndKeepsTheirOldestTime() {
        createOrder(1);
        claim(11, 1, 77, "REJECTED", null);
        claim(12, 1, 77, "RESTORATION_FAILED", "STOCK_FAILURE");
        claim(13, 1, 77, "RESTORATION_FAILED", "ORDER_STATUS_UNEXPECTED");
        claim(14, 1, 77, "REFUND_FAILED", "REFUND_FAILED");
        claim(15, 1, 78, "REJECTED", null);
        processor.apply(processor.cursor(), finalPage(15, 11, 12, 13, 14, 15), GRACE);

        when(clock.instant()).thenReturn(NOW.plus(GRACE));
        claim(16, 1, 77, "REJECTED", null);
        claim(17, 1, 77, "REJECTED", null);
        processor.apply(processor.cursor(), finalPage(17, 14, 16, 17), GRACE);
        assertThat(observation(14).visible()).isTrue();
        assertThat(observation(15).visible()).isTrue();
        jdbc.update("update orders.manual_refund_observation set visible = false where claim_id = 17");

        var observation = alertObservation.observe();

        assertThat(observation.scanGeneration()).isEqualTo(processor.cursor().generation());
        assertThat(observation.permanentDivergence()).isEqualTo(new Bucket(2, NOW));
        assertThat(observation.restorationFailed()).isEqualTo(new Bucket(1, NOW));
        assertThat(observation.orderCleanupFailed()).isEqualTo(new Bucket(1, NOW));

        when(clock.instant()).thenReturn(NOW.minusSeconds(1));
        assertThatThrownBy(alertObservation::observe).isInstanceOfSatisfying(OrderException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.MANUAL_REFUND_OBSERVATION_UNAVAILABLE));
    }

    @Test
    void classifiesOnlyAfterMatchingTheClaimPaymentAndOrder() {
        createOrder(1);
        claim(11, 1, 77, "REJECTED", null);
        claim(12, 1, 77, "RESTORATION_FAILED", "STOCK_FAILURE");
        claim(13, 1, 77, "RESTORATION_FAILED", "ORDER_STATUS_UNEXPECTED");
        claim(14, 1, 78, "REFUNDED", null);
        claim(15, 2, 77, "REJECTED", null);
        claim(16, 1, 77, "COMPLETED", null);

        processor.apply(processor.cursor(), finalPage(17, 11, 12, 13, 14, 15, 16, 17), GRACE);

        assertReason(11, ManualRefundObservationReason.PERMANENT_DIVERGENCE);
        assertReason(12, ManualRefundObservationReason.RESTORATION_FAILED);
        assertReason(13, ManualRefundObservationReason.ORDER_CLEANUP_FAILED);
        assertReason(14, ManualRefundObservationReason.CORRELATION_ERROR);
        assertReason(15, ManualRefundObservationReason.CORRELATION_ERROR);
        assertReason(17, ManualRefundObservationReason.CORRELATION_ERROR);
        assertThat(observation(14).orderId()).isNull();
        assertThat(observations.findById(16L)).isEmpty();
        assertThat(jdbc.queryForObject("select status from orders.claim where id = 11", String.class)).isEqualTo("REJECTED");
        assertThat(jdbc.queryForObject("select status from orders.orders where id = 1", String.class)).isEqualTo("SHIPPING");
    }

    @Test
    void exposesPermanentDivergenceFromSyntheticPaymentFactsWithoutChangingOrderOrClaims() {
        createOrder(1);
        jdbc.update("update orders.orders set status = 'PAID' where id = 1");
        claim(11, 1, 77, "REJECTED", null);
        claim(12, 1, 77, "REFUND_FAILED", "REFUND_FAILED");
        claim(13, 1, 77, "COMPLETED", null);
        claim(14, 1, 78, "REFUNDED", null);
        claim(15, 1, 77, "REFUNDED", null);
        var originalOrder = jdbc.queryForMap("select * from orders.orders where id = 1");
        var originalClaims = jdbc.queryForList("select * from orders.claim order by id");
        var wire = wirePage("15", """
            [
              {"claimId":"11","paymentId":"77","status":"EXTERNAL_PG_REFUNDED"},
              {"claimId":"12","paymentId":"77","status":"OFF_PG_REFUNDED"},
              {"claimId":"13","paymentId":"77","status":"OFF_PG_REFUNDED"},
              {"claimId":"14","paymentId":"77","status":"EXTERNAL_PG_REFUNDED"},
              {"claimId":"15","paymentId":"77","status":"EXTERNAL_PG_REFUNDED"}
            ]
            """);
        when(payment.candidates(0, null, 100)).thenReturn(wire);

        facade.scanOnePage();

        assertThat(observation(11).sourceStatus()).isEqualTo(SourceStatus.EXTERNAL_PG_REFUNDED);
        assertThat(observation(12).sourceStatus()).isEqualTo(SourceStatus.OFF_PG_REFUNDED);
        assertThat(observations.findById(13L)).isEmpty();
        assertThat(observations.findById(15L)).isEmpty();
        assertThat(admin.list(0, 10).getContent())
            .extracting(ManualRefundReconciliationAdminInfo::claimId, ManualRefundReconciliationAdminInfo::reason)
            .containsExactly(tuple(14L, ManualRefundObservationReason.CORRELATION_ERROR),
                tuple(11L, ManualRefundObservationReason.PERMANENT_DIVERGENCE));
        var first = alertObservation.observe();
        assertThat(first.permanentDivergence()).isEqualTo(new Bucket(1, NOW));
        assertThat(first.restorationFailed()).isEqualTo(new Bucket(0, null));
        assertThat(first.orderCleanupFailed()).isEqualTo(new Bucket(0, null));

        when(clock.instant()).thenReturn(NOW.plus(GRACE));
        facade.scanOnePage();

        assertThat(admin.list(0, 10).getContent()).extracting(ManualRefundReconciliationAdminInfo::reason)
            .containsExactly(ManualRefundObservationReason.CORRELATION_ERROR, ManualRefundObservationReason.PENDING,
                ManualRefundObservationReason.PERMANENT_DIVERGENCE);
        var second = alertObservation.observe();
        assertThat(second.scanGeneration()).isEqualTo(first.scanGeneration() + 1);
        assertThat(second.permanentDivergence()).isEqualTo(first.permanentDivergence());
        assertThat(second.restorationFailed()).isEqualTo(first.restorationFailed());
        assertThat(second.orderCleanupFailed()).isEqualTo(first.orderCleanupFailed());
        assertThat(jdbc.queryForMap("select * from orders.orders where id = 1")).isEqualTo(originalOrder);
        assertThat(jdbc.queryForList("select * from orders.claim order by id")).isEqualTo(originalClaims);
    }

    @Test
    void pendingBecomesVisibleOnlyOnValidReobservationAndAnExplicitMatchedRefundClearsIt() {
        createOrder(1);
        claim(11, 1, 77, "REFUND_FAILED", "REFUND_FAILED");
        processor.apply(processor.cursor(), finalPage(11, 11), GRACE);
        var firstCursor = processor.cursor();
        assertThat(observation(11).visible()).isFalse();

        when(clock.instant()).thenReturn(NOW.plus(GRACE));
        when(payment.candidates(0, null, 100)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            throw new IllegalStateException("synthetic payment timeout");
        });
        assertThatThrownBy(facade::scanOnePage).isInstanceOfSatisfying(PaymentQueryException.class,
            failure -> assertThat(failure.getFailure()).isEqualTo(PaymentQueryException.Failure.UNAVAILABLE));
        assertThat(processor.cursor()).isEqualTo(firstCursor);
        assertThat(observation(11).lastObservedAt()).isEqualTo(NOW);
        assertThat(observation(11).visible()).isFalse();

        processor.apply(firstCursor, finalPage(0), GRACE);
        assertThat(observation(11).visible()).isFalse();
        processor.apply(processor.cursor(), finalPage(11, 11), GRACE);
        assertThat(observation(11).visible()).isTrue();

        jdbc.update("update orders.claim set status = 'COMPLETED', failure_code = null where id = 11");
        processor.apply(processor.cursor(), finalPage(11, 11), GRACE);
        assertThat(observations.findById(11L)).isEmpty();
    }

    @Test
    void commitsAWholePageAndResumesWithStoredUpperThenFencesReplayedPagesIncludingEmpty() {
        var initial = processor.cursor();
        var first = new ManualRefundCandidatePage(200, LongStream.rangeClosed(1, 100).mapToObj(ManualRefundReconciliationPersistenceContract::candidate).toList(),
            100L);
        processor.apply(initial, first, GRACE);
        var resumed = new ManualRefundScanCursor(1, 100, 200L);
        assertThat(processor.cursor()).isEqualTo(resumed);
        when(payment.candidates(100, 200L, 100)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return wirePage("200", """
                [{"claimId":"200","paymentId":"77","status":"EXTERNAL_PG_REFUNDED"}]
                """);
        });

        facade.scanOnePage();
        var rewound = new ManualRefundScanCursor(2, 0, null);
        assertThat(processor.cursor()).isEqualTo(rewound);
        assertThat(observations.count()).isEqualTo(101);
        processor.apply(initial, first, GRACE);
        processor.apply(resumed, finalPage(200, 101), GRACE);
        assertThat(observations.findById(101L)).isEmpty();
        assertThat(processor.cursor()).isEqualTo(rewound);

        processor.apply(rewound, finalPage(0), GRACE);
        processor.apply(rewound, finalPage(0), GRACE);
        assertThat(processor.cursor()).isEqualTo(new ManualRefundScanCursor(3, 0, null));
        assertThat(observations.count()).isEqualTo(101);
    }

    @Test
    void visibleListExcludesPendingRowsAndCountsBeforePagination() {
        createOrder(1);
        claim(13, 1, 77, "REFUND_FAILED", "REFUND_FAILED");
        processor.apply(processor.cursor(), finalPage(13, 11, 12, 13), GRACE);
        Sort sort = Sort.by(Sort.Direction.DESC, "claimId");

        var first = observations.findByVisibleTrue(PageRequest.of(0, 1, sort));
        assertThat(first.getTotalElements()).isEqualTo(2);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(first.getContent().getFirst().getClaimId()).isEqualTo(12L);
        var second = observations.findByVisibleTrue(PageRequest.of(1, 1, sort));
        assertThat(second.getContent().getFirst().getClaimId()).isEqualTo(11L);
    }

    @Test
    void cursorAndObservationsRollBackTogetherAfterFlush() {
        var initial = processor.cursor();
        var tx = new TransactionTemplate(transactions);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            processor.apply(initial, finalPage(11, 11), GRACE);
            em.flush();
            throw new IllegalStateException("abort");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(processor.cursor()).isEqualTo(initial);
        assertThat(observations.count()).isZero();
    }

    void createOrder(long id) {
        var ids = new AtomicLong(500);
        var order = Order.place(id, 7, domesticQuote(quoteLine(101, 10_000, 2)), ids::incrementAndGet, address("KR"), 501L, NOW);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> em.persist(new OrderMapperImpl().toEntity(order)));
        jdbc.update("update orders.orders set status = 'SHIPPING' where id = ?", id);
    }

    private void claim(long id, long orderId, long paymentId, String status, String failureCode) {
        jdbc.update("""
            insert into orders.claim (id, order_id, request_key, type, status, payment_id, expected_refund_amount, expected_refund_currency,
                attempt_count, failure_code, next_attempt_at, created_at, updated_at, version)
            values (?, ?, ?, 'CANCELLATION', ?, ?, 100, 'KRW', 0, ?, ?, ?, ?, 0)
            """, id, orderId, UUID.randomUUID(), status, paymentId, failureCode, status.equals("REFUNDED") ? Timestamp.from(NOW) : null,
            Timestamp.from(NOW), Timestamp.from(NOW));
    }

    static ManualRefundCandidatePage finalPage(long upper, long... ids) {
        return new ManualRefundCandidatePage(upper, Arrays.stream(ids).mapToObj(ManualRefundReconciliationPersistenceContract::candidate).toList(), null);
    }

    private static JsonNode wirePage(String upper, String items) {
        return JSON.readTree("""
            {"dataHeader":{"success":true},"dataBody":{"upperClaimId":"%s","items":%s,"nextAfterClaimId":null}}
            """.formatted(upper, items));
    }

    private static Candidate candidate(long id) {
        return new Candidate(id, 77, SOURCE);
    }

    private ManualRefundObservation observation(long id) {
        return observations.findById(id).orElseThrow().toDomain();
    }

    private void assertReason(long id, ManualRefundObservationReason reason) {
        assertThat(observation(id).reason()).isEqualTo(reason);
        assertThat(observation(id).visible()).isTrue();
    }

    @TestConfiguration
    static class Config {
        @Bean ManualRefundReconciliationProperties properties() {
            return new ManualRefundReconciliationProperties(GRACE, GRACE);
        }

        @Bean CircuitBreakerRegistry circuitBreakerRegistry() {
            return CircuitBreakerRegistry.ofDefaults();
        }
    }
}
