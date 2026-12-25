package com.commercefoundry.domainlayer.operationsassistant.application.service;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status.APPROVED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status.REFUNDED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status.REFUND_FAILED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status.REQUESTED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.UnresolvedReturnCandidate.Status.RESTORATION_FAILED;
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
import com.commercefoundry.global.properties.AssistantFindingProperties.OverdueFulfillment;
import com.commercefoundry.global.properties.AssistantFindingProperties.UnresolvedReturn;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 미처리 반품 탐지 스캔의 실제 저장 결과 (#224 P2). {@link AssistantFindingScanH2Test} 와 같은 JPA 조각 · 같은 설정(새 컨텍스트 조합 없음)을 쓰고,
 * 원격 원천(order 반품 · 미출고) · 수신자(auth) · 락 · SSE 전달만 합성이다. 컨텍스트의 Facade 는 반품 탐지가 꺼져 있어 꺼짐 확인에 쓰고,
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
class UnresolvedReturnScanH2Test {

    static final Instant NOW = AssistantFindingScanH2Test.NOW;
    /** 원천 아이디는 JS 안전 정수를 넘는 값으로 둔다 — 알림 제목 · 링크에 새지 않았는지 문자열로 찾는다. */
    static final long CLAIM = 9_007_199_254_740_993L;
    static final long ORDER = 9_007_199_254_741_993L;
    static final long ADMIN = 101L;
    static final long STAFF = 102L;
    static final long MANAGER = 103L;
    static final String NEW_TITLE_ONE = "접수 후 48시간 · 승인 후 24시간이 지나도록 끝나지 않은 반품 1건을 새로 확인했습니다. 반품 클레임을 확인해 주세요.";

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
        recipients.reset(List.of(ADMIN, STAFF, MANAGER));
        push.batches.clear();
    }

    @Test
    void aReturnRequestedOver48HoursAgoOpensOneFindingAndAlertsEveryOrderReader() {
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(49)), null);

        returnsOnly().scan();

        assertThat(recipients.asked).containsExactly(AdminPermission.ORDER_READ);
        // 접수 시각 창 [관측 − 1분 − 31일, 관측 − 1분) 을 한 쪽 50건으로 읽는다. 미출고 원천은 부르지 않는다.
        assertThat(returns.requests).singleElement().satisfies(window -> {
            assertThat(window[0]).isEqualTo(NOW.minus(Duration.ofMinutes(1)).minus(Duration.ofDays(31)));
            assertThat(window[1]).isEqualTo(NOW.minus(Duration.ofMinutes(1)));
        });
        assertThat(returns.limits).containsExactly(50);
        assertThat(orders.requests).isEmpty();
        var finding = onlyFinding();
        assertThat(finding.get("type")).isEqualTo("UNRESOLVED_RETURN");
        assertThat(finding.get("status")).isEqualTo("OPEN");
        assertThat(((Number) finding.get("source_id")).longValue()).isEqualTo(CLAIM);
        assertThat(((Number) finding.get("stage")).intValue()).isEqualTo(1);
        assertThat(finding.get("severity")).isEqualTo("WARNING");
        assertThat(((Number) finding.get("alerted_stage")).intValue()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select occurred_at from operations.assistant_finding", Instant.class)).isEqualTo(NOW.minus(Duration.ofHours(49)));
        var rows = notificationRows();
        assertThat(rows).extracting(row -> ((Number) row.get("recipient_member_id")).longValue()).containsExactly(ADMIN, STAFF, MANAGER);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.get("kind")).isEqualTo("ANOMALY");
            assertThat(row.get("severity")).isEqualTo("WARNING");
            assertThat(row.get("title")).isEqualTo(NEW_TITLE_ONE);
            assertThat(row.get("link_path")).isEqualTo("/admin/claims?type=RETURN");
            assertThat(row.get("source_type")).isEqualTo("ASSISTANT_UNRESOLVED_RETURN");
            assertThat((String) row.get("title") + row.get("link_path")).doesNotContain(Long.toString(CLAIM));
            assertThat(((Number) row.get("source_id")).longValue()).isNotEqualTo(CLAIM);
        });
        assertThat(push.batches).singleElement().satisfies(batch -> assertThat(batch).hasSize(3));
        assertThat(scanRow("UNRESOLVED_RETURN").get("incomplete_reason")).isNull();
        assertThat(scanRows()).containsOnlyKeys("UNRESOLVED_RETURN");
    }

    @Test
    void onlyReturnsPastTheirStatusThresholdBecomeFindingsAndTerminalFailuresAreImmediate() {
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(47)), null);
        returns.put(CLAIM + 1, APPROVED, NOW.minus(Duration.ofHours(30)), NOW.minus(Duration.ofHours(23)));
        returns.put(CLAIM + 2, REFUNDED, NOW.minus(Duration.ofHours(30)), NOW.minus(Duration.ofHours(25)));
        returns.put(CLAIM + 3, REFUND_FAILED, NOW.minus(Duration.ofHours(2)), NOW.minus(Duration.ofHours(1)));
        returns.put(CLAIM + 4, RESTORATION_FAILED, NOW.minus(Duration.ofMinutes(5)), NOW.minus(Duration.ofMinutes(4)));
        // 창 끝(관측 − 1분)보다 늦게 접수된 실패는 다음 스캔에서 본다 — 원천 컷오프가 원천 서버 시각을 넘지 않게 둔 여유다.
        returns.put(CLAIM + 5, REFUND_FAILED, NOW.minus(Duration.ofSeconds(30)), NOW.minus(Duration.ofSeconds(20)));

        returnsOnly().scan();

        assertThat(findingStages()).containsExactly(Map.entry(CLAIM + 2, "2:WARNING"), Map.entry(CLAIM + 3, "3:CRITICAL"), Map.entry(CLAIM + 4, "3:CRITICAL"));
        assertThat(notificationRows()).hasSize(3).allSatisfy(row -> {
            assertThat(row.get("severity")).isEqualTo("CRITICAL");
            assertThat(row.get("title")).isEqualTo("끝나지 않았거나 환불 · 재고 복원에 실패한 반품 3건(실패 2건)을 새로 확인했습니다. 반품 클레임을 확인해 주세요.");
        });
        assertThat(scanRow("UNRESOLVED_RETURN").get("incomplete_reason")).isNull();
    }

    @Test
    void aRerunSendsNothingNew() {
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(49)), null);
        returnsOnly().scan();
        clock.now = NOW.plus(Duration.ofMinutes(10));

        returnsOnly().scan();

        assertThat(notificationRows()).hasSize(3);
        assertThat(push.batches).hasSize(1);
        assertThat(((Number) onlyFinding().get("observed_count")).intValue()).isEqualTo(2);
    }

    @Test
    void aPendingRefundThatFailsIsAlertedAgainAsCritical() {
        returns.put(CLAIM, APPROVED, NOW.minus(Duration.ofHours(30)), NOW.minus(Duration.ofHours(25)));
        returnsOnly().scan();
        assertThat(notificationRows()).hasSize(3).allSatisfy(row -> assertThat(row.get("severity")).isEqualTo("WARNING"));
        assertThat(((Number) onlyFinding().get("alerted_stage")).intValue()).isEqualTo(2);

        returns.put(CLAIM, REFUND_FAILED, NOW.minus(Duration.ofHours(30)), NOW.minus(Duration.ofHours(25)));
        clock.now = NOW.plus(Duration.ofMinutes(10));
        returnsOnly().scan();

        var finding = onlyFinding();
        assertThat(finding.get("status")).isEqualTo("OPEN");
        assertThat(((Number) finding.get("stage")).intValue()).isEqualTo(3);
        assertThat(finding.get("severity")).isEqualTo("CRITICAL");
        assertThat(((Number) finding.get("alerted_stage")).intValue()).isEqualTo(3);
        var critical = notificationRows().stream().filter(row -> "CRITICAL".equals(row.get("severity"))).toList();
        assertThat(critical).hasSize(3).allSatisfy(row -> {
            assertThat(row.get("title")).isEqualTo("끝나지 않았거나 환불 · 재고 복원에 실패한 반품 1건(실패 1건)을 새로 확인했습니다. 반품 클레임을 확인해 주세요.");
            assertThat((String) row.get("title") + row.get("link_path")).doesNotContain(Long.toString(CLAIM));
        });
        assertThat(notificationRows()).hasSize(6);
        assertThat(push.batches).hasSize(2);
    }

    @Test
    void aReturnMissingFromACompleteScanIsResolvedWithoutAnotherAlert() {
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(49)), null);
        returnsOnly().scan();
        returns.remove(CLAIM);
        clock.now = NOW.plus(Duration.ofMinutes(10));

        returnsOnly().scan();

        assertThat(onlyFinding().get("status")).isEqualTo("RESOLVED");
        assertThat(onlyFinding().get("resolved_at")).isNotNull();
        assertThat(notificationRows()).hasSize(3);
    }

    @Test
    void pageSizeOneWalksNotYetDueReturnsAsCursorRowsAndStaysComplete() {
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(50)), null);
        returns.put(CLAIM + 1, REQUESTED, NOW.minus(Duration.ofHours(47)), null);
        returns.put(CLAIM + 2, REFUND_FAILED, NOW.minus(Duration.ofHours(10)), NOW.minus(Duration.ofHours(9)));

        facade(null, new UnresolvedReturn(true, null, null, null, 1, 20, null)).scan();

        assertThat(findingStages()).containsExactly(Map.entry(CLAIM, "1:WARNING"), Map.entry(CLAIM + 2, "3:CRITICAL"));
        assertThat(returns.limits).hasSize(5).containsOnly(1);
        assertThat(scanRow("UNRESOLVED_RETURN").get("incomplete_reason")).isNull();
        assertThat(notificationRows()).hasSize(3).allSatisfy(row -> assertThat((String) row.get("title")).contains("반품 2건(실패 1건)"));
    }

    @Test
    void aReturnSourceFailureLeavesReturnFindingsUntouchedWhileTheOverdueScanStillRuns() {
        orders.put(ORDER, NOW.minus(Duration.ofHours(49)));
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(49)), null);
        bothTypes().scan();
        var before = findingRow("UNRESOLVED_RETURN");
        assertThat(notificationRows()).hasSize(6);

        returns.failing = true;
        returns.remove(CLAIM);
        orders.put(ORDER + 1, NOW.minus(Duration.ofHours(50)));
        clock.now = NOW.plus(Duration.ofMinutes(10));
        bothTypes().scan();

        assertThat(findingRow("UNRESOLVED_RETURN")).isEqualTo(before);
        assertThat(scanRow("UNRESOLVED_RETURN").get("incomplete_reason")).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(scanRow("OVERDUE_FULFILLMENT").get("incomplete_reason")).isNull();
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding where type = 'OVERDUE_FULFILLMENT' and status = 'OPEN'",
            Long.class)).isEqualTo(2L);
        assertThat(notificationRows()).hasSize(9);
        assertThat(notificationRows().stream().filter(row -> "ASSISTANT_OVERDUE_FULFILLMENT".equals(row.get("source_type")))).hasSize(6);
    }

    @Test
    void theOffFlagRunsNoReturnScan() {
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(49)), null);

        // 컨텍스트의 Facade — 미출고만 켜져 있다.
        scan.scan();

        assertThat(returns.requests).isEmpty();
        assertThat(recipients.asked).containsExactly(AdminPermission.FULFILLMENT_READ);
        assertThat(scanRows()).containsOnlyKeys("OVERDUE_FULFILLMENT");
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding where type = 'UNRESOLVED_RETURN'", Long.class)).isZero();
    }

    @Test
    void theReturnSourceIsNeverReadInsideATransaction() {
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            returnSource.readCandidates(NOW.minus(Duration.ofDays(1)), NOW.minus(Duration.ofMinutes(1)), 50)))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(returns.requests).isEmpty();
    }

    private AssistantFindingScanSchedulerUseCase returnsOnly() {
        return facade(null, new UnresolvedReturn(true, null, null, null, null, null, null));
    }

    private AssistantFindingScanSchedulerUseCase bothTypes() {
        return facade(new OverdueFulfillment(true, null, null, null, null, null), new UnresolvedReturn(true, null, null, null, null, null, null));
    }

    /** 설정을 바꾼 Facade. 안의 Processor 는 컨텍스트의 프록시라 트랜잭션 전파(MANDATORY · NEVER)가 그대로 걸린다. */
    private AssistantFindingScanSchedulerUseCase facade(OverdueFulfillment overdueSettings, UnresolvedReturn returnSettings) {
        var properties = new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null), overdueSettings, returnSettings, null, null, null, null, null);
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

    private Map<String, Object> findingRow(String type) {
        return jdbc.queryForMap("select * from operations.assistant_finding where type = ?", type);
    }

    /** 원천 아이디 → "단계:심각도". */
    private Map<Long, String> findingStages() {
        var result = new TreeMap<Long, String>();
        jdbc.queryForList("select source_id, stage, severity from operations.assistant_finding where type = 'UNRESOLVED_RETURN'").forEach(row ->
            result.put(((Number) row.get("source_id")).longValue(), row.get("stage") + ":" + row.get("severity")));
        return result;
    }

    private List<Map<String, Object>> notificationRows() {
        return jdbc.queryForList("select * from operations.notification order by recipient_member_id, id");
    }

    private Map<String, Object> scanRow(String type) {
        return jdbc.queryForMap("select * from operations.assistant_finding_scan where type = ?", type);
    }

    private Map<String, Object> scanRows() {
        var result = new TreeMap<String, Object>();
        jdbc.queryForList("select type, incomplete_reason from operations.assistant_finding_scan").forEach(row ->
            result.put((String) row.get("type"), row.get("incomplete_reason")));
        return result;
    }
}
