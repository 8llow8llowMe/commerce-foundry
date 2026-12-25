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
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingScanH2Test.FakeAdminRecipients;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantFindingScanH2Test.FakeApprovalOutcomes;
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
import com.commercefoundry.global.properties.AssistantFindingProperties.PaymentFailureSpike;
import com.commercefoundry.global.properties.AssistantFindingProperties.UnresolvedReturn;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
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
 * 결제 실패 급증 탐지 스캔의 실제 저장 결과 (#224). {@link AssistantFindingScanH2Test} 와 같은 JPA 조각 · 같은 설정을 쓰고,
 * 원격 원천(payment) · 수신자(auth) · 락 · SSE 전달만 합성이다. 급증이 끝나면 만료가 아니라 해소로 닫히는지, 재발하면 다시 알리는지를 고정한다.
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
class PaymentFailureSpikeScanH2Test {

    static final Instant NOW = AssistantFindingScanH2Test.NOW;
    /** 합성 주문 아이디 — 원천 대역 안에서만 쓴다. 로그 · 알림에 새지 않았는지 문자열로 찾는다. */
    static final long ORDER = 9_007_199_254_745_993L;
    static final long CLAIM = 9_007_199_254_740_993L;
    static final long ADMIN = 101L;
    static final long OWNER = 104L;
    static final String WON_TITLE = "최근 1시간 동안 원화 결제의 승인 실패가 기준(실패 주문 10건 · 실패율 50%) 이상입니다. 결제 목록을 확인해 주세요.";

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
    @Autowired FakeReturns returns;
    @Autowired FakeApprovalOutcomes outcomes;
    @Autowired FakeRecipients operators;
    @Autowired FakeAdminRecipients admins;
    @Autowired CapturingPush push;

    /** 다음 합성 주문 아이디 — 시험 하나 안에서 시도마다 다른 주문이다. */
    private long nextOrder = ORDER;

    @BeforeEach
    void reset() {
        jdbc.update("delete from operations.assistant_finding");
        jdbc.update("delete from operations.assistant_finding_scan");
        jdbc.update("delete from operations.notification");
        clock.now = NOW;
        returns.reset();
        outcomes.reset();
        operators.reset(List.of(ADMIN, 102L, 103L));
        admins.reset(List.of(ADMIN, OWNER));
        push.batches.clear();
    }

    @Test
    void aSpikeOpensAlertsAdminsOnceResolvesWhenItEndsAndReopensWithANewAlertWhenItComesBack(CapturedOutput output) {
        var lastFailedAt = attempts(CurrencyCode.KRW, false, 10, NOW.minus(Duration.ofMinutes(30)));
        attempts(CurrencyCode.KRW, true, 5, NOW.minus(Duration.ofMinutes(20)));
        spikesOnly().scan();

        // 수신자는 대표 관리자 조회로만 묻는다 — 운영자(매니저 · 스태프 포함) 조회는 부르지 않는다.
        assertThat(admins.asked).containsExactly(AdminPermission.SETTLEMENT_READ);
        assertThat(operators.asked).isEmpty();
        assertThat(outcomes.calls).containsExactly(List.of(NOW.minus(Duration.ofHours(1)), NOW.minus(Duration.ofMinutes(1))));
        var opened = finding(1L);
        assertThat(opened.get("status")).isEqualTo("OPEN");
        assertThat(opened.get("severity")).isEqualTo("WARNING");
        assertThat(((Number) opened.get("stage")).intValue()).isEqualTo(1);
        assertThat(((Number) opened.get("alerted_stage")).intValue()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select occurred_at from operations.assistant_finding", Instant.class)).as("마지막 실패 시도의 승인 요청 시작 시각")
            .isEqualTo(lastFailedAt);
        var rows = notificationRows();
        assertThat(rows).extracting(row -> ((Number) row.get("recipient_member_id")).longValue()).containsExactly(ADMIN, OWNER);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.get("kind")).isEqualTo("ANOMALY");
            assertThat(row.get("severity")).isEqualTo("WARNING");
            assertThat(row.get("title")).isEqualTo(WON_TITLE);
            assertThat(row.get("link_path")).isEqualTo("/admin/payments?status=FAILED");
            assertThat(row.get("source_type")).isEqualTo("ASSISTANT_PAYMENT_FAILURE_SPIKE");
        });
        assertThat(push.batches).singleElement().satisfies(batch -> assertThat(batch).hasSize(2));

        // 아직 이어지는 급증은 다시 알리지 않는다.
        clock.now = NOW.plus(Duration.ofMinutes(10));
        spikesOnly().scan();
        assertThat(((Number) finding(1L).get("observed_count")).intValue()).isEqualTo(2);
        assertThat(notificationRows()).hasSize(2);

        // 실패가 멎어 두 시간 뒤에는 마지막 실패가 집계 창(1시간)보다 한참 이르다 — 그래도 만료가 아니라 해소다.
        clock.now = NOW.plus(Duration.ofHours(2));
        spikesOnly().scan();
        assertThat(finding(1L).get("status")).isEqualTo("RESOLVED");
        assertThat(finding(1L).get("resolved_at")).isNotNull();
        assertThat(notificationRows()).hasSize(2);

        // 다시 급증하면 같은 행이 새 회차로 열려 다시 알린다.
        clock.now = NOW.plus(Duration.ofHours(5));
        attempts(CurrencyCode.KRW, false, 12, clock.now.minus(Duration.ofMinutes(10)));
        spikesOnly().scan();
        var reopened = finding(1L);
        assertThat(reopened.get("id")).isEqualTo(opened.get("id"));
        assertThat(reopened.get("status")).isEqualTo("OPEN");
        assertThat(((Number) reopened.get("observed_count")).intValue()).isEqualTo(1);
        assertThat(notificationRows()).hasSize(4);
        assertThat(push.batches).hasSize(2);
        assertThat(output.getAll()).contains("assistant_finding_scan_recorded type=PAYMENT_FAILURE_SPIKE complete=true seen=1 alerts=2")
            .doesNotContain(Long.toString(ORDER).substring(0, 13));
    }

    /** 기준 근처에서 10건 → 9건 → 10건으로 오르내려도 닫혔다 열리지 않아 한 번만 알린다. */
    @Test
    void aCountWaveringAroundTheMinimumAlertsOnlyOnce() {
        attempts(CurrencyCode.KRW, false, 1, NOW.minus(Duration.ofMinutes(55)));
        attempts(CurrencyCode.KRW, false, 9, NOW.minus(Duration.ofMinutes(20)));
        spikesOnly().scan();
        var opened = finding(1L);
        assertThat(notificationRows()).hasSize(2);

        // 가장 이른 실패가 창을 벗어나 9건
        clock.now = NOW.plus(Duration.ofMinutes(10));
        spikesOnly().scan();
        assertThat(finding(1L).get("status")).isEqualTo("OPEN");

        attempts(CurrencyCode.KRW, false, 1, NOW.plus(Duration.ofMinutes(15)));
        clock.now = NOW.plus(Duration.ofMinutes(20));
        spikesOnly().scan();

        var held = finding(1L);
        assertThat(held.get("status")).isEqualTo("OPEN");
        assertThat(held.get("first_detected_at")).as("같은 회차다").isEqualTo(opened.get("first_detected_at"));
        assertThat(((Number) held.get("observed_count")).intValue()).isEqualTo(3);
        assertThat(notificationRows()).hasSize(2);
        assertThat(push.batches).hasSize(1);
    }

    @Test
    void aSpikeIsHeldAtExactlyHalfTheCountResolvedBelowItAndAlertsAgainWhenItComesBack() {
        attempts(CurrencyCode.KRW, false, 5, NOW.minus(Duration.ofMinutes(58)));
        attempts(CurrencyCode.KRW, false, 1, NOW.minus(Duration.ofMinutes(45)));
        attempts(CurrencyCode.KRW, false, 4, NOW.minus(Duration.ofMinutes(20)));
        spikesOnly().scan();
        assertThat(finding(1L).get("status")).isEqualTo("OPEN");

        // 5건 — 딱 절반
        clock.now = NOW.plus(Duration.ofMinutes(10));
        spikesOnly().scan();
        assertThat(finding(1L).get("status")).isEqualTo("OPEN");

        // 4건 — 절반 미만
        clock.now = NOW.plus(Duration.ofMinutes(20));
        spikesOnly().scan();
        assertThat(finding(1L).get("status")).isEqualTo("RESOLVED");
        assertThat(notificationRows()).hasSize(2);

        // 닫힌 뒤에는 유지 구간(9건)으로는 열리지 않고, 여는 기준에 다시 이르러야 새 회차로 알린다.
        attempts(CurrencyCode.KRW, false, 5, NOW.plus(Duration.ofMinutes(22)));
        clock.now = NOW.plus(Duration.ofMinutes(25));
        spikesOnly().scan();
        assertThat(finding(1L).get("status")).isEqualTo("RESOLVED");
        attempts(CurrencyCode.KRW, false, 1, NOW.plus(Duration.ofMinutes(26)));
        clock.now = NOW.plus(Duration.ofMinutes(30));
        spikesOnly().scan();
        assertThat(finding(1L).get("status")).isEqualTo("OPEN");
        assertThat(notificationRows()).hasSize(4);
    }

    /** 실패가 계속 있어도 승인이 늘어 비율이 기준의 절반 아래로 내려가면 급증이 끝난 것이다. */
    @Test
    void aSpikeIsHeldAtExactlyHalfTheRateAndResolvedBelowIt() {
        attempts(CurrencyCode.KRW, false, 10, NOW.minus(Duration.ofMinutes(30)));
        spikesOnly().scan();
        assertThat(finding(1L).get("status")).isEqualTo("OPEN");

        // 10 ÷ 40 = 25%
        attempts(CurrencyCode.KRW, true, 30, NOW.minus(Duration.ofMinutes(5)));
        clock.now = NOW.plus(Duration.ofMinutes(10));
        spikesOnly().scan();
        assertThat(finding(1L).get("status")).isEqualTo("OPEN");

        attempts(CurrencyCode.KRW, true, 1, NOW.plus(Duration.ofMinutes(12)));
        clock.now = NOW.plus(Duration.ofMinutes(15));
        spikesOnly().scan();

        assertThat(finding(1L).get("status")).isEqualTo("RESOLVED");
        assertThat(notificationRows()).hasSize(2);
    }

    @Test
    void turningTheFlagOffLeavesAnOpenSpikeUntouched() {
        attempts(CurrencyCode.KRW, false, 10, NOW.minus(Duration.ofMinutes(30)));
        spikesOnly().scan();
        var before = finding(1L);

        clock.now = NOW.plus(Duration.ofHours(2));
        scan.scan();

        assertThat(finding(1L)).isEqualTo(before);
        assertThat(outcomes.calls).hasSize(1);
        assertThat(notificationRows()).hasSize(2);
    }

    @Test
    void currenciesOpenAndCloseIndependently() {
        // 원화 거래가 아무리 많아도 달러(해외 PayPal) 장애가 묻히지 않는다.
        attempts(CurrencyCode.KRW, true, 200, NOW.minus(Duration.ofMinutes(30)));
        attempts(CurrencyCode.USD, false, 10, NOW.minus(Duration.ofMinutes(30)));
        spikesOnly().scan();
        assertThat(statuses()).containsExactly(Map.entry(2L, "OPEN"));
        assertThat(notificationRows()).hasSize(2).allSatisfy(row -> assertThat((String) row.get("title")).contains("달러 결제").doesNotContain("원화"));

        // 달러는 멎고 원화가 급증한다.
        clock.now = NOW.plus(Duration.ofHours(2));
        attempts(CurrencyCode.KRW, false, 10, clock.now.minus(Duration.ofMinutes(10)));
        spikesOnly().scan();
        assertThat(statuses()).containsExactly(Map.entry(1L, "OPEN"), Map.entry(2L, "RESOLVED"));
        assertThat(notificationRows()).hasSize(4).filteredOn(row -> WON_TITLE.equals(row.get("title"))).hasSize(2);
    }

    @Test
    void anAdminRecipientFailureStoresTheFindingAndAlertsOnTheNextScan() {
        attempts(CurrencyCode.KRW, false, 10, NOW.minus(Duration.ofMinutes(30)));
        admins.failing = true;
        spikesOnly().scan();
        assertThat(finding(1L).get("status")).isEqualTo("OPEN");
        assertThat(finding(1L).get("alerted_stage")).isNull();
        assertThat(notificationRows()).isEmpty();

        admins.failing = false;
        clock.now = NOW.plus(Duration.ofMinutes(10));
        spikesOnly().scan();
        assertThat(((Number) finding(1L).get("alerted_stage")).intValue()).isEqualTo(1);
        assertThat(notificationRows()).hasSize(2);
    }

    @Test
    void aSourceFailureLeavesTheFindingUntouchedWhileTheReturnScanStillRunsAndAlerts(CapturedOutput output) {
        attempts(CurrencyCode.KRW, false, 10, NOW.minus(Duration.ofMinutes(30)));
        returnsAndSpikes().scan();
        var before = finding(1L);
        assertThat(notificationRows()).hasSize(2);

        // 원천 실패는 실패 0건이 아니다 — 급증이 끝난 것으로 닫지 않는다.
        outcomes.failing = true;
        returns.put(CLAIM, REQUESTED, NOW.minus(Duration.ofHours(50)), null);
        clock.now = NOW.plus(Duration.ofHours(2));
        returnsAndSpikes().scan();

        assertThat(finding(1L)).isEqualTo(before);
        assertThat(scanRows()).containsExactly(Map.entry("PAYMENT_FAILURE_SPIKE", "SOURCE_UNAVAILABLE"), Map.entry("UNRESOLVED_RETURN", "-"));
        assertThat(notificationRows()).as("미처리 반품은 운영자 셋에게 따로 나간다").hasSize(5);
        assertThat(output.getAll()).contains("assistant_finding_scan_failed type=PAYMENT_FAILURE_SPIKE reason=source source_reason=UNAVAILABLE");
    }

    @Test
    void theOffFlagRunsNoSpikeScan() {
        attempts(CurrencyCode.KRW, false, 10, NOW.minus(Duration.ofMinutes(30)));

        // 컨텍스트의 Facade — 미출고만 켜져 있다.
        scan.scan();

        assertThat(outcomes.calls).isEmpty();
        assertThat(admins.asked).isEmpty();
        assertThat(scanRows()).containsOnlyKeys("OVERDUE_FULFILLMENT");
        assertThat(jdbc.queryForObject("select count(*) from operations.assistant_finding", Long.class)).isZero();
    }

    @Test
    void theSourceAndTheAdminRecipientsAreNeverReadInsideATransaction() {
        var transaction = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() -> transaction.executeWithoutResult(status ->
            approvalOutcomeSource.readOutcomes(NOW.minus(Duration.ofHours(1)), NOW.minus(Duration.ofMinutes(1))))).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> adminRecipientProcessor.findRecipients(AdminPermission.SETTLEMENT_READ)))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(outcomes.calls).isEmpty();
        assertThat(admins.asked).isEmpty();
    }

    /** 서로 다른 주문 {@code count} 건의 승인 시도를 1초 간격으로 둔다. 마지막 시도의 요청 시작 시각을 돌려준다. */
    private Instant attempts(CurrencyCode currency, boolean approved, int count, Instant firstStartedAt) {
        for (int index = 0; index < count; index++) {
            outcomes.put(nextOrder++, currency, approved, firstStartedAt.plusSeconds(index));
        }
        return firstStartedAt.plusSeconds(count - 1L);
    }

    private AssistantFindingScanSchedulerUseCase spikesOnly() {
        return facade(null);
    }

    private AssistantFindingScanSchedulerUseCase returnsAndSpikes() {
        return facade(new UnresolvedReturn(true, null, null, null, null, null, null));
    }

    /** 설정을 바꾼 Facade. 안의 Processor 는 컨텍스트의 프록시라 트랜잭션 전파(MANDATORY · NEVER)가 그대로 걸린다. */
    private AssistantFindingScanSchedulerUseCase facade(UnresolvedReturn returnSettings) {
        var properties = new AssistantFindingProperties(new AssistantFindingProperties.Scan(true, null, null, null), null, returnSettings, null, null, null, null,
            new PaymentFailureSpike(true, null, null, null, null));
        return new AssistantFindingScanSchedulerFacade(scans, new OverdueFulfillmentFindingProcessor(properties, clock),
            new UnresolvedReturnFindingProcessor(properties, clock), states, new AssistantFindingTypePolicy(properties), evidence, returnSource,
            new PaymentUnknownStuckFindingProcessor(properties, clock), paymentSource, new RepeatedCancellationFindingProcessor(properties, clock), cancellationSource,
            new HighValueOrderFindingProcessor(properties, clock), highValueOrderSource,
            new SharedShippingAddressFindingProcessor(properties, clock), sharedAddressSource,
            new PaymentFailureSpikeFindingProcessor(properties, clock), approvalOutcomeSource,
            recipientProcessor, adminRecipientProcessor, summaries, pushProcessor, transactionManager);
    }

    private Map<String, Object> finding(long sourceId) {
        return jdbc.queryForMap("select * from operations.assistant_finding where type = 'PAYMENT_FAILURE_SPIKE' and source_id = ?", sourceId);
    }

    /** 통화 고정 원천 아이디 → 상태. */
    private Map<Long, String> statuses() {
        var result = new TreeMap<Long, String>();
        jdbc.queryForList("select source_id, status from operations.assistant_finding where type = 'PAYMENT_FAILURE_SPIKE'").forEach(row ->
            result.put(((Number) row.get("source_id")).longValue(), (String) row.get("status")));
        return result;
    }

    private List<Map<String, Object>> notificationRows() {
        return jdbc.queryForList("select * from operations.notification order by recipient_member_id, id");
    }

    /** 종류 → 미완 사유(없으면 "-"). */
    private Map<String, Object> scanRows() {
        var result = new TreeMap<String, Object>();
        jdbc.queryForList("select type, incomplete_reason from operations.assistant_finding_scan").forEach(row ->
            result.put((String) row.get("type"), row.get("incomplete_reason") == null ? "-" : row.get("incomplete_reason")));
        return result;
    }
}
