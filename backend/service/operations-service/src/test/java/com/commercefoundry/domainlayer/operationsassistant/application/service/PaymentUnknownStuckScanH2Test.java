package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Reason.MANUAL_REVIEW;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Reason.STALE_IN_PROGRESS;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Reason.TIMEOUT;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status.REQUESTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.service.processor.FulfillmentEvidenceComparisonProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.AdminNotificationRecipientProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorNotificationRecipientProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorSummaryNotificationProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.OperatorSummaryNotificationPushProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingScanSchedulerUseCase;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingScanH2Test.CapturingPush;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingScanH2Test.FakeOrders;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingScanH2Test.FakePayments;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingScanH2Test.FakeRecipients;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingScanH2Test.FakeReturns;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingScanH2Test.SampleClock;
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
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.UnresolvedReturnFindingProcessor;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.UnresolvedReturnSourceProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Cursor;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.global.properties.AssistantFindingProperties.OverdueFulfillment;
import com.commercefoundry.global.properties.AssistantFindingProperties.PaymentUnknownStuck;
import com.commercefoundry.global.properties.AssistantFindingProperties.UnresolvedReturn;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 결제 결과 미확정 장기 체류 탐지 스캔의 실제 저장 결과 (#224 P3-1 PR-C). {@link AssistantFindingScanH2Test} 와 같은 JPA 조각 · 같은 설정을 쓰고,
 * 원격 원천(payment · order) · 수신자(auth) · 락 · SSE 전달만 합성이다. 컨텍스트의 Facade 는 이 종류가 꺼져 있어 꺼짐 확인에 쓰고,
 * 켠 경우는 설정을 바꾼 Facade(안의 Processor 는 컨텍스트 프록시)로 돌린다. 이 종류는 알림이 없는 목록 전용이라 알림 행 · 수신자 조회 · 전달이 없어야 한다.
 */
@SpringJUnitConfig(AssistantFindingScanH2Test.Config.class)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:assistant-finding-scan;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.jpa.properties.hibernate.default_schema=operations", "spring.data.jpa.repositories.enabled=false"
})
@Execution(ExecutionMode.SAME_THREAD)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class PaymentUnknownStuckScanH2Test {

    static final Instant NOW = AssistantFindingScanH2Test.NOW;
    /** 결제 아이디는 JS 안전 정수를 넘는 값으로 둔다 — PG 주문번호와 같은 값이라 로그에 없는지 문자열로 찾는다. */
    static final long PAYMENT = 9_007_199_254_742_993L;
    static final long CLAIM = 9_007_199_254_740_993L;
    static final long ORDER = 9_007_199_254_741_993L;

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
    @Autowired SampleClock clock;
    @Autowired FakeOrders orders;
    @Autowired FakeReturns returns;
    @Autowired FakePayments payments;
    @Autowired FakeRecipients recipients;
    @Autowired CapturingPush push;

    @BeforeEach
    void reset() {
        jdbc.update("delete from operations.assistant_finding");
        jdbc.update("delete from operations.assistant_finding_scan");
        jdbc.update("delete from operations.notification");
        clock.now = NOW;
        orders.reset();
        returns.reset();
        payments.reset();
        recipients.reset(List.of(101L, 102L));
        push.batches.clear();
    }

    @Test
    void aManualReviewIsImmediatelyCriticalAndOtherReasonsWaitAnHourWithoutAnyAlert(CapturedOutput output) {
        payments.put(PAYMENT, NOW.minus(Duration.ofMinutes(5)), MANUAL_REVIEW);
        payments.put(PAYMENT + 1, NOW.minus(Duration.ofHours(2)), TIMEOUT);
        payments.put(PAYMENT + 2, NOW.minus(Duration.ofMinutes(30)), STALE_IN_PROGRESS);
        // 창 끝(관측 − 1분)보다 늦게 시작된 승인 요청은 다음 스캔에서 본다 — 원천 컷오프가 원천 서버 시각을 넘지 않게 둔 여유다.
        payments.put(PAYMENT + 3, NOW.minus(Duration.ofSeconds(30)), MANUAL_REVIEW);

        paymentsOnly().scan();

        // 승인 요청 시작 시각 창 [관측 − 1분 − 90일, 관측 − 1분) 을 한 쪽 50건으로 읽는다. 다른 원천은 부르지 않는다.
        assertThat(payments.requests).singleElement().satisfies(window -> {
            assertThat(window[0]).isEqualTo(NOW.minus(Duration.ofMinutes(1)).minus(Duration.ofDays(90)));
            assertThat(window[1]).isEqualTo(NOW.minus(Duration.ofMinutes(1)));
        });
        assertThat(payments.limits).containsExactly(50);
        assertThat(orders.requests).isEmpty();
        assertThat(returns.requests).isEmpty();
        assertThat(findingStages()).containsExactly(Map.entry(PAYMENT, "2:CRITICAL:OPEN"), Map.entry(PAYMENT + 1, "1:WARNING:OPEN"));
        assertThat(jdbc.queryForList("select alerted_stage from operations.assistant_finding", Integer.class)).containsOnlyNulls();
        assertThat(jdbc.queryForObject("select occurred_at from operations.assistant_finding where source_id = ?", Instant.class, PAYMENT))
            .isEqualTo(NOW.minus(Duration.ofMinutes(5)));
        // 알림 없음 — 수신자를 묻지 않고, 알림 행 · 전달 · 마지막 알림 시각이 없다.
        assertThat(recipients.asked).isEmpty();
        assertThat(notificationCount()).isZero();
        assertThat(push.batches).isEmpty();
        assertThat(scanRow().get("incomplete_reason")).isNull();
        assertThat(scanRow().get("last_alert_at")).isNull();
        assertThat(output.getAll()).contains("assistant_finding_scan_recorded type=PAYMENT_UNKNOWN_STUCK complete=true seen=2 alerts=0");
        assertNoPaymentIdIn(output);
    }

    @Test
    void aRerunKeepsTheFindingsOpenWithoutAlertingAndAWaitingPaymentBecomesAWarningOnceDue(CapturedOutput output) {
        payments.put(PAYMENT, NOW.minus(Duration.ofMinutes(5)), MANUAL_REVIEW);
        payments.put(PAYMENT + 1, NOW.minus(Duration.ofMinutes(30)), TIMEOUT);
        paymentsOnly().scan();
        assertThat(findingStages()).containsOnlyKeys(PAYMENT);

        clock.now = NOW.plus(Duration.ofMinutes(31));
        paymentsOnly().scan();

        assertThat(findingStages()).containsExactly(Map.entry(PAYMENT, "2:CRITICAL:OPEN"), Map.entry(PAYMENT + 1, "1:WARNING:OPEN"));
        assertThat(jdbc.queryForObject("select observed_count from operations.assistant_finding where source_id = ?", Integer.class, PAYMENT)).isEqualTo(2);
        assertThat(jdbc.queryForList("select alerted_stage from operations.assistant_finding", Integer.class)).containsOnlyNulls();
        assertThat(notificationCount()).isZero();
        assertThat(recipients.asked).isEmpty();
        assertNoPaymentIdIn(output);
    }

    @Test
    void aPaymentThatLeftTheUnknownListIsResolvedOnTheNextCompleteScan() {
        payments.put(PAYMENT, NOW.minus(Duration.ofHours(3)), TIMEOUT);
        paymentsOnly().scan();
        // 재조회로 DONE · FAILED 가 확정되면 원천 목록에서 빠진다.
        payments.remove(PAYMENT);
        clock.now = NOW.plus(Duration.ofMinutes(10));

        paymentsOnly().scan();

        assertThat(findingStages()).containsExactly(Map.entry(PAYMENT, "1:WARNING:RESOLVED"));
        assertThat(jdbc.queryForObject("select resolved_at from operations.assistant_finding", Instant.class)).isNotNull();
        assertThat(notificationCount()).isZero();
    }

    @Test
    void moreThanAPageAtOneInstantCompletesAndResolvesTheWholeWindow() {
        payments.put(PAYMENT, NOW.minus(Duration.ofHours(5)), TIMEOUT);
        payments.put(PAYMENT + 1, NOW.minus(Duration.ofHours(2)), MANUAL_REVIEW);
        paymentsOnly().scan();
        assertThat(findingStages()).hasSize(2);

        // 둘 다 목록에서 빠졌지만, 그 사이 3시간 전 한 시각에 쪽 크기(50)보다 많은 51건이 몰렸다.
        payments.reset();
        var crowded = NOW.minus(Duration.ofHours(3));
        LongStream.rangeClosed(10, 60).forEach(offset -> payments.put(PAYMENT + offset, crowded, TIMEOUT));
        clock.now = NOW.plus(Duration.ofMinutes(10));
        paymentsOnly().scan();

        assertThat(payments.requests).hasSize(2).allSatisfy(window ->
            assertThat(window).containsExactly(clock.now.minus(Duration.ofMinutes(1)).minus(Duration.ofDays(90)), clock.now.minus(Duration.ofMinutes(1))));
        assertThat(payments.cursors).containsExactly(null, new Cursor(crowded, PAYMENT + 59));
        assertThat(scanRow().get("incomplete_reason")).isNull();
        var stages = findingStages();
        assertThat(stages.get(PAYMENT)).isEqualTo("1:WARNING:RESOLVED");
        assertThat(stages.get(PAYMENT + 1)).isEqualTo("2:CRITICAL:RESOLVED");
        assertThat(stages.entrySet().stream().filter(entry -> entry.getKey() >= PAYMENT + 10)).hasSize(51)
            .allSatisfy(entry -> assertThat(entry.getValue()).isEqualTo("1:WARNING:OPEN"));
    }

    @Test
    void thePageCapResolvesOnlyUnseenFindingsStrictlyBeforeTheLastTimestamp() {
        var crowded = NOW.minus(Duration.ofHours(3));
        long sameTimestamp = PAYMENT + 600;
        payments.put(PAYMENT, crowded.minusNanos(1_000), TIMEOUT);
        payments.put(sameTimestamp, crowded, MANUAL_REVIEW);
        payments.put(PAYMENT + 1, crowded.plusNanos(1_000), MANUAL_REVIEW);
        paymentsOnly().scan();
        var protectedFindings = "select * from operations.assistant_finding where source_id in (?, ?) order by source_id";
        var before = jdbc.queryForList(protectedFindings, sameTimestamp, PAYMENT + 1);

        payments.reset();
        LongStream.rangeClosed(10, 510).forEach(offset -> payments.put(PAYMENT + offset, crowded, TIMEOUT));
        clock.now = NOW.plus(Duration.ofMinutes(10));
        paymentsOnly().scan();

        assertThat(payments.limits).hasSize(10).containsOnly(50);
        assertThat(payments.cursors.getLast()).isEqualTo(new Cursor(crowded, PAYMENT + 459));
        assertThat(scanRow().get("incomplete_reason")).isEqualTo("MAX_PAGES");
        var stages = findingStages();
        assertThat(stages.get(PAYMENT)).isEqualTo("1:WARNING:RESOLVED");
        assertThat(stages.get(sameTimestamp)).isEqualTo("2:CRITICAL:OPEN");
        assertThat(stages.get(PAYMENT + 1)).isEqualTo("2:CRITICAL:OPEN");
        assertThat(jdbc.queryForList(protectedFindings, sameTimestamp, PAYMENT + 1)).isEqualTo(before);
        assertThat(stages.get(PAYMENT + 509)).isEqualTo("1:WARNING:OPEN");
        assertThat(stages).doesNotContainKey(PAYMENT + 510).hasSize(503);
    }

    @Test
    void aLegacySourceThatIgnoresTheCursorLeavesExistingFindingsUntouched() {
        var crowded = NOW.minus(Duration.ofHours(3));
        payments.put(PAYMENT, crowded.minusNanos(1_000), MANUAL_REVIEW);
        paymentsOnly().scan();
        var before = jdbc.queryForMap("select * from operations.assistant_finding where type = 'PAYMENT_UNKNOWN_STUCK'");

        payments.reset();
        payments.ignoresCursor = true;
        LongStream.rangeClosed(10, 60).forEach(offset -> payments.put(PAYMENT + offset, crowded, TIMEOUT));
        clock.now = NOW.plus(Duration.ofMinutes(10));
        paymentsOnly().scan();

        assertThat(payments.cursors).containsExactly(null, new Cursor(crowded, PAYMENT + 59));
        assertThat(jdbc.queryForMap("select * from operations.assistant_finding where type = 'PAYMENT_UNKNOWN_STUCK'")).isEqualTo(before);
        assertThat(scanRow().get("incomplete_reason")).isEqualTo("SOURCE_UNAVAILABLE");
    }

    @Test
    void aPaymentSourceFailureLeavesTheFindingsUntouchedWhileTheOtherTypesStillRunAndAlert(CapturedOutput output) {
        orders.put(ORDER, NOW.minus(Duration.ofHours(49)));
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(49)), null);
        payments.put(PAYMENT, NOW.minus(Duration.ofHours(2)), MANUAL_REVIEW);
        allTypes().scan();
        var before = jdbc.queryForMap("select * from operations.assistant_finding where type = 'PAYMENT_UNKNOWN_STUCK'");
        // 미출고 · 반품만 알린다(수신자 2명 × 2종류). 결제 결과 미확정은 수신자를 묻지 않는다.
        assertThat(notificationCount()).isEqualTo(4);
        assertThat(recipients.asked).containsExactly(AdminPermission.FULFILLMENT_READ, AdminPermission.ORDER_READ);

        payments.failing = true;
        payments.remove(PAYMENT);
        orders.put(ORDER + 1, NOW.minus(Duration.ofHours(50)));
        clock.now = NOW.plus(Duration.ofMinutes(10));
        allTypes().scan();

        assertThat(jdbc.queryForMap("select * from operations.assistant_finding where type = 'PAYMENT_UNKNOWN_STUCK'")).isEqualTo(before);
        assertThat(scanRows()).containsExactly(Map.entry("OVERDUE_FULFILLMENT", "-"), Map.entry("PAYMENT_UNKNOWN_STUCK", "SOURCE_UNAVAILABLE"),
            Map.entry("UNRESOLVED_RETURN", "-"));
        assertThat(notificationCount()).isEqualTo(6);
        assertThat(output.getAll()).contains("assistant_finding_scan_failed type=PAYMENT_UNKNOWN_STUCK reason=source source_reason=UNAVAILABLE pages=0");
        assertNoPaymentIdIn(output);
    }

    @Test
    void theOffFlagRunsNoPaymentScan() {
        payments.put(PAYMENT, NOW.minus(Duration.ofHours(2)), MANUAL_REVIEW);

        // 컨텍스트의 Facade — 미출고만 켜져 있다.
        scan.scan();

        assertThat(payments.requests).isEmpty();
        assertThat(scanRows()).containsOnlyKeys("OVERDUE_FULFILLMENT");
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding where type = 'PAYMENT_UNKNOWN_STUCK'", Long.class)).isZero();
    }

    @Test
    void thePaymentSourceIsNeverReadInsideATransaction() {
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            paymentSource.readCandidates(NOW.minus(Duration.ofDays(1)), NOW.minus(Duration.ofMinutes(1)), 50, null)))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(payments.requests).isEmpty();
    }

    private AssistantFindingScanSchedulerUseCase paymentsOnly() {
        return facade(null, null, new PaymentUnknownStuck(true, null, null));
    }

    private AssistantFindingScanSchedulerUseCase allTypes() {
        return facade(new OverdueFulfillment(true, null, null, null, null, null), new UnresolvedReturn(true, null, null, null, null, null, null),
            new PaymentUnknownStuck(true, null, null));
    }

    /** 설정을 바꾼 Facade. 안의 Processor 는 컨텍스트의 프록시라 트랜잭션 전파(MANDATORY · NEVER)가 그대로 걸린다. */
    private AssistantFindingScanSchedulerUseCase facade(OverdueFulfillment overdue, UnresolvedReturn returnSettings, PaymentUnknownStuck paymentSettings) {
        var properties = new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null), overdue, returnSettings, paymentSettings,
            null, null, null, null);
        return new AssistantFindingScanSchedulerFacade(scans, new OverdueFulfillmentFindingProcessor(properties, clock),
            new UnresolvedReturnFindingProcessor(properties, clock), states, new AssistantFindingTypePolicy(properties), evidence, returnSource,
            new PaymentUnknownStuckFindingProcessor(properties, clock), paymentSource, new RepeatedCancellationFindingProcessor(properties, clock), cancellationSource,
            new HighValueOrderFindingProcessor(properties, clock), highValueOrderSource,
            new SharedShippingAddressFindingProcessor(properties, clock), sharedAddressSource,
            new PaymentFailureSpikeFindingProcessor(properties, clock), approvalOutcomeSource,
            recipientProcessor, adminRecipientProcessor, summaries, pushProcessor, transactionManager);
    }

    private static void assertNoPaymentIdIn(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(Long.toString(PAYMENT)).doesNotContain(Long.toString(PAYMENT + 1));
    }

    /** 결제 아이디 → "단계:심각도:상태". */
    private Map<Long, String> findingStages() {
        var result = new TreeMap<Long, String>();
        jdbc.queryForList("select source_id, stage, severity, status from operations.assistant_finding where type = 'PAYMENT_UNKNOWN_STUCK'").forEach(row ->
            result.put(((Number) row.get("source_id")).longValue(), row.get("stage") + ":" + row.get("severity") + ":" + row.get("status")));
        return result;
    }

    private long notificationCount() {
        return jdbc.queryForObject("select count(*) from operations.notification", Long.class);
    }

    private Map<String, Object> scanRow() {
        return jdbc.queryForMap("select * from operations.assistant_finding_scan where type = 'PAYMENT_UNKNOWN_STUCK'");
    }

    /** 종류 → 미완 사유(없으면 "-"). */
    private Map<String, Object> scanRows() {
        var result = new TreeMap<String, Object>();
        jdbc.queryForList("select type, incomplete_reason from operations.assistant_finding_scan").forEach(row ->
            result.put((String) row.get("type"), row.get("incomplete_reason") == null ? "-" : row.get("incomplete_reason")));
        return result;
    }
}
