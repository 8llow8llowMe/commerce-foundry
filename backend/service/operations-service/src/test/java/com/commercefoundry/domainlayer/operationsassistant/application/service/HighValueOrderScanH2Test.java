package com.commercefoundry.domainlayer.operationsassistant.application.service;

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
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingScanH2Test.FakeCancellations;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingScanH2Test.FakeHighValueOrders;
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
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.global.properties.AssistantFindingProperties.HighValueOrder;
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
 * 고액 주문 탐지 스캔의 실제 저장 결과 (#224). {@link AssistantFindingScanH2Test} 와 같은 JPA 조각 · 같은 설정을 쓰고,
 * 원격 원천(order · payment) · 수신자(auth) · 락 · SSE 전달만 합성이다. 컨텍스트의 Facade 는 이 종류가 꺼져 있어 꺼짐 확인에 쓰고,
 * 켠 경우는 설정을 바꾼 Facade(안의 Processor 는 컨텍스트 프록시)로 돌린다.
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
class HighValueOrderScanH2Test {

    static final Instant NOW = AssistantFindingScanH2Test.NOW;
    /** 주문 아이디는 JS 안전 정수를 넘는 값으로 둔다 — 알림 제목 · 링크 · 로그에 새지 않았는지 문자열로 찾는다. */
    static final long ORDER = 9_007_199_254_745_993L;
    static final long CLAIM = 9_007_199_254_740_993L;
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
    @Autowired SampleClock clock;
    @Autowired FakeOrders orders;
    @Autowired FakeReturns returns;
    @Autowired FakePayments payments;
    @Autowired FakeCancellations cancellations;
    @Autowired FakeHighValueOrders highValues;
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
        cancellations.reset();
        highValues.reset();
        recipients.reset(List.of(ADMIN, STAFF, MANAGER));
        push.batches.clear();
    }

    @Test
    void aHighValueOrderOpensOneFindingAndAlertsEveryOrderReader(CapturedOutput output) {
        highValues.put(ORDER, NOW.minus(Duration.ofHours(2)));
        // 창 시작(관측 − 31일)보다 먼저 만든 주문은 원천이 주지 않는다.
        highValues.put(ORDER + 1, NOW.minus(Duration.ofDays(32)));

        highValuesOnly().scan();

        assertThat(recipients.asked).containsExactly(AdminPermission.ORDER_READ);
        // 주문 생성 시각 창 [관측 − 31일, 관측 − 1분), 1,000,000원 · 100,000센트, 첫 쪽 커서 0, 50건. 다른 원천은 부르지 않는다.
        assertThat(highValues.calls).singleElement().satisfies(call -> assertThat(call).containsExactly(
            NOW.minus(Duration.ofDays(31)), NOW.minus(Duration.ofMinutes(1)), 1_000_000L, 100_000L, 0L, 50));
        assertThat(orders.requests).isEmpty();
        assertThat(returns.requests).isEmpty();
        assertThat(payments.requests).isEmpty();
        assertThat(cancellations.calls).isEmpty();
        var finding = onlyFinding();
        assertThat(finding.get("type")).isEqualTo("HIGH_VALUE_ORDER");
        assertThat(finding.get("status")).isEqualTo("OPEN");
        assertThat(((Number) finding.get("source_id")).longValue()).isEqualTo(ORDER);
        assertThat(((Number) finding.get("stage")).intValue()).isEqualTo(1);
        assertThat(finding.get("severity")).isEqualTo("WARNING");
        assertThat(((Number) finding.get("alerted_stage")).intValue()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select occurred_at from operations.assistant_finding", Instant.class)).isEqualTo(NOW.minus(Duration.ofHours(2)));
        var rows = notificationRows();
        assertThat(rows).extracting(row -> ((Number) row.get("recipient_member_id")).longValue()).containsExactly(ADMIN, STAFF, MANAGER);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.get("kind")).isEqualTo("ANOMALY");
            assertThat(row.get("severity")).isEqualTo("WARNING");
            assertThat(row.get("title")).isEqualTo("결제 금액이 기준 이상인 출고 전 주문 1건을 새로 확인했습니다. 출고 전에 주문을 확인해 주세요.");
            assertThat(row.get("link_path")).isEqualTo("/admin/assistant/findings?type=HIGH_VALUE_ORDER");
            assertThat(row.get("source_type")).isEqualTo("ASSISTANT_HIGH_VALUE_ORDER");
            assertThat(((Number) row.get("source_id")).longValue()).as("출처 아이디는 주문 아이디가 아니다").isNotEqualTo(ORDER);
        });
        assertThat(push.batches).singleElement().satisfies(batch -> assertThat(batch).hasSize(3));
        assertThat(scanRow().get("incomplete_reason")).isNull();
        assertThat(output.getAll()).contains("assistant_finding_scan_recorded type=HIGH_VALUE_ORDER complete=true seen=1 alerts=3");
        assertNoOrderIdIn(output);

        // 다시 봐도 새로 알리지 않는다.
        clock.now = NOW.plus(Duration.ofMinutes(10));
        highValuesOnly().scan();

        assertThat(((Number) onlyFinding().get("observed_count")).intValue()).isEqualTo(2);
        assertThat(notificationRows()).hasSize(3);
        assertThat(push.batches).hasSize(1);
    }

    @Test
    void anOrderThatLeftTheSourceIsResolvedAndOneOutsideTheWindowExpires() {
        highValues.put(ORDER, NOW.minus(Duration.ofHours(2)));
        highValues.put(ORDER + 1, NOW.minus(Duration.ofDays(30)));
        highValuesOnly().scan();
        assertThat(findingStatuses()).containsExactly(Map.entry(ORDER, "OPEN"), Map.entry(ORDER + 1, "OPEN"));

        // ORDER 는 출고 · 취소돼 원천에서 빠지고, ORDER + 1 은 이틀이 지나 주문 생성 시각이 창 시작보다 이르다.
        highValues.leave(ORDER);
        clock.now = NOW.plus(Duration.ofDays(2));
        highValuesOnly().scan();

        assertThat(findingStatuses()).containsExactly(Map.entry(ORDER, "RESOLVED"), Map.entry(ORDER + 1, "EXPIRED"));
        assertThat(jdbc.queryForList("select resolved_at from operations.assistant_finding", Instant.class)).doesNotContainNull();
        assertThat(notificationRows()).hasSize(3);
    }

    /** 취소 접수가 거절되거나 부분 취소가 정리돼 출고 전 상태로 돌아온 주문 — 같은 결과 행이 다시 열리고 한 번 더 알린다. */
    @Test
    void anOrderThatReturnsToTheSourceReopensTheSameFindingAndAlertsAgain() {
        highValues.put(ORDER, NOW.minus(Duration.ofHours(2)));
        highValuesOnly().scan();
        highValues.leave(ORDER);
        clock.now = NOW.plus(Duration.ofMinutes(10));
        highValuesOnly().scan();
        assertThat(findingStatuses()).containsExactly(Map.entry(ORDER, "RESOLVED"));
        assertThat(notificationRows()).hasSize(3);

        highValues.put(ORDER, NOW.minus(Duration.ofHours(2)));
        clock.now = NOW.plus(Duration.ofMinutes(20));
        highValuesOnly().scan();

        assertThat(findingStatuses()).containsExactly(Map.entry(ORDER, "OPEN"));
        assertThat(notificationRows()).hasSize(6);
        assertThat(push.batches).hasSize(2);
    }

    @Test
    void reachingThePageLimitResolvesNothingAndTheNextCompleteScanDoes(CapturedOutput output) {
        var last = ORDER + 10_000;
        highValues.put(last, NOW.minus(Duration.ofHours(2)));
        highValuesOnly().scan();

        // 그 주문은 출고됐지만, 앞에 새 고액 주문 501건이 있어 순회가 10쪽에서 멈춘다.
        highValues.leave(last);
        LongStream.rangeClosed(1, 501).forEach(offset -> highValues.put(ORDER + offset, NOW.minus(Duration.ofHours(3))));
        clock.now = NOW.plus(Duration.ofMinutes(10));
        highValuesOnly().scan();

        assertThat(highValues.calls).hasSize(1 + 10);
        assertThat(highValues.calls.getLast()[4]).isEqualTo(ORDER + 450);
        assertThat(scanRow().get("incomplete_reason")).isEqualTo("MAX_PAGES");
        assertThat(findingStatuses().get(last)).as("끝까지 읽지 못했으니 아무것도 해소하지 않는다").isEqualTo("OPEN");
        assertThat(notificationRows()).as("새로 연 500건은 요약 알림 하나(수신자마다)").hasSize(6);

        LongStream.rangeClosed(1, 501).forEach(offset -> highValues.leave(ORDER + offset));
        clock.now = NOW.plus(Duration.ofMinutes(20));
        highValuesOnly().scan();

        assertThat(scanRow().get("incomplete_reason")).isNull();
        assertThat(findingStatuses().values()).hasSize(501).containsOnly("RESOLVED");
        assertNoOrderIdIn(output);
    }

    @Test
    void aSourceFailureLeavesTheFindingsUntouchedWhileTheReturnScanStillRunsAndAlerts(CapturedOutput output) {
        highValues.put(ORDER, NOW.minus(Duration.ofHours(2)));
        returnsAndHighValues().scan();
        var before = onlyFinding();
        assertThat(notificationRows()).hasSize(3);

        highValues.failing = true;
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(50)), null);
        clock.now = NOW.plus(Duration.ofMinutes(10));
        returnsAndHighValues().scan();

        assertThat(jdbc.queryForMap("select * from operations.assistant_finding where type = 'HIGH_VALUE_ORDER'")).isEqualTo(before);
        assertThat(scanRows()).containsExactly(Map.entry("HIGH_VALUE_ORDER", "SOURCE_UNAVAILABLE"), Map.entry("UNRESOLVED_RETURN", "-"));
        assertThat(notificationRows()).hasSize(6);
        assertThat(output.getAll()).contains("assistant_finding_scan_failed type=HIGH_VALUE_ORDER reason=source source_reason=UNAVAILABLE pages=0");
        assertNoOrderIdIn(output);
    }

    @Test
    void theOffFlagRunsNoHighValueScan() {
        highValues.put(ORDER, NOW.minus(Duration.ofHours(2)));

        // 컨텍스트의 Facade — 미출고만 켜져 있다.
        scan.scan();

        assertThat(highValues.calls).isEmpty();
        assertThat(scanRows()).containsOnlyKeys("OVERDUE_FULFILLMENT");
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding", Long.class)).isZero();
    }

    @Test
    void theSourceIsNeverReadInsideATransaction() {
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            highValueOrderSource.readCandidates(NOW.minus(Duration.ofDays(1)), NOW.minus(Duration.ofMinutes(1)), 1L, 1L, 0L, 50)))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(highValues.calls).isEmpty();
    }

    private AssistantFindingScanSchedulerUseCase highValuesOnly() {
        return facade(null);
    }

    private AssistantFindingScanSchedulerUseCase returnsAndHighValues() {
        return facade(new UnresolvedReturn(true, null, null, null, null, null, null));
    }

    /** 설정을 바꾼 Facade. 안의 Processor 는 컨텍스트의 프록시라 트랜잭션 전파(MANDATORY · NEVER)가 그대로 걸린다. */
    private AssistantFindingScanSchedulerUseCase facade(UnresolvedReturn returnSettings) {
        var properties = new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null), null, returnSettings, null, null,
            new HighValueOrder(true, null, null, null, null), null, null);
        return new AssistantFindingScanSchedulerFacade(scans, new OverdueFulfillmentFindingProcessor(properties, clock),
            new UnresolvedReturnFindingProcessor(properties, clock), states, new AssistantFindingTypePolicy(properties), evidence, returnSource,
            new PaymentUnknownStuckFindingProcessor(properties, clock), paymentSource, new RepeatedCancellationFindingProcessor(properties, clock), cancellationSource,
            new HighValueOrderFindingProcessor(properties, clock), highValueOrderSource,
            new SharedShippingAddressFindingProcessor(properties, clock), sharedAddressSource,
            new PaymentFailureSpikeFindingProcessor(properties, clock), approvalOutcomeSource,
            recipientProcessor, adminRecipientProcessor, summaries, pushProcessor, transactionManager);
    }

    private static void assertNoOrderIdIn(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(Long.toString(ORDER)).doesNotContain(Long.toString(ORDER + 1));
    }

    private Map<String, Object> onlyFinding() {
        var rows = jdbc.queryForList("select * from operations.assistant_finding");
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    /** 주문 아이디 → 상태. */
    private Map<Long, String> findingStatuses() {
        var result = new TreeMap<Long, String>();
        jdbc.queryForList("select source_id, status from operations.assistant_finding where type = 'HIGH_VALUE_ORDER'").forEach(row ->
            result.put(((Number) row.get("source_id")).longValue(), (String) row.get("status")));
        return result;
    }

    private List<Map<String, Object>> notificationRows() {
        return jdbc.queryForList("select * from operations.notification order by recipient_member_id, id");
    }

    private Map<String, Object> scanRow() {
        return jdbc.queryForMap("select * from operations.assistant_finding_scan where type = 'HIGH_VALUE_ORDER'");
    }

    /** 종류 → 미완 사유(없으면 "-"). */
    private Map<String, Object> scanRows() {
        var result = new TreeMap<String, Object>();
        jdbc.queryForList("select type, incomplete_reason from operations.assistant_finding_scan").forEach(row ->
            result.put((String) row.get("type"), row.get("incomplete_reason") == null ? "-" : row.get("incomplete_reason")));
        return result;
    }
}
