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
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingScanH2Test.FakeSharedAddresses;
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
import com.commercefoundry.global.properties.AssistantFindingProperties.SharedShippingAddress;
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
 * 같은 배송지 여러 계정 탐지 스캔의 실제 저장 결과 (#224). {@link AssistantFindingScanH2Test} 와 같은 JPA 조각 · 같은 설정을 쓰고,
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
class SharedShippingAddressScanH2Test {

    static final Instant NOW = AssistantFindingScanH2Test.NOW;
    /** 주문 · 회원 아이디는 JS 안전 정수를 넘는 값으로 둔다 — 알림 제목 · 링크 · 로그에 새지 않았는지 문자열로 찾는다. */
    static final long ORDER = 9_007_199_254_745_993L;
    static final long MEMBER = 9_007_199_254_751_993L;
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
    @Autowired FakeSharedAddresses shared;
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
        shared.reset();
        recipients.reset(List.of(ADMIN, STAFF, MANAGER));
        push.batches.clear();
    }

    @Test
    void aSharedAddressOpensOneFindingOnItsRepresentativeOrderAndAlertsEveryOrderReader(CapturedOutput output) {
        share(ORDER, "home", NOW.minus(Duration.ofHours(2)));
        // 회원 한 명이 여러 번 쓴 배송지와 창 시작(관측 − 30일)보다 먼저 만든 주문들은 원천이 주지 않는다.
        shared.put(ORDER + 100, "alone", MEMBER, NOW.minus(Duration.ofHours(2)));
        shared.put(ORDER + 101, "alone", MEMBER, NOW.minus(Duration.ofHours(1)));
        share(ORDER + 200, "old", NOW.minus(Duration.ofDays(31)));

        sharedAddressesOnly().scan();

        assertThat(recipients.asked).containsExactly(AdminPermission.ORDER_READ);
        // 주문 생성 시각 창 [관측 − 30일, 관측 − 1분), 하한 3명, 커서 0, 한 번에 500묶음. 다른 원천은 부르지 않는다.
        assertThat(shared.calls).singleElement().satisfies(call -> assertThat(call).containsExactly(
            NOW.minus(Duration.ofDays(30)), NOW.minus(Duration.ofMinutes(1)), 3, 0L, 500));
        assertThat(orders.requests).isEmpty();
        assertThat(returns.requests).isEmpty();
        assertThat(payments.requests).isEmpty();
        assertThat(cancellations.calls).isEmpty();
        assertThat(highValues.calls).isEmpty();
        var finding = onlyFinding();
        assertThat(finding.get("type")).isEqualTo("SHARED_SHIPPING_ADDRESS");
        assertThat(finding.get("status")).isEqualTo("OPEN");
        assertThat(((Number) finding.get("source_id")).longValue()).isEqualTo(ORDER);
        assertThat(((Number) finding.get("stage")).intValue()).isEqualTo(1);
        assertThat(finding.get("severity")).isEqualTo("WARNING");
        assertThat(((Number) finding.get("alerted_stage")).intValue()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select occurred_at from operations.assistant_finding", Instant.class)).as("묶음의 마지막 주문 시각")
            .isEqualTo(NOW.minus(Duration.ofHours(2)).plusSeconds(2));
        var rows = notificationRows();
        assertThat(rows).extracting(row -> ((Number) row.get("recipient_member_id")).longValue()).containsExactly(ADMIN, STAFF, MANAGER);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.get("kind")).isEqualTo("ANOMALY");
            assertThat(row.get("severity")).isEqualTo("WARNING");
            assertThat(row.get("title")).isEqualTo("최근 30일 동안 계정 3개 이상이 함께 쓴 배송지 1곳을 새로 확인했습니다. 주문을 확인해 주세요.");
            assertThat(row.get("link_path")).isEqualTo("/admin/assistant/findings?type=SHARED_SHIPPING_ADDRESS");
            assertThat(row.get("source_type")).isEqualTo("ASSISTANT_SHARED_ADDRESS");
            assertThat(((Number) row.get("source_id")).longValue()).as("출처 아이디는 주문 아이디가 아니다").isNotEqualTo(ORDER);
        });
        assertThat(push.batches).singleElement().satisfies(batch -> assertThat(batch).hasSize(3));
        assertThat(scanRow().get("incomplete_reason")).isNull();
        assertThat(output.getAll()).contains("assistant_finding_scan_recorded type=SHARED_SHIPPING_ADDRESS complete=true seen=1 alerts=3");

        // 같은 배송지에 새 주문이 붙어도 대표 주문이 그대로라 같은 결과다 — 새로 알리지 않고 마지막 주문 시각만 새로워진다.
        shared.put(ORDER + 300, "home", MEMBER + 9, NOW);
        clock.now = NOW.plus(Duration.ofMinutes(10));
        sharedAddressesOnly().scan();

        assertThat(((Number) onlyFinding().get("observed_count")).intValue()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select occurred_at from operations.assistant_finding", Instant.class)).isEqualTo(NOW);
        assertThat(notificationRows()).hasSize(3);
        assertThat(push.batches).hasSize(1);
        assertNoIdentifierIn(output);
    }

    @Test
    void aGroupBelowTheMinimumIsResolvedAndOneWhoseOrdersAllLeftTheWindowExpires() {
        share(ORDER, "home", NOW.minus(Duration.ofHours(2)));
        share(ORDER + 10, "old", NOW.minus(Duration.ofDays(29)));
        shared.put(ORDER + 20, "thinning", MEMBER, NOW.minus(Duration.ofDays(29)));
        shared.put(ORDER + 21, "thinning", MEMBER + 1, NOW.minus(Duration.ofDays(5)));
        shared.put(ORDER + 22, "thinning", MEMBER + 2, NOW.minus(Duration.ofDays(4)));
        sharedAddressesOnly().scan();
        assertThat(findingStatuses()).containsExactly(Map.entry(ORDER, "OPEN"), Map.entry(ORDER + 10, "OPEN"), Map.entry(ORDER + 20, "OPEN"));

        // home 은 한 회원의 주문이 취소 완료로 빠져 하한 아래가 되고, old 는 이틀이 지나 모든 주문이 창 시작보다 이르다.
        // thinning 은 첫 주문만 창 밖으로 나가 회원이 두 명 남는다 — 마지막 주문이 아직 창 안이라 만료가 아니라 해소다(문제가 풀렸다는 뜻이 아니다).
        shared.leave(ORDER + 2);
        clock.now = NOW.plus(Duration.ofDays(2));
        sharedAddressesOnly().scan();

        assertThat(findingStatuses()).containsExactly(Map.entry(ORDER, "RESOLVED"), Map.entry(ORDER + 10, "EXPIRED"), Map.entry(ORDER + 20, "RESOLVED"));
        assertThat(notificationRows()).hasSize(3);
    }

    /** 문서에 적은 한계 — 대표 주문이 창 밖으로 빠지면 다음 주문이 대표가 되어 이전 결과는 닫히고 새 결과로 다시 알린다. */
    @Test
    void whenTheRepresentativeOrderLeavesTheWindowTheNextOrderBecomesANewFinding() {
        shared.put(ORDER, "home", MEMBER, NOW.minus(Duration.ofDays(29)));
        shared.put(ORDER + 1, "home", MEMBER + 1, NOW.minus(Duration.ofDays(5)));
        shared.put(ORDER + 2, "home", MEMBER + 2, NOW.minus(Duration.ofDays(4)));
        shared.put(ORDER + 3, "home", MEMBER, NOW.minus(Duration.ofDays(3)));
        sharedAddressesOnly().scan();
        assertThat(findingStatuses()).containsExactly(Map.entry(ORDER, "OPEN"));

        clock.now = NOW.plus(Duration.ofDays(2));
        sharedAddressesOnly().scan();

        assertThat(findingStatuses()).containsExactly(Map.entry(ORDER, "RESOLVED"), Map.entry(ORDER + 1, "OPEN"));
        assertThat(notificationRows()).hasSize(6);
    }

    @Test
    void reachingThePageLimitResolvesNothingAndTheNextCompleteScanDoes(CapturedOutput output) {
        var last = ORDER + 100_000;
        share(last, "last", NOW.minus(Duration.ofHours(2)));
        share(ORDER + 5, "moving", NOW.minus(Duration.ofHours(2)));
        shared.put(ORDER + 8, "moving", MEMBER + 3, NOW.minus(Duration.ofHours(2)));
        sharedAddressesOnly().scan();

        // 그 배송지는 하한 아래가 됐지만, 앞에 새 묶음 501개가 있어 한 쪽(500묶음)을 읽고 멈춘다.
        shared.leave(last);
        // moving 은 대표 주문이 취소 완료로 빠져 다음 주문이 대표가 된다.
        shared.leave(ORDER + 5);
        LongStream.rangeClosed(1, 501).forEach(index -> share(ORDER + index * 10, "place-" + index, NOW.minus(Duration.ofHours(3))));
        clock.now = NOW.plus(Duration.ofMinutes(10));
        sharedAddressesOnly().scan();

        assertThat(shared.calls).as("스캔마다 한 번만 부른다").hasSize(2).allSatisfy(call -> assertThat(call[3]).isEqualTo(0L));
        assertThat(scanRow().get("incomplete_reason")).isEqualTo("MAX_PAGES");
        assertThat(findingStatuses().get(last)).as("끝까지 읽지 못했으니 아무것도 해소하지 않는다").isEqualTo("OPEN");
        assertThat(findingStatuses()).as("문서에 적은 한계 — 잘린 스캔 동안 같은 배송지가 이전 대표와 새 대표로 두 번 보인다")
            .containsEntry(ORDER + 5, "OPEN").containsEntry(ORDER + 6, "OPEN");
        assertThat(notificationRows()).as("새로 연 500건은 요약 알림 하나(수신자마다)").hasSize(6);

        LongStream.rangeClosed(1, 501).forEach(index -> shared.leave(ORDER + index * 10));
        clock.now = NOW.plus(Duration.ofMinutes(20));
        sharedAddressesOnly().scan();

        assertThat(scanRow().get("incomplete_reason")).isNull();
        var statuses = findingStatuses();
        assertThat(statuses.remove(ORDER + 6)).as("새 대표의 결과만 남는다").isEqualTo("OPEN");
        assertThat(statuses.values()).hasSize(501).containsOnly("RESOLVED");
        assertNoIdentifierIn(output);
    }

    @Test
    void aSourceFailureLeavesTheFindingsUntouchedWhileTheReturnScanStillRunsAndAlerts(CapturedOutput output) {
        share(ORDER, "home", NOW.minus(Duration.ofHours(2)));
        returnsAndSharedAddresses().scan();
        var before = onlyFinding();
        assertThat(notificationRows()).hasSize(3);

        shared.failing = true;
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(50)), null);
        clock.now = NOW.plus(Duration.ofMinutes(10));
        returnsAndSharedAddresses().scan();

        assertThat(jdbc.queryForMap("select * from operations.assistant_finding where type = 'SHARED_SHIPPING_ADDRESS'")).isEqualTo(before);
        assertThat(scanRows()).containsExactly(Map.entry("SHARED_SHIPPING_ADDRESS", "SOURCE_UNAVAILABLE"), Map.entry("UNRESOLVED_RETURN", "-"));
        assertThat(notificationRows()).hasSize(6);
        assertThat(output.getAll()).contains("assistant_finding_scan_failed type=SHARED_SHIPPING_ADDRESS reason=source source_reason=UNAVAILABLE pages=0");
        assertNoIdentifierIn(output);
    }

    @Test
    void theOffFlagRunsNoSharedAddressScan() {
        share(ORDER, "home", NOW.minus(Duration.ofHours(2)));

        // 컨텍스트의 Facade — 미출고만 켜져 있다.
        scan.scan();

        assertThat(shared.calls).isEmpty();
        assertThat(scanRows()).containsOnlyKeys("OVERDUE_FULFILLMENT");
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding", Long.class)).isZero();
    }

    @Test
    void theSourceIsNeverReadInsideATransaction() {
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status ->
            sharedAddressSource.readGroups(NOW.minus(Duration.ofDays(1)), NOW.minus(Duration.ofMinutes(1)), 3, 0L, 500)))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(shared.calls).isEmpty();
    }

    /** 회원 셋이 한 배송지로 1초씩 떨어져 주문했다 — 주문 아이디는 {@code firstOrderId} 부터 셋, 마지막 주문 시각은 {@code orderedAt} + 2초. */
    private void share(long firstOrderId, String place, Instant orderedAt) {
        for (int index = 0; index < 3; index++) {
            shared.put(firstOrderId + index, place, MEMBER + index, orderedAt.plusSeconds(index));
        }
    }

    private AssistantFindingScanSchedulerUseCase sharedAddressesOnly() {
        return facade(null);
    }

    private AssistantFindingScanSchedulerUseCase returnsAndSharedAddresses() {
        return facade(new UnresolvedReturn(true, null, null, null, null, null, null));
    }

    /** 설정을 바꾼 Facade. 안의 Processor 는 컨텍스트의 프록시라 트랜잭션 전파(MANDATORY · NEVER)가 그대로 걸린다. */
    private AssistantFindingScanSchedulerUseCase facade(UnresolvedReturn returnSettings) {
        var properties = new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null), null, returnSettings, null, null, null,
            new SharedShippingAddress(true, null, null, null), null);
        return new AssistantFindingScanSchedulerFacade(scans, new OverdueFulfillmentFindingProcessor(properties, clock),
            new UnresolvedReturnFindingProcessor(properties, clock), states, new AssistantFindingTypePolicy(properties), evidence, returnSource,
            new PaymentUnknownStuckFindingProcessor(properties, clock), paymentSource, new RepeatedCancellationFindingProcessor(properties, clock), cancellationSource,
            new HighValueOrderFindingProcessor(properties, clock), highValueOrderSource,
            new SharedShippingAddressFindingProcessor(properties, clock), sharedAddressSource,
            new PaymentFailureSpikeFindingProcessor(properties, clock), approvalOutcomeSource,
            recipientProcessor, adminRecipientProcessor, summaries, pushProcessor, transactionManager);
    }

    private static void assertNoIdentifierIn(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(Long.toString(ORDER)).doesNotContain(Long.toString(ORDER + 1)).doesNotContain(Long.toString(MEMBER));
    }

    private Map<String, Object> onlyFinding() {
        var rows = jdbc.queryForList("select * from operations.assistant_finding");
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    /** 대표 주문 아이디 → 상태. */
    private Map<Long, String> findingStatuses() {
        var result = new TreeMap<Long, String>();
        jdbc.queryForList("select source_id, status from operations.assistant_finding where type = 'SHARED_SHIPPING_ADDRESS'").forEach(row ->
            result.put(((Number) row.get("source_id")).longValue(), (String) row.get("status")));
        return result;
    }

    private List<Map<String, Object>> notificationRows() {
        return jdbc.queryForList("select * from operations.notification order by recipient_member_id, id");
    }

    private Map<String, Object> scanRow() {
        return jdbc.queryForMap("select * from operations.assistant_finding_scan where type = 'SHARED_SHIPPING_ADDRESS'");
    }

    /** 종류 → 미완 사유(없으면 "-"). */
    private Map<String, Object> scanRows() {
        var result = new TreeMap<String, Object>();
        jdbc.queryForList("select type, incomplete_reason from operations.assistant_finding_scan").forEach(row ->
            result.put((String) row.get("type"), row.get("incomplete_reason") == null ? "-" : row.get("incomplete_reason")));
        return result;
    }
}
