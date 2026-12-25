package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentOrderSourcePort;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.port.out.FulfillmentShipmentSourcePort;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.service.processor.FulfillmentEvidenceComparisonProcessor;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.NotificationBatchInsertAdapter;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.NotificationRepositoryAdapter;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.NotificationEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.NotificationRepository;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRepositoryPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OperatorNotificationRecipientQueryPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OperatorSummaryNotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.AdminNotificationRecipientProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorNotificationRecipientProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorSummaryNotificationProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorSummaryNotificationPushProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.AssistantFindingRepositoryAdapter;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.entity.AssistantFindingEntity;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingRepository;
import com.commercefoundry.domainlayer.operationsassistant.adapter.out.persistence.repository.AssistantFindingScanRepository;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentApprovalOutcomeSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingScanSchedulerUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.HighValueOrderSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentUnknownSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.RepeatedCancellationSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.SharedShippingAddressSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.exception.UnresolvedReturnSourceException;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantFindingScanLockPort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.HighValueOrderSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.PaymentApprovalOutcomeSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.PaymentUnknownSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.RepeatedCancellationSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.SharedShippingAddressSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.UnresolvedReturnSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingScanProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingStateProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingTypePolicy;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.HighValueOrderFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.HighValueOrderSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.OverdueFulfillmentFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentApprovalOutcomeSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentFailureSpikeFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentUnknownSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.PaymentUnknownStuckFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.RepeatedCancellationFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.RepeatedCancellationSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.SharedShippingAddressFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.SharedShippingAddressSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.UnresolvedReturnFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.UnresolvedReturnSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidatePage;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentApprovalOutcomes;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Cursor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidatePage;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.RepeatedCancellationMember;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.RepeatedCancellationMemberPage;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.SharedShippingAddressGroup;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.SharedShippingAddressGroupPage;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidatePage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.shared.commerce.CurrencyCode;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 미출고 탐지 스캔 한 번의 실제 저장 결과 (#224 P1-3). 저장 경계(Processor → Adapter → Entity · H2)와 notification 저장 · 읽음은 실물이고,
 * 원격 원천(order) · 수신자(auth) · 락 · SSE 전달만 합성이다. 새 Spring Boot 컨텍스트 조합을 늘리지 않게 JPA 조각만 올리고 클래스 끝에서 닫는다.
 */
@SpringJUnitConfig(AssistantFindingScanH2Test.Config.class)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:assistant-finding-scan;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.jpa.properties.hibernate.default_schema=operations", "spring.data.jpa.repositories.enabled=false"
})
@Execution(ExecutionMode.SAME_THREAD)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AssistantFindingScanH2Test {

    static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    /** 원천 아이디는 JS 안전 정수를 넘는 값으로 둔다 — 알림 제목 · 링크에 새지 않았는지 문자열로 찾는다. */
    static final long ORDER = 9_007_199_254_740_993L;
    static final long ADMIN = 101L;
    static final long STAFF = 102L;
    static final long MANAGER = 103L;

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired AssistantFindingScanSchedulerUseCase scan;
    @Autowired AssistantFindingScanProcessor scans;
    @Autowired AssistantFindingStateProcessor states;
    @Autowired FulfillmentEvidenceComparisonProcessor evidence;
    @Autowired UnresolvedReturnSourceProcessor returnSource;
    @Autowired PaymentUnknownSourceProcessor paymentSource;
    @Autowired RepeatedCancellationSourceProcessor cancellationSource;
    @Autowired HighValueOrderSourceProcessor highValueOrderSource;
    @Autowired SharedShippingAddressSourceProcessor sharedAddressSource;
    @Autowired PaymentApprovalOutcomeSourceProcessor approvalOutcomeSource;
    @Autowired OperatorNotificationRecipientProcessor recipientProcessor;
    @Autowired AdminNotificationRecipientProcessor adminRecipientProcessor;
    @Autowired OperatorSummaryNotificationProcessor summaries;
    @Autowired OperatorSummaryNotificationPushProcessor pushProcessor;
    @Autowired NotificationRepositoryPort notifications;
    @Autowired SampleClock clock;
    @Autowired FakeOrders orders;
    @Autowired FakeRecipients recipients;
    @Autowired CapturingPush push;

    @BeforeEach
    void reset() {
        jdbc.update("delete from operations.assistant_finding");
        jdbc.update("delete from operations.assistant_finding_scan");
        jdbc.update("delete from operations.notification");
        clock.now = NOW;
        orders.reset();
        recipients.reset(List.of(ADMIN, STAFF, MANAGER));
        push.batches.clear();
    }

    @Test
    void anOrderUnshippedFor49HoursOpensOneFindingAndAlertsEveryFulfillmentReader() {
        orders.put(ORDER, NOW.minus(Duration.ofHours(49)));

        scan.scan();

        assertThat(recipients.asked).containsExactly(AdminPermission.FULFILLMENT_READ);
        var finding = onlyFinding();
        assertThat(finding.get("status")).isEqualTo("OPEN");
        assertThat(((Number) finding.get("source_id")).longValue()).isEqualTo(ORDER);
        assertThat(((Number) finding.get("alerted_stage")).intValue()).isEqualTo(1);
        var rows = notificationRows();
        assertThat(rows).extracting(row -> ((Number) row.get("recipient_member_id")).longValue()).containsExactly(ADMIN, STAFF, MANAGER);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.get("kind")).isEqualTo("ANOMALY");
            assertThat(row.get("severity")).isEqualTo("WARNING");
            assertThat(row.get("title")).isEqualTo("결제 후 48시간이 지나도록 출고되지 않은 주문 1건을 새로 확인했습니다. 상품 준비중 주문을 확인해 주세요.");
            assertThat(row.get("link_path")).isEqualTo("/admin/orders?status=PREPARING");
            assertThat(row.get("source_type")).isEqualTo("ASSISTANT_OVERDUE_FULFILLMENT");
            assertThat((String) row.get("title") + row.get("link_path")).doesNotContain(Long.toString(ORDER));
            assertThat(((Number) row.get("source_id")).longValue()).isNotEqualTo(ORDER);
            assertThat(row.get("read_at")).isNull();
        });
        // 커밋 뒤 한 번에 전달한다 — 저장된 수신자별 알림 그대로.
        assertThat(push.batches).singleElement().satisfies(batch ->
            assertThat(batch).extracting(Notification::recipientMemberId).containsExactly(ADMIN, STAFF, MANAGER));
        var scanRow = scanRow();
        assertThat(scanRow.get("incomplete_reason")).isNull();
        assertThat(scanRow.get("last_alert_at")).isNotNull();
    }

    @Test
    void aRerunSendsNothingNewAndEachOperatorReadsIndependently() {
        orders.put(ORDER, NOW.minus(Duration.ofHours(49)));
        scan.scan();
        clock.now = NOW.plus(Duration.ofMinutes(10));

        scan.scan();

        assertThat(notificationRows()).hasSize(3);
        assertThat(push.batches).hasSize(1);
        assertThat(((Number) onlyFinding().get("observed_count")).intValue()).isEqualTo(2);

        var adminNotification = notificationRows().stream().filter(row -> ((Number) row.get("recipient_member_id")).longValue() == ADMIN)
            .map(row -> ((Number) row.get("id")).longValue()).findFirst().orElseThrow();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> notifications.markReadIfUnread(adminNotification, ADMIN, clock.now));
        assertThat(notifications.countUnread(ADMIN)).isZero();
        assertThat(notifications.countUnread(STAFF)).isEqualTo(1);
        assertThat(notifications.countUnread(MANAGER)).isEqualTo(1);
    }

    @Test
    void aShippedOrderMissingFromACompleteScanIsResolvedWithoutAnotherAlert() {
        orders.put(ORDER, NOW.minus(Duration.ofHours(49)));
        scan.scan();
        orders.remove(ORDER);
        clock.now = NOW.plus(Duration.ofMinutes(10));

        scan.scan();

        assertThat(onlyFinding().get("status")).isEqualTo("RESOLVED");
        assertThat(onlyFinding().get("resolved_at")).isNotNull();
        assertThat(notificationRows()).hasSize(3);
        assertThat(scanRow().get("incomplete_reason")).isNull();
    }

    @Test
    void pageSizeOneWalksEveryOrderAndCountsThemInOneSummary() {
        orders.put(ORDER, NOW.minus(Duration.ofHours(70)));
        orders.put(ORDER + 1, NOW.minus(Duration.ofHours(60)));
        orders.put(ORDER + 2, NOW.minus(Duration.ofHours(50)));

        facade(new AssistantFindingProperties.OverdueFulfillment(true, null, null, 1, 20, null)).scan();

        assertThat(findingStatuses()).containsExactly(Map.entry(ORDER, "OPEN"), Map.entry(ORDER + 1, "OPEN"), Map.entry(ORDER + 2, "OPEN"));
        assertThat(orders.requests).allSatisfy(request -> assertThat(request.limit()).isEqualTo(1));
        assertThat(orders.requests).hasSize(5);
        assertThat(scanRow().get("incomplete_reason")).isNull();
        assertThat(notificationRows()).hasSize(3).allSatisfy(row -> assertThat((String) row.get("title")).contains("주문 3건을"));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void anAuthFailureKeepsTheFindingUnalertedAndTheNextCycleAlerts(CapturedOutput output) {
        orders.put(ORDER, NOW.minus(Duration.ofHours(49)));
        recipients.failing = true;

        scan.scan();

        assertThat(output.getAll()).contains("assistant_finding_recipient_failed type=OVERDUE_FULFILLMENT reason=recipient")
            .doesNotContain(Long.toString(ORDER)).doesNotContain(NotificationException.class.getSimpleName());

        assertThat(onlyFinding().get("status")).isEqualTo("OPEN");
        assertThat(onlyFinding().get("alerted_stage")).isNull();
        assertThat(notificationRows()).isEmpty();
        assertThat(push.batches).isEmpty();
        assertThat(scanRow().get("last_alert_at")).isNull();

        recipients.failing = false;
        clock.now = NOW.plus(Duration.ofMinutes(10));
        scan.scan();

        assertThat(((Number) onlyFinding().get("alerted_stage")).intValue()).isEqualTo(1);
        assertThat(notificationRows()).hasSize(3);
        assertThat(push.batches).hasSize(1);
    }

    @Test
    void noFulfillmentReaderKeepsTheFindingUnalertedUntilOneExists() {
        orders.put(ORDER, NOW.minus(Duration.ofHours(49)));
        recipients.reset(List.of());

        scan.scan();

        assertThat(onlyFinding().get("alerted_stage")).isNull();
        assertThat(notificationRows()).isEmpty();

        recipients.reset(List.of(STAFF));
        clock.now = NOW.plus(Duration.ofMinutes(10));
        scan.scan();

        assertThat(notificationRows()).extracting(row -> ((Number) row.get("recipient_member_id")).longValue()).containsExactly(STAFF);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void anOrderSourceFailureChangesNoFindingAndOnlyRecordsTheScanReason(CapturedOutput output) {
        orders.put(ORDER, NOW.minus(Duration.ofHours(49)));
        scan.scan();
        var before = onlyFinding();
        orders.failing = true;
        orders.remove(ORDER);
        clock.now = NOW.plus(Duration.ofMinutes(10));

        scan.scan();

        assertThat(output.getAll()).contains("assistant_finding_scan_failed type=OVERDUE_FULFILLMENT reason=source")
            .doesNotContain(Long.toString(ORDER)).doesNotContain(FulfillmentEvidenceSourceException.class.getSimpleName());

        assertThat(onlyFinding()).isEqualTo(before);
        assertThat(notificationRows()).hasSize(3);
        var scanRow = scanRow();
        assertThat(scanRow.get("incomplete_reason")).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(scanRow.get("last_scan_at")).isNotEqualTo(scanRow.get("last_complete_scan_at"));
    }

    @Test
    void missingApprovalEvidenceNeitherBlocksAlertsNorResolution() {
        orders.put(ORDER, NOW.minus(Duration.ofHours(49)));
        orders.missingApprovalEvidence = true;

        scan.scan();

        assertThat(notificationRows()).hasSize(3);
        var scanRow = scanRow();
        assertThat(scanRow.get("incomplete_reason")).isNull();
        assertThat(scanRow.get("last_complete_scan_at")).isEqualTo(scanRow.get("last_scan_at"));
    }

    @Test
    void aReminderReusesTheEmptyMarkAndWaitsForItsInterval() {
        orders.put(ORDER, NOW.minus(Duration.ofHours(49)));
        var reminding = facade(new AssistantFindingProperties.OverdueFulfillment(true, null, null, null, null, Duration.ofMinutes(30)));
        reminding.scan();
        var firstAlertAt = scanRow().get("last_alert_at");
        assertThat(firstAlertAt).isNotNull();
        assertThat(notificationRows()).hasSize(3);

        // 간격 안 — 새 대기도 재알림도 없다. 마지막 알림 시각도 그대로다.
        clock.now = NOW.plus(Duration.ofMinutes(10));
        reminding.scan();
        assertThat(notificationRows()).hasSize(3);
        assertThat(push.batches).hasSize(1);
        assertThat(scanRow().get("last_alert_at")).isEqualTo(firstAlertAt);

        // 간격이 지났다 — 결과는 건드리지 않고(빈 목록 markAlerted) 남은 건수로 다시 알리고 마지막 알림 시각만 옮긴다.
        clock.now = NOW.plus(Duration.ofMinutes(40));
        reminding.scan();
        var rows = notificationRows();
        assertThat(rows).hasSize(6);
        assertThat(rows).filteredOn(row -> ((String) row.get("title")).contains("주문 1건이 아직 남아 있습니다")).hasSize(3);
        assertThat(push.batches).hasSize(2);
        assertThat(scanRow().get("last_alert_at")).isNotEqualTo(firstAlertAt);
        assertThat(((Number) onlyFinding().get("alerted_stage")).intValue()).isEqualTo(1);
        assertThat(onlyFinding().get("status")).isEqualTo("OPEN");
    }

    /**
     * 적체로 잘린 스캔도 끝까지 읽은 앞 구간은 해소를 판정한다. 쪽 2 × 2쪽 — 첫 스캔은 70 · 65 · 60시간 전을 보고 60시간 전에서 멈춘다.
     * 앞의 두 주문이 출고된 뒤 다음 스캔은 60 · 55 · 50시간 전을 보고 50시간 전에서 멈춘다 — [창 시작, 50시간 전) 은 끝까지 읽었으므로 사라진 두 주문은 해소다.
     */
    @Test
    void aBacklogTruncatedScanStillResolvesShippedOrdersInFrontOfWhereItStopped() {
        long[] hoursAgo = {70, 65, 60, 55, 50, 49};
        for (int index = 0; index < hoursAgo.length; index++) {
            orders.put(ORDER + index, NOW.minus(Duration.ofHours(hoursAgo[index])));
        }
        var small = facade(new AssistantFindingProperties.OverdueFulfillment(true, null, null, 2, 2, null));
        small.scan();
        assertThat(findingStatuses()).containsExactly(Map.entry(ORDER, "OPEN"), Map.entry(ORDER + 1, "OPEN"), Map.entry(ORDER + 2, "OPEN"));
        assertThat(scanRow().get("incomplete_reason")).isEqualTo("MAX_PAGES");

        orders.remove(ORDER);
        orders.remove(ORDER + 1);
        clock.now = NOW.plus(Duration.ofMinutes(10));
        small.scan();

        assertThat(findingStatuses()).containsExactly(Map.entry(ORDER, "RESOLVED"), Map.entry(ORDER + 1, "RESOLVED"), Map.entry(ORDER + 2, "OPEN"),
            Map.entry(ORDER + 3, "OPEN"), Map.entry(ORDER + 4, "OPEN"));
        assertThat(scanRow().get("incomplete_reason")).as("잘린 사유는 그대로 남는다").isEqualTo("MAX_PAGES");
        assertThat(scanRow().get("last_complete_scan_at")).isNull();
    }

    /**
     * 해소 · 만료 UPDATE 도 저장 트랜잭션 몫이다. 이전 판정 없이 OPEN 1,500건이 쌓인 상태(모두 출고됨)에서 새 미출고 400건 · 수신자 1,000명의
     * 완전 스캔이 결과 INSERT 400 + 해소 UPDATE 1,500 + 알림 INSERT 1,000 + 알림 표시 UPDATE 400 을 한 트랜잭션에 커밋한다.
     */
    @Test
    void aCompleteScanClosesMoreThanAThousandAccumulatedFindingsInOneTransaction() {
        var accumulated = LongStream.range(0, 1_500)
            .mapToObj(index -> new AssistantFindingObservation.Item(ORDER + 10_000 + index, NOW.minus(Duration.ofHours(49)).minusSeconds(index), 1,
                AssistantFinding.Severity.WARNING))
            .toList();
        var end = NOW.minus(Duration.ofHours(48));
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> states.record(
            AssistantFindingObservation.complete(AssistantFindingType.OVERDUE_FULFILLMENT, NOW, end.minus(Duration.ofDays(31)), end, accumulated)));
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding where status = 'OPEN'", Long.class)).isEqualTo(1_500L);

        clock.now = NOW.plus(Duration.ofMinutes(10));
        LongStream.range(0, 400).forEach(index -> orders.put(ORDER + index, NOW.minus(Duration.ofHours(50)).minusSeconds(index)));
        recipients.reset(LongStream.rangeClosed(1, 1_000).boxed().toList());
        var started = System.nanoTime();

        scan.scan();

        var elapsed = Duration.ofNanos(System.nanoTime() - started);
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding where status = 'RESOLVED'", Long.class)).isEqualTo(1_500L);
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding where status = 'OPEN' and alerted_stage = 1", Long.class))
            .isEqualTo(400L);
        assertThat(jdbc.queryForObject("select count(*) from operations.notification", Long.class)).isEqualTo(1_000L);
        assertThat(scanRow().get("incomplete_reason")).isNull();
        assertThat(push.batches).singleElement().satisfies(batch -> assertThat(batch).hasSize(1_000));
        assertThat(elapsed).isLessThan(Duration.ofSeconds(AssistantFindingScanSchedulerFacade.WRITE_TIMEOUT_SECONDS));
    }

    /**
     * 저장 트랜잭션 시간 상한(15초) 근거: 설정 상한(쪽 50 × 20쪽 = 1,000건, 기본은 500건)과 수신자 상한 1,000명으로 첫 스캔을 돌린다.
     * 쪽마다 앞 쪽 마지막 행 하나가 겹쳐 실제로 연 결과는 50 + 49 × 19 = 981건이다. JDBC 배치 없이 한 건씩 나가도 한 트랜잭션 안에 커밋된다.
     */
    @Test
    void theLargestAllowedScanFitsInTheWriteTransaction() {
        LongStream.range(0, 1_000).forEach(index -> orders.put(ORDER + index, NOW.minus(Duration.ofHours(49)).minusSeconds(index)));
        recipients.reset(LongStream.rangeClosed(1, 1_000).boxed().toList());
        var started = System.nanoTime();

        facade(new AssistantFindingProperties.OverdueFulfillment(true, null, null, 50, 20, null)).scan();

        var elapsed = Duration.ofNanos(System.nanoTime() - started);
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding where alerted_stage = 1", Long.class)).isEqualTo(981L);
        assertThat(jdbc.queryForObject("select count(*) from operations.notification", Long.class)).isEqualTo(1_000L);
        assertThat(scanRow().get("incomplete_reason")).isEqualTo("MAX_PAGES");
        assertThat(push.batches).singleElement().satisfies(batch -> assertThat(batch).hasSize(1_000));
        assertThat(elapsed).isLessThan(Duration.ofSeconds(AssistantFindingScanSchedulerFacade.WRITE_TIMEOUT_SECONDS));
    }

    /** 설정을 바꾼 Facade. 안의 Processor 는 컨텍스트의 프록시라 트랜잭션 전파(MANDATORY · NEVER)가 그대로 걸린다. 미처리 반품 탐지는 꺼 둔다. */
    private AssistantFindingScanSchedulerUseCase facade(AssistantFindingProperties.OverdueFulfillment settings) {
        var properties = new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null), settings, null, null, null, null, null, null);
        return new AssistantFindingScanSchedulerFacade(scans, new OverdueFulfillmentFindingProcessor(properties, clock),
            new UnresolvedReturnFindingProcessor(properties, clock), states, new AssistantFindingTypePolicy(properties), evidence, returnSource,
            new PaymentUnknownStuckFindingProcessor(properties, clock), paymentSource, new RepeatedCancellationFindingProcessor(properties, clock), cancellationSource,
            new HighValueOrderFindingProcessor(properties, clock), highValueOrderSource,
            new SharedShippingAddressFindingProcessor(properties, clock), sharedAddressSource,
            new PaymentFailureSpikeFindingProcessor(properties, clock), approvalOutcomeSource,
            recipientProcessor, adminRecipientProcessor, summaries, pushProcessor, transactionManager);
    }

    private Map<String, Object> onlyFinding() {
        var rows = jdbc.queryForList("select * from operations.assistant_finding");
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    private Map<Long, String> findingStatuses() {
        var result = new TreeMap<Long, String>();
        jdbc.queryForList("select source_id, status from operations.assistant_finding").forEach(row ->
            result.put(((Number) row.get("source_id")).longValue(), (String) row.get("status")));
        return result;
    }

    private List<Map<String, Object>> notificationRows() {
        return jdbc.queryForList("select * from operations.notification order by recipient_member_id");
    }

    private Map<String, Object> scanRow() {
        return jdbc.queryForMap("select * from operations.assistant_finding_scan where type = 'OVERDUE_FULFILLMENT'");
    }

    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
        JdbcTemplateAutoConfiguration.class, TransactionAutoConfiguration.class})
    @EnableJpaAuditing
    // 앱과 같은 클래스 프록시(Spring Boot 기본) — Processor 를 구현 타입으로 주입한다
    @EnableTransactionManagement(proxyTargetClass = true)
    @EntityScan(basePackageClasses = {AssistantFindingEntity.class, NotificationEntity.class})
    @Import({AssistantFindingRepositoryAdapter.class, AssistantFindingStateProcessor.class, AssistantFindingScanProcessor.class,
        OverdueFulfillmentFindingProcessor.class, UnresolvedReturnFindingProcessor.class, AssistantFindingTypePolicy.class, AssistantFindingScanSchedulerFacade.class,
        FulfillmentEvidenceComparisonProcessor.class, UnresolvedReturnSourceProcessor.class,
        PaymentUnknownStuckFindingProcessor.class, PaymentUnknownSourceProcessor.class,
        RepeatedCancellationFindingProcessor.class, RepeatedCancellationSourceProcessor.class,
        HighValueOrderFindingProcessor.class, HighValueOrderSourceProcessor.class,
        SharedShippingAddressFindingProcessor.class, SharedShippingAddressSourceProcessor.class,
        PaymentFailureSpikeFindingProcessor.class, PaymentApprovalOutcomeSourceProcessor.class, AdminNotificationRecipientProcessor.class,
        OperatorNotificationRecipientProcessor.class, OperatorSummaryNotificationProcessor.class, OperatorSummaryNotificationPushProcessor.class,
        NotificationBatchInsertAdapter.class, NotificationRepositoryAdapter.class})
    static class Config {

        @Bean
        AssistantFindingRepository assistantFindings(EntityManagerFactory factory) {
            return repositories(factory).getRepository(AssistantFindingRepository.class);
        }

        @Bean
        AssistantFindingScanRepository assistantFindingScans(EntityManagerFactory factory) {
            return repositories(factory).getRepository(AssistantFindingScanRepository.class);
        }

        @Bean
        NotificationRepository notificationRepository(EntityManagerFactory factory) {
            return repositories(factory).getRepository(NotificationRepository.class);
        }

        @Bean
        SnowflakeIdGenerator assistantFindingScanIds() {
            return new SnowflakeIdGenerator(3, 12);
        }

        @Bean
        SampleClock assistantFindingScanClock() {
            return new SampleClock();
        }

        /** 컨텍스트의 Facade 는 (공통 스캔 플래그와 함께) 미출고만 켠다 — 미처리 반품은 {@code UnresolvedReturnScanH2Test} 가 설정을 바꾼 Facade 로 켠다(꺼짐 확인은 이 빈). */
        @Bean
        AssistantFindingProperties assistantFindingProperties() {
            return new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null),
                new AssistantFindingProperties.OverdueFulfillment(true, null, null, null, null, null), null, null, null, null, null, null);
        }

        @Bean
        AssistantFindingScanLockPort assistantFindingScanLock() {
            return (type, action) -> action.run();
        }

        @Bean
        FakeOrders fakeOrders() {
            return new FakeOrders();
        }

        @Bean
        FakeReturns fakeReturns() {
            return new FakeReturns();
        }

        @Bean
        FakePayments fakePayments() {
            return new FakePayments();
        }

        @Bean
        FakeCancellations fakeCancellations() {
            return new FakeCancellations();
        }

        @Bean
        FakeHighValueOrders fakeHighValueOrders() {
            return new FakeHighValueOrders();
        }

        @Bean
        FakeSharedAddresses fakeSharedAddresses() {
            return new FakeSharedAddresses();
        }

        @Bean
        FakeApprovalOutcomes fakeApprovalOutcomes() {
            return new FakeApprovalOutcomes();
        }

        @Bean
        FulfillmentShipmentSourcePort unusedShipments() {
            return orderIds -> {
                throw new AssertionError("미출고 스캔은 배송 원천을 부르지 않는다");
            };
        }

        @Bean
        FakeRecipients fakeRecipients() {
            return new FakeRecipients();
        }

        @Bean
        FakeAdminRecipients fakeAdminRecipients() {
            return new FakeAdminRecipients();
        }

        @Bean
        CapturingPush capturingPush() {
            return new CapturingPush();
        }

        private static JpaRepositoryFactory repositories(EntityManagerFactory factory) {
            return new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(factory));
        }
    }

    /** order {@code overdue-fulfillment-candidates} 계약 흉내: {@code [from, cutoff)} 안을 승인 시각 · 아이디 오름차순으로 limit 개, 더 있으면 잘림. */
    static final class FakeOrders implements FulfillmentOrderSourcePort {

        private final Map<Long, Instant> approvals = new TreeMap<>();
        final List<FulfillmentEvidenceQuery> requests = new CopyOnWriteArrayList<>();
        volatile boolean failing;
        volatile boolean missingApprovalEvidence;

        void reset() {
            approvals.clear();
            requests.clear();
            failing = false;
            missingApprovalEvidence = false;
        }

        void put(long orderId, Instant approvedAt) {
            approvals.put(orderId, approvedAt);
        }

        void remove(long orderId) {
            approvals.remove(orderId);
        }

        @Override
        public OrderCandidateQueryResult readCandidates(FulfillmentEvidenceQuery query) {
            requests.add(query);
            if (failing) {
                throw new FulfillmentEvidenceSourceException(FulfillmentEvidenceSourceException.Source.ORDER, FulfillmentEvidenceSourceException.Reason.UNAVAILABLE);
            }
            var matching = new ArrayList<Map.Entry<Long, Instant>>();
            approvals.entrySet().stream()
                .filter(entry -> !entry.getValue().isBefore(query.fromInclusive()) && entry.getValue().isBefore(query.cutoffExclusive()))
                .sorted(Map.Entry.<Long, Instant>comparingByValue().thenComparing(Map.Entry.comparingByKey(Comparator.naturalOrder())))
                .forEach(matching::add);
            var page = matching.subList(0, Math.min(query.limit(), matching.size())).stream()
                .map(entry -> new OrderCandidate(Long.toString(entry.getKey()), entry.getValue()))
                .toList();
            return new OrderCandidateQueryResult(page, matching.size() > page.size(), missingApprovalEvidence);
        }
    }

    /**
     * order {@code unresolved-return-review-candidates} 계약 흉내: 접수 시각 {@code [from, cutoff)} 안을 접수 시각 · 클레임 아이디 오름차순으로 limit 개,
     * 더 있으면 잘림. 상태 필터는 원천 몫이라 넣은 반품은 모두 미처리 상태로 본다.
     */
    static final class FakeReturns implements UnresolvedReturnSourcePort {

        private final Map<Long, UnresolvedReturnCandidate> claims = new TreeMap<>();
        final List<Instant[]> requests = new CopyOnWriteArrayList<>();
        final List<Integer> limits = new CopyOnWriteArrayList<>();
        volatile boolean failing;

        void reset() {
            claims.clear();
            requests.clear();
            limits.clear();
            failing = false;
        }

        void put(long claimId, UnresolvedReturnCandidate.Status status, Instant requestedAt, Instant approvedAt) {
            claims.put(claimId, new UnresolvedReturnCandidate(claimId, status, requestedAt, approvedAt));
        }

        void remove(long claimId) {
            claims.remove(claimId);
        }

        @Override
        public UnresolvedReturnCandidatePage readCandidates(Instant fromInclusive, Instant cutoffExclusive, int limit) {
            requests.add(new Instant[] {fromInclusive, cutoffExclusive});
            limits.add(limit);
            if (failing) {
                throw new UnresolvedReturnSourceException(UnresolvedReturnSourceException.Reason.UNAVAILABLE);
            }
            var matching = claims.values().stream()
                .filter(claim -> !claim.requestedAt().isBefore(fromInclusive) && claim.requestedAt().isBefore(cutoffExclusive))
                .sorted(Comparator.comparing(UnresolvedReturnCandidate::requestedAt).thenComparingLong(UnresolvedReturnCandidate::claimId))
                .toList();
            var page = matching.subList(0, Math.min(limit, matching.size()));
            return new UnresolvedReturnCandidatePage(page, page.isEmpty() ? null : page.getLast().requestedAt(), matching.size() > page.size());
        }
    }

    /**
     * payment {@code unknown-candidates} 계약 흉내: 승인 요청 시작 시각 {@code [from, cutoff)} 안을 시각 · 결제 아이디 오름차순으로 limit 개, 더 있으면 잘림.
     * 커서가 있으면 그 뒤부터 읽는다. 상태 필터는 원천 몫이라 넣은 결제는 모두 UNKNOWN 으로 본다.
     */
    static final class FakePayments implements PaymentUnknownSourcePort {

        private final Map<Long, PaymentUnknownCandidate> payments = new TreeMap<>();
        final List<Instant[]> requests = new CopyOnWriteArrayList<>();
        final List<Integer> limits = new CopyOnWriteArrayList<>();
        final List<Cursor> cursors = new CopyOnWriteArrayList<>();
        volatile boolean failing;
        volatile boolean ignoresCursor;

        void reset() {
            payments.clear();
            requests.clear();
            limits.clear();
            cursors.clear();
            failing = false;
            ignoresCursor = false;
        }

        void put(long paymentId, Instant approvalStartedAt, PaymentUnknownCandidate.Reason reason) {
            payments.put(paymentId, new PaymentUnknownCandidate(paymentId, approvalStartedAt, reason));
        }

        void remove(long paymentId) {
            payments.remove(paymentId);
        }

        @Override
        public PaymentUnknownCandidatePage readCandidates(Instant fromInclusive, Instant cutoffExclusive, int limit, Cursor after) {
            requests.add(new Instant[] {fromInclusive, cutoffExclusive});
            limits.add(limit);
            cursors.add(after);
            if (failing) {
                throw new PaymentUnknownSourceException(PaymentUnknownSourceException.Reason.UNAVAILABLE);
            }
            var matching = payments.values().stream()
                .filter(payment -> !payment.approvalStartedAt().isBefore(fromInclusive) && payment.approvalStartedAt().isBefore(cutoffExclusive))
                .filter(payment -> after == null || ignoresCursor || payment.cursor().isAfter(after))
                .sorted(Comparator.comparing(PaymentUnknownCandidate::approvalStartedAt).thenComparingLong(PaymentUnknownCandidate::paymentId))
                .toList();
            var page = matching.subList(0, Math.min(limit, matching.size()));
            return new PaymentUnknownCandidatePage(page, matching.size() > page.size());
        }
    }

    /**
     * order {@code repeated-cancellation-members} 계약 흉내: 회원마다 취소 접수(주문 아이디 → 접수 시각)를 두고, 접수 시각 {@code [from, cutoff)} 안의
     * 서로 다른 주문 수가 하한 이상인 회원을 {@code afterMemberId} 뒤부터 회원 아이디 오름차순으로 limit 명, 더 있으면 잘림.
     */
    static final class FakeCancellations implements RepeatedCancellationSourcePort {

        private final Map<Long, Map<Long, Instant>> requests = new TreeMap<>();
        final List<Object[]> calls = new CopyOnWriteArrayList<>();
        volatile boolean failing;

        void reset() {
            requests.clear();
            calls.clear();
            failing = false;
        }

        /** 회원이 주문 하나에 취소를 접수했다(같은 주문이면 마지막 접수 시각만 남는다 — 원천은 주문 수를 센다). */
        void request(long memberId, long orderId, Instant requestedAt) {
            requests.computeIfAbsent(memberId, ignored -> new TreeMap<>()).put(orderId, requestedAt);
        }

        void forget(long memberId) {
            requests.remove(memberId);
        }

        @Override
        public RepeatedCancellationMemberPage readMembers(Instant fromInclusive, Instant cutoffExclusive, int minOrders, long afterMemberId, int limit) {
            calls.add(new Object[] {fromInclusive, cutoffExclusive, minOrders, afterMemberId, limit});
            if (failing) {
                throw new RepeatedCancellationSourceException(RepeatedCancellationSourceException.Reason.UNAVAILABLE);
            }
            var matching = new ArrayList<RepeatedCancellationMember>();
            requests.forEach((memberId, orders) -> {
                var inWindow = orders.values().stream().filter(at -> !at.isBefore(fromInclusive) && at.isBefore(cutoffExclusive)).toList();
                if (memberId > afterMemberId && inWindow.size() >= minOrders) {
                    matching.add(new RepeatedCancellationMember(memberId, inWindow.size(), inWindow.stream().max(Comparator.naturalOrder()).orElseThrow()));
                }
            });
            var page = matching.subList(0, Math.min(limit, matching.size()));
            return new RepeatedCancellationMemberPage(List.copyOf(page), matching.size() > page.size());
        }
    }

    /**
     * order {@code high-value-review-candidates} 계약 흉내: 통화별 하한 이상인 출고 전 주문(아이디 → 생성 시각)을 두고, 생성 시각 {@code [from, cutoff)} 안의 주문을
     * {@code afterOrderId} 뒤부터 주문 아이디 오름차순으로 limit 건, 더 있으면 잘림. 상태 · 금액 판정은 order 쪽 시험이 본다.
     */
    static final class FakeHighValueOrders implements HighValueOrderSourcePort {

        private final Map<Long, Instant> orders = new TreeMap<>();
        final List<Object[]> calls = new CopyOnWriteArrayList<>();
        volatile boolean failing;

        void reset() {
            orders.clear();
            calls.clear();
            failing = false;
        }

        void put(long orderId, Instant orderedAt) {
            orders.put(orderId, orderedAt);
        }

        /** 출고 · 취소돼 원천에서 빠졌다. */
        void leave(long orderId) {
            orders.remove(orderId);
        }

        @Override
        public HighValueOrderCandidatePage readCandidates(
            Instant fromInclusive, Instant cutoffExclusive, long minKrwAmount, long minUsdAmount, long afterOrderId, int limit
        ) {
            calls.add(new Object[] {fromInclusive, cutoffExclusive, minKrwAmount, minUsdAmount, afterOrderId, limit});
            if (failing) {
                throw new HighValueOrderSourceException(HighValueOrderSourceException.Reason.UNAVAILABLE);
            }
            var matching = orders.entrySet().stream()
                .filter(order -> order.getKey() > afterOrderId && !order.getValue().isBefore(fromInclusive) && order.getValue().isBefore(cutoffExclusive))
                .map(order -> new HighValueOrderCandidate(order.getKey(), order.getValue()))
                .toList();
            var page = matching.subList(0, Math.min(limit, matching.size()));
            return new HighValueOrderCandidatePage(page, matching.size() > page.size());
        }
    }

    /**
     * order {@code shared-shipping-address-groups} 계약 흉내: 주문(아이디 → 배송지 표지 · 회원 · 생성 시각)을 두고, 생성 시각 {@code [from, cutoff)} 안의 주문을 배송지로 묶어
     * 서로 다른 회원 수가 하한 이상인 묶음을 {@code afterOrderId} 뒤부터 대표(가장 작은) 주문 아이디 오름차순으로 limit 개, 더 있으면 잘림. 주소 비교 규칙 · 상태는 order 쪽 시험이 본다.
     */
    static final class FakeSharedAddresses implements SharedShippingAddressSourcePort {

        private record PlacedOrder(String place, long memberId, Instant orderedAt) {
        }

        private final Map<Long, PlacedOrder> orders = new TreeMap<>();
        final List<Object[]> calls = new CopyOnWriteArrayList<>();
        volatile boolean failing;

        void reset() {
            orders.clear();
            calls.clear();
            failing = false;
        }

        void put(long orderId, String place, long memberId, Instant orderedAt) {
            orders.put(orderId, new PlacedOrder(place, memberId, orderedAt));
        }

        /** 결제 취소가 끝나 원천에서 빠졌다. */
        void leave(long orderId) {
            orders.remove(orderId);
        }

        @Override
        public SharedShippingAddressGroupPage readGroups(Instant fromInclusive, Instant cutoffExclusive, int minMembers, long afterOrderId, int limit) {
            calls.add(new Object[] {fromInclusive, cutoffExclusive, minMembers, afterOrderId, limit});
            if (failing) {
                throw new SharedShippingAddressSourceException(SharedShippingAddressSourceException.Reason.UNAVAILABLE);
            }
            var places = new TreeMap<String, TreeMap<Long, PlacedOrder>>();
            orders.forEach((orderId, order) -> {
                if (!order.orderedAt().isBefore(fromInclusive) && order.orderedAt().isBefore(cutoffExclusive)) {
                    places.computeIfAbsent(order.place(), ignored -> new TreeMap<>()).put(orderId, order);
                }
            });
            var matching = places.values().stream()
                .map(place -> new SharedShippingAddressGroup(place.firstKey(), place.values().stream().mapToLong(PlacedOrder::memberId).distinct().count(),
                    place.values().stream().map(PlacedOrder::orderedAt).max(Comparator.naturalOrder()).orElseThrow()))
                .filter(group -> group.memberCount() >= minMembers && group.representativeOrderId() > afterOrderId)
                .sorted(Comparator.comparingLong(SharedShippingAddressGroup::representativeOrderId))
                .toList();
            var page = matching.subList(0, Math.min(limit, matching.size()));
            return new SharedShippingAddressGroupPage(page, matching.size() > page.size());
        }
    }

    /**
     * payment {@code approval-outcomes} 계약 흉내: 승인 시도(주문 · 통화 · 성공 여부 · 요청 시작 시각)를 두고 {@code [from, cutoff)} 안을 통화별 서로 다른 주문 수로 센다.
     * 어떤 상태를 실패 · 승인으로 보는지는 payment 쪽 시험이 본다.
     */
    static final class FakeApprovalOutcomes implements PaymentApprovalOutcomeSourcePort {

        private record Attempt(long orderId, CurrencyCode currency, boolean approved, Instant startedAt) {
        }

        private final List<Attempt> attempts = new CopyOnWriteArrayList<>();
        final List<List<Instant>> calls = new CopyOnWriteArrayList<>();
        volatile boolean failing;

        void reset() {
            attempts.clear();
            calls.clear();
            failing = false;
        }

        void put(long orderId, CurrencyCode currency, boolean approved, Instant startedAt) {
            attempts.add(new Attempt(orderId, currency, approved, startedAt));
        }

        @Override
        public PaymentApprovalOutcomes readOutcomes(Instant fromInclusive, Instant cutoffExclusive) {
            calls.add(List.of(fromInclusive, cutoffExclusive));
            if (failing) {
                throw new PaymentApprovalOutcomeSourceException(PaymentApprovalOutcomeSourceException.Reason.UNAVAILABLE);
            }
            var inside = attempts.stream().filter(attempt -> !attempt.startedAt().isBefore(fromInclusive) && attempt.startedAt().isBefore(cutoffExclusive)).toList();
            var currencies = inside.stream().map(Attempt::currency).distinct().sorted(Comparator.comparing(CurrencyCode::name)).map(currency -> {
                var failed = inside.stream().filter(attempt -> attempt.currency() == currency && !attempt.approved()).toList();
                var approved = inside.stream().filter(attempt -> attempt.currency() == currency && attempt.approved()).toList();
                return new PaymentApprovalOutcomes.CurrencyOutcome(currency, failed.stream().mapToLong(Attempt::orderId).distinct().count(),
                    approved.stream().mapToLong(Attempt::orderId).distinct().count(),
                    failed.stream().map(Attempt::startedAt).max(Comparator.naturalOrder()).orElse(null));
            }).toList();
            return new PaymentApprovalOutcomes(currencies);
        }
    }

    /** 대표 관리자 수신자(auth {@code admin-notification-recipients}) 대역 — 물은 권한을 기록한다. */
    static final class FakeAdminRecipients implements NotificationRecipientPort {

        final List<AdminPermission> asked = new CopyOnWriteArrayList<>();
        volatile List<Long> admins = List.of();
        volatile boolean failing;

        void reset(List<Long> admins) {
            this.admins = admins;
            asked.clear();
            failing = false;
        }

        @Override
        public List<Long> findAllActiveAdminIds(AdminPermission authority) {
            asked.add(authority);
            if (failing) {
                throw new NotificationException(NotificationErrorCode.RECIPIENTS_UNAVAILABLE);
            }
            return admins;
        }
    }

    static final class FakeRecipients implements OperatorNotificationRecipientQueryPort {

        final List<AdminPermission> asked = new CopyOnWriteArrayList<>();
        volatile List<Long> operators = List.of();
        volatile boolean failing;

        void reset(List<Long> operators) {
            this.operators = operators;
            asked.clear();
            failing = false;
        }

        @Override
        public List<Long> findActiveOperatorIds(AdminPermission authority) {
            asked.add(authority);
            if (failing) {
                throw new NotificationException(NotificationErrorCode.RECIPIENTS_UNAVAILABLE);
            }
            return operators;
        }
    }

    static final class CapturingPush implements OperatorSummaryNotificationPushPort {

        final List<List<Notification>> batches = new CopyOnWriteArrayList<>();

        @Override
        public void enqueue(List<Notification> notifications) {
            batches.add(List.copyOf(notifications));
        }
    }

    static final class SampleClock extends Clock {

        volatile Instant now = NOW;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
