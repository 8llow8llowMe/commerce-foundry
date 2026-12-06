package com.commercefoundry.domainlayer.fulfillmentevidence.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.fulfillmentevidence.adapter.out.client.feign.FulfillmentOrderSourceClient;
import com.commercefoundry.domainlayer.fulfillmentevidence.adapter.out.client.feign.FulfillmentShipmentSourceClient;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException.Reason;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException.Source;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo.Candidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.service.OverdueFulfillmentAlertPlanningFacade.Plan;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.NotificationRepository;
import com.commercefoundry.domainlayer.notification.application.port.in.NotificationAdminUseCase;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRepositoryPort;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import feign.FeignException;
import feign.Request;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "commerce.messaging.enabled=false", "operations.jobs.worker.enabled=false", "operations.jobs.planner.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OverdueFulfillmentAlertPublicationPostgresTest {

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    private static final Instant FROM = Instant.parse("2025-11-01T00:00:00.000001Z");
    private static final Instant CUTOFF = FROM.plusSeconds(3600);
    private static final FulfillmentEvidenceQuery WINDOW = new FulfillmentEvidenceQuery(FROM, CUTOFF, 2);
    private static final FulfillmentEvidenceQuery OVERLAP = new FulfillmentEvidenceQuery(FROM, CUTOFF.plusSeconds(1), 2);
    private static final long FIRST = 9007199254740993L;
    private static final long SECOND = FIRST + 1;
    private static final String SOURCE_TYPE = "FULFILLMENT_REVIEW";
    private static final long RECIPIENT = 101L;
    private static final long OTHER = 102L;
    private static final Set<AdminPermission> RECIPIENT_PERMISSIONS = AdminPermission.grantedTo(MemberRole.STAFF);

    @Autowired private OverdueFulfillmentAlertPublicationFacade publication;
    @Autowired private NotificationRepository notifications;
    @Autowired private NotificationAdminUseCase inbox;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private CircuitBreakerRegistry circuits;
    @MockitoBean private FulfillmentOrderSourceClient orders;
    @MockitoBean private FulfillmentShipmentSourceClient shipments;
    @MockitoBean private NotificationPushPort push;
    @MockitoSpyBean private NotificationRepositoryPort storage;

    @BeforeEach
    void reset() {
        notifications.deleteAll();
        circuits.circuitBreaker("fulfillment-evidence-order").reset();
        circuits.circuitBreaker("fulfillment-evidence-delivery").reset();
    }

    @AfterEach
    void doesNotPush() {
        verifyNoInteractions(push);
    }

    @Test
    void recordsOnlyTheSelectedOrderAndKeepsTheFirstRecipientsInboxEntryOnReplay() {
        orderPage(row(FIRST) + "," + row(SECOND), false, false);
        shipmentPage(FIRST + "," + SECOND, "");

        var plan = recordSelected(WINDOW, SECOND);
        assertThat(plan.requests()).hasSize(2);
        var stored = notifications.findBySourceTypeAndSourceIdAndKind(SOURCE_TYPE, SECOND, NotificationKind.ANOMALY).orElseThrow();
        assertThat(stored.getRecipientMemberId()).isEqualTo(RECIPIENT);
        assertThat(stored.getSeverity()).isEqualTo(NotificationSeverity.INFO);
        assertThat(stored.getLinkPath()).isNull();

        assertThat(recordSelected(WINDOW, SECOND)).isEqualTo(plan);
        assertThat(recordSelected(OVERLAP, SECOND)).isEqualTo(plan);
        publication.recordSelected(OVERLAP, SECOND, OTHER, AdminPermission.grantedTo(MemberRole.OWNER));

        assertThat(notifications.findAll()).singleElement().satisfies(entry -> assertThat(entry.getId()).isEqualTo(stored.getId()));
        assertThat(inbox.list(RECIPIENT, 0, 10).contents()).singleElement().satisfies(item -> {
            assertThat(item.notificationId()).isEqualTo(Long.toString(stored.getId()));
            assertThat(item.kind().code()).isEqualTo("ANOMALY");
            assertThat(item.title()).isEqualTo("저장 송장이 확인되지 않아 출고 근거 검토가 필요합니다.");
            assertThat(item.read()).isFalse();
        });
        assertThat(inbox.list(OTHER, 0, 10).contents()).isEmpty();
        verify(orders, times(2)).readCandidates(FROM.toString(), OVERLAP.cutoffExclusive().toString(), 2);
    }

    @Test
    void rejectsUnverifiedInputsBeforeQueryingSourcesOrStorage() {
        assertThatThrownBy(() -> publication.recordSelected(WINDOW, FIRST, RECIPIENT, AdminPermission.grantedTo(MemberRole.CUSTOMER)))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> publication.recordSelected(WINDOW, FIRST, RECIPIENT, null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> publication.recordSelected(WINDOW, FIRST, 0, RECIPIENT_PERMISSIONS)).isInstanceOf(AccessDeniedException.class);
        assertThatIllegalArgumentException().isThrownBy(() -> recordSelected(WINDOW, 0));

        verifyNoInteractions(orders, shipments, storage);
        assertThat(notifications.count()).isZero();
    }

    @ParameterizedTest
    @CsvSource({"true,false", "false,true", "true,true"})
    void withholdsSelectedCandidateOnAnIncompletePage(boolean truncated, boolean missingApproval) {
        orderPage(row(FIRST) + "," + row(SECOND), truncated, missingApproval);
        shipmentPage(FIRST + "," + SECOND, shipmentRow(SECOND));

        var plan = recordSelected(WINDOW, FIRST);

        assertThat(plan.requests()).isEmpty();
        assertThat(plan.withheldReviewCandidates()).extracting(Candidate::orderId).containsExactly(Long.toString(FIRST));
        assertThat(plan.awaitingOrderSync()).extracting(Candidate::orderId).containsExactly(Long.toString(SECOND));
        assertThat(plan.truncated()).isEqualTo(truncated);
        assertThat(plan.missingApprovalEvidence()).isEqualTo(missingApproval);
        verifyNoInteractions(storage);
        assertThat(notifications.count()).isZero();
    }

    @Test
    void distinguishesCompleteEmptyPageFromAnUnconfirmedShipment() {
        orderPage("", false, false);
        var empty = recordSelected(WINDOW, FIRST);
        assertThat(empty.requests()).isEmpty();
        assertThat(empty.awaitingOrderSync()).isEmpty();
        assertThat(empty.truncated()).isFalse();
        assertThat(empty.missingApprovalEvidence()).isFalse();
        verifyNoInteractions(shipments, storage);

        orderPage(row(FIRST) + "," + row(SECOND), false, false);
        shipmentPage(FIRST + "," + SECOND, shipmentRow(FIRST));
        var pending = recordSelected(WINDOW, FIRST);

        assertThat(pending.requests()).singleElement().satisfies(request -> assertThat(request.sourceId()).isEqualTo(SECOND));
        assertThat(pending.awaitingOrderSync()).extracting(Candidate::orderId).containsExactly(Long.toString(FIRST));
        verifyNoInteractions(storage);
        assertThat(notifications.count()).isZero();
    }

    @ParameterizedTest
    @CsvSource({"ORDER", "DELIVERY"})
    void sourceFailureIsPropagatedBeforeAnyStorage(Source failedSource) {
        if (failedSource == Source.ORDER) {
            when(orders.readCandidates(FROM.toString(), CUTOFF.toString(), 2)).thenThrow(unavailable());
        } else {
            orderPage(row(FIRST), false, false);
            when(shipments.readShipments(Long.toString(FIRST))).thenThrow(unavailable());
        }

        assertThatThrownBy(() -> recordSelected(WINDOW, FIRST))
            .isInstanceOfSatisfying(FulfillmentEvidenceSourceException.class, failure -> {
                assertThat(failure.source()).isEqualTo(failedSource);
                assertThat(failure.reason()).isEqualTo(Reason.UNAVAILABLE);
            });
        verifyNoInteractions(storage);
        assertThat(notifications.count()).isZero();
    }

    @Test
    void readsSourcesOutOfTransactionAndCommitsRecordDespiteCallerRollback() {
        orderPage(row(FIRST), false, false);
        shipmentPage(Long.toString(FIRST), "");

        new TransactionTemplate(transactions).executeWithoutResult(outer -> {
            recordSelected(WINDOW, FIRST);
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            outer.setRollbackOnly();
        });

        assertThat(notifications.count()).isEqualTo(1);
    }

    @Test
    void overlappingFirstWritesKeepOneRowAndSurfaceTheConflictThenAllowReplay() throws Exception {
        orderPage(row(FIRST), false, false);
        shipmentPage(Long.toString(FIRST), "");
        var bothObservedMissing = new CyclicBarrier(2);
        doAnswer(invocation -> {
            var result = invocation.callRealMethod();
            bothObservedMissing.await(10, TimeUnit.SECONDS);
            return result;
        }).when(storage).findBySource(SOURCE_TYPE, FIRST, NotificationKind.ANOMALY);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> catchThrowable(() -> recordSelected(WINDOW, FIRST)));
            var second = executor.submit(() -> catchThrowable(() -> recordSelected(OVERLAP, FIRST)));
            var attempts = Arrays.asList(first.get(25, TimeUnit.SECONDS), second.get(25, TimeUnit.SECONDS));
            assertThat(attempts).containsNull().filteredOn(Objects::nonNull).singleElement()
                .isInstanceOfSatisfying(DataIntegrityViolationException.class, conflict ->
                    assertThat(conflict).hasMessageContaining("uk_notification_source_type_source_id_kind"));
        }

        doCallRealMethod().when(storage).findBySource(SOURCE_TYPE, FIRST, NotificationKind.ANOMALY);
        recordSelected(OVERLAP, FIRST);
        assertThat(notifications.count()).isEqualTo(1);
    }

    private Plan recordSelected(FulfillmentEvidenceQuery window, long orderId) {
        return publication.recordSelected(window, orderId, RECIPIENT, RECIPIENT_PERMISSIONS);
    }

    private void orderPage(String rows, boolean truncated, boolean missingApproval) {
        var body = "{\"candidates\":[%s],\"truncated\":%b,\"missingApprovalEvidence\":%b}".formatted(rows, truncated, missingApproval);
        when(orders.readCandidates(eq(FROM.toString()), anyString(), eq(2))).thenAnswer(call -> sourceResponse(body));
    }

    private void shipmentPage(String ids, String rows) {
        when(shipments.readShipments(ids)).thenAnswer(call -> sourceResponse("{\"items\":[" + rows + "]}"));
    }

    private static ResponseEntity<String> sourceResponse(String body) {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        return ResponseEntity.ok("""
            {"dataHeader":{"success":true,"resultCode":null,"resultMessage":null,"fieldErrors":null},"dataBody":%s}
            """.formatted(body));
    }

    private static String row(long orderId) {
        return "{\"orderId\":\"%d\",\"approvedAt\":\"%s\"}".formatted(orderId, FROM);
    }

    private static String shipmentRow(long orderId) {
        return "{\"orderId\":\"%d\",\"shippedAt\":\"%s\",\"orderSynced\":false}".formatted(orderId, CUTOFF);
    }

    private static FeignException unavailable() {
        var request = Request.create(Request.HttpMethod.GET, "http://synthetic.invalid", Map.of(), null, StandardCharsets.UTF_8, null);
        var response = feign.Response.builder().status(503).request(request).build();
        return FeignException.errorStatus("synthetic-source", response);
    }
}
