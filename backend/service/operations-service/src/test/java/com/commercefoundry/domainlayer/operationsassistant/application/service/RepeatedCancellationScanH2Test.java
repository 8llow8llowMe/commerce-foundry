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
import com.commercefoundry.global.properties.AssistantFindingProperties.RepeatedCancellation;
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
 * 반복 취소 회원 탐지 스캔의 실제 저장 결과 (#224 P3-2). {@link AssistantFindingScanH2Test} 와 같은 JPA 조각 · 같은 설정을 쓰고,
 * 원격 원천(order 반복 취소 · 반품 · 미출고 · payment) · 수신자(auth) · 락 · SSE 전달만 합성이다. 컨텍스트의 Facade 는 이 종류가 꺼져 있어 꺼짐 확인에 쓰고,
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
class RepeatedCancellationScanH2Test {

    static final Instant NOW = AssistantFindingScanH2Test.NOW;
    /** 회원 아이디는 JS 안전 정수를 넘는 값으로 둔다 — 알림 제목 · 링크 · 로그에 새지 않았는지 문자열로 찾는다. */
    static final long MEMBER = 9_007_199_254_743_993L;
    static final long ORDER = 9_007_199_254_744_993L;
    static final long CLAIM = 9_007_199_254_740_993L;
    static final long ADMIN = 101L;
    static final long STAFF = 102L;
    static final long MANAGER = 103L;
    static final String NEW_TITLE_ONE = "최근 30일 동안 주문 3건 이상에 결제 후 취소를 접수한 회원 1명을 새로 확인했습니다. 취소 클레임을 확인해 주세요.";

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
        recipients.reset(List.of(ADMIN, STAFF, MANAGER));
        push.batches.clear();
    }

    /** 회원이 서로 다른 주문 {@code count} 건에 취소를 접수했다 — 가장 늦은 접수가 {@code lastAgo} 전. */
    private void canceled(long memberId, int count, Duration lastAgo) {
        for (int index = 0; index < count; index++) {
            cancellations.request(memberId, ORDER + memberId % 1_000 * 100 + index, NOW.minus(lastAgo).minus(Duration.ofHours(index)));
        }
    }

    @Test
    void aMemberWithThreeCanceledOrdersOpensOneFindingAndAlertsEveryOrderReader(CapturedOutput output) {
        canceled(MEMBER, 3, Duration.ofHours(2));
        canceled(MEMBER + 1, 2, Duration.ofHours(2));
        // 창 시작(관측 − 30일)보다 이른 접수는 세지 않는다 — 두 건만 창 안이라 기준 아래다.
        canceled(MEMBER + 2, 2, Duration.ofDays(1));
        cancellations.request(MEMBER + 2, ORDER + 9_999, NOW.minus(Duration.ofDays(31)));

        cancellationsOnly().scan();

        assertThat(recipients.asked).containsExactly(AdminPermission.ORDER_READ);
        // 취소 접수 시각 창 [관측 − 30일, 관측 − 1분), 하한 3, 첫 쪽 커서 0, 50명. 다른 원천은 부르지 않는다.
        assertThat(cancellations.calls).singleElement().satisfies(call -> assertThat(call).containsExactly(
            NOW.minus(Duration.ofDays(30)), NOW.minus(Duration.ofMinutes(1)), 3, 0L, 50));
        assertThat(orders.requests).isEmpty();
        assertThat(returns.requests).isEmpty();
        assertThat(payments.requests).isEmpty();
        var finding = onlyFinding();
        assertThat(finding.get("type")).isEqualTo("REPEATED_CANCELLATION");
        assertThat(finding.get("status")).isEqualTo("OPEN");
        assertThat(((Number) finding.get("source_id")).longValue()).isEqualTo(MEMBER);
        assertThat(((Number) finding.get("stage")).intValue()).isEqualTo(1);
        assertThat(finding.get("severity")).isEqualTo("WARNING");
        assertThat(((Number) finding.get("alerted_stage")).intValue()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select occurred_at from operations.assistant_finding", Instant.class)).isEqualTo(NOW.minus(Duration.ofHours(2)));
        var rows = notificationRows();
        assertThat(rows).extracting(row -> ((Number) row.get("recipient_member_id")).longValue()).containsExactly(ADMIN, STAFF, MANAGER);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.get("kind")).isEqualTo("ANOMALY");
            assertThat(row.get("severity")).isEqualTo("WARNING");
            assertThat(row.get("title")).isEqualTo(NEW_TITLE_ONE);
            assertThat(row.get("link_path")).isEqualTo("/admin/claims?type=CANCELLATION");
            assertThat(row.get("source_type")).isEqualTo("ASSISTANT_REPEATED_CANCELLATION");
            assertThat((String) row.get("title") + row.get("link_path")).doesNotContain(Long.toString(MEMBER));
        });
        assertThat(push.batches).singleElement().satisfies(batch -> assertThat(batch).hasSize(3));
        assertThat(scanRow().get("incomplete_reason")).isNull();
        assertThat(output.getAll()).contains("assistant_finding_scan_recorded type=REPEATED_CANCELLATION complete=true seen=1 alerts=3");
        assertNoMemberIdIn(output);
    }

    @Test
    void aRerunSendsNothingNewAndMovesTheOccurredAtToTheLatestRequest() {
        canceled(MEMBER, 3, Duration.ofHours(2));
        cancellationsOnly().scan();
        cancellations.request(MEMBER, ORDER + 77, NOW.plus(Duration.ofMinutes(5)));
        clock.now = NOW.plus(Duration.ofMinutes(10));

        cancellationsOnly().scan();

        var finding = onlyFinding();
        assertThat(finding.get("status")).isEqualTo("OPEN");
        assertThat(((Number) finding.get("observed_count")).intValue()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select occurred_at from operations.assistant_finding", Instant.class)).isEqualTo(NOW.plus(Duration.ofMinutes(5)));
        assertThat(notificationRows()).hasSize(3);
        assertThat(push.batches).hasSize(1);
    }

    @Test
    void aMemberBelowTheMinimumOnACompleteScanIsResolvedAndOneOutsideTheWindowExpires() {
        canceled(MEMBER, 3, Duration.ofHours(2));
        canceled(MEMBER + 1, 3, Duration.ofDays(29));
        cancellationsOnly().scan();
        assertThat(findingStatuses()).containsExactly(Map.entry(MEMBER, "OPEN"), Map.entry(MEMBER + 1, "OPEN"));

        // MEMBER 는 취소 접수 하나가 철회돼(원천에서 빠짐) 기준 아래로, MEMBER + 1 은 이틀이 지나 마지막 접수가 창 시작보다 이르다.
        cancellations.forget(MEMBER);
        canceled(MEMBER, 2, Duration.ofHours(2));
        clock.now = NOW.plus(Duration.ofDays(2));
        cancellationsOnly().scan();

        assertThat(findingStatuses()).containsExactly(Map.entry(MEMBER, "RESOLVED"), Map.entry(MEMBER + 1, "EXPIRED"));
        assertThat(jdbc.queryForList("select resolved_at from operations.assistant_finding", Instant.class)).doesNotContainNull();
        assertThat(notificationRows()).hasSize(3);
        assertThat(scanRow().get("incomplete_reason")).isNull();
    }

    @Test
    void reachingThePageLimitResolvesNothingAndTheNextCompleteScanDoes(CapturedOutput output) {
        // 회원 아이디가 가장 큰 회원 — 10쪽(500명) 뒤에 있다.
        var last = MEMBER + 10_000;
        canceled(last, 3, Duration.ofHours(2));
        cancellationsOnly().scan();
        assertThat(findingStatuses()).containsExactly(Map.entry(last, "OPEN"));

        // 그 회원은 기준 아래로 내려갔지만, 앞에 500명이 새로 기준을 넘어 순회가 10쪽에서 멈춘다.
        cancellations.forget(last);
        LongStream.rangeClosed(1, 501).forEach(offset -> canceled(MEMBER + offset, 3, Duration.ofHours(3)));
        clock.now = NOW.plus(Duration.ofMinutes(10));
        cancellationsOnly().scan();

        assertThat(cancellations.calls).hasSize(1 + 10);
        assertThat(cancellations.calls.getLast()[3]).isEqualTo(MEMBER + 450);
        assertThat(scanRow().get("incomplete_reason")).isEqualTo("MAX_PAGES");
        assertThat(findingStatuses().get(last)).as("끝까지 읽지 못했으니 아무것도 해소하지 않는다").isEqualTo("OPEN");
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding where status = 'OPEN'", Long.class)).isEqualTo(501L);
        assertThat(output.getAll()).contains("assistant_finding_scan_incomplete type=REPEATED_CANCELLATION reason=MAX_PAGES");
        // 새로 연 500명은 요약 알림 하나(수신자마다)로 알린다.
        assertThat(notificationRows()).hasSize(6);

        // 앞의 회원들이 기준 아래로 내려가면 다음 완전 스캔이 모두 해소한다.
        LongStream.rangeClosed(1, 501).forEach(offset -> cancellations.forget(MEMBER + offset));
        clock.now = NOW.plus(Duration.ofMinutes(20));
        cancellationsOnly().scan();

        assertThat(scanRow().get("incomplete_reason")).isNull();
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding where status = 'OPEN'", Long.class)).isZero();
        assertThat(findingStatuses().get(last)).isEqualTo("RESOLVED");
        assertNoMemberIdIn(output);
    }

    @Test
    void aCancellationSourceFailureLeavesTheFindingsUntouchedWhileTheReturnScanStillRunsAndAlerts(CapturedOutput output) {
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(49)), null);
        canceled(MEMBER, 3, Duration.ofHours(2));
        returnsAndCancellations().scan();
        var before = jdbc.queryForMap("select * from operations.assistant_finding where type = 'REPEATED_CANCELLATION'");
        assertThat(notificationRows()).hasSize(6);

        cancellations.failing = true;
        cancellations.forget(MEMBER);
        returns.put(CLAIM + 1, REQUESTED, NOW.minus(Duration.ofHours(50)), null);
        clock.now = NOW.plus(Duration.ofMinutes(10));
        returnsAndCancellations().scan();

        assertThat(jdbc.queryForMap("select * from operations.assistant_finding where type = 'REPEATED_CANCELLATION'")).isEqualTo(before);
        assertThat(scanRows()).containsExactly(Map.entry("REPEATED_CANCELLATION", "SOURCE_UNAVAILABLE"), Map.entry("UNRESOLVED_RETURN", "-"));
        assertThat(notificationRows()).hasSize(9);
        assertThat(output.getAll()).contains("assistant_finding_scan_failed type=REPEATED_CANCELLATION reason=source source_reason=UNAVAILABLE pages=0");
        assertNoMemberIdIn(output);
    }

    @Test
    void theOffFlagRunsNoCancellationScan() {
        canceled(MEMBER, 3, Duration.ofHours(2));

        // 컨텍스트의 Facade — 미출고만 켜져 있다.
        scan.scan();

        assertThat(cancellations.calls).isEmpty();
        assertThat(recipients.asked).containsExactly(AdminPermission.FULFILLMENT_READ);
        assertThat(scanRows()).containsOnlyKeys("OVERDUE_FULFILLMENT");
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding where type = 'REPEATED_CANCELLATION'", Long.class)).isZero();
    }

    @Test
    void theCancellationSourceIsNeverReadInsideATransaction() {
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            cancellationSource.readMembers(NOW.minus(Duration.ofDays(1)), NOW.minus(Duration.ofMinutes(1)), 3, 0L, 50)))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(cancellations.calls).isEmpty();
    }

    private AssistantFindingScanSchedulerUseCase cancellationsOnly() {
        return facade(null, new RepeatedCancellation(true, null, null, null));
    }

    private AssistantFindingScanSchedulerUseCase returnsAndCancellations() {
        return facade(new UnresolvedReturn(true, null, null, null, null, null, null), new RepeatedCancellation(true, null, null, null));
    }

    /** 설정을 바꾼 Facade. 안의 Processor 는 컨텍스트의 프록시라 트랜잭션 전파(MANDATORY · NEVER)가 그대로 걸린다. */
    private AssistantFindingScanSchedulerUseCase facade(UnresolvedReturn returnSettings, RepeatedCancellation cancellationSettings) {
        var properties = new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null), null, returnSettings, null,
            cancellationSettings, null, null, null);
        return new AssistantFindingScanSchedulerFacade(scans, new OverdueFulfillmentFindingProcessor(properties, clock),
            new UnresolvedReturnFindingProcessor(properties, clock), states, new AssistantFindingTypePolicy(properties), evidence, returnSource,
            new PaymentUnknownStuckFindingProcessor(properties, clock), paymentSource, new RepeatedCancellationFindingProcessor(properties, clock), cancellationSource,
            new HighValueOrderFindingProcessor(properties, clock), highValueOrderSource,
            new SharedShippingAddressFindingProcessor(properties, clock), sharedAddressSource,
            new PaymentFailureSpikeFindingProcessor(properties, clock), approvalOutcomeSource,
            recipientProcessor, adminRecipientProcessor, summaries, pushProcessor, transactionManager);
    }

    private static void assertNoMemberIdIn(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(Long.toString(MEMBER)).doesNotContain(Long.toString(MEMBER + 1));
    }

    private Map<String, Object> onlyFinding() {
        var rows = jdbc.queryForList("select * from operations.assistant_finding");
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    /** 회원 아이디 → 상태. */
    private Map<Long, String> findingStatuses() {
        var result = new TreeMap<Long, String>();
        jdbc.queryForList("select source_id, status from operations.assistant_finding where type = 'REPEATED_CANCELLATION'").forEach(row ->
            result.put(((Number) row.get("source_id")).longValue(), (String) row.get("status")));
        return result;
    }

    private List<Map<String, Object>> notificationRows() {
        return jdbc.queryForList("select * from operations.notification order by recipient_member_id, id");
    }

    private Map<String, Object> scanRow() {
        return jdbc.queryForMap("select * from operations.assistant_finding_scan where type = 'REPEATED_CANCELLATION'");
    }

    /** 종류 → 미완 사유(없으면 "-"). */
    private Map<String, Object> scanRows() {
        var result = new TreeMap<String, Object>();
        jdbc.queryForList("select type, incomplete_reason from operations.assistant_finding_scan").forEach(row ->
            result.put((String) row.get("type"), row.get("incomplete_reason") == null ? "-" : row.get("incomplete_reason")));
        return result;
    }
}
