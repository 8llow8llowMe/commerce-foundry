package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.fulfillmentevidence.domain.model.OverdueFulfillmentCandidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.domain.model.OverdueFulfillmentCandidatePage;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding.Severity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** 미출고 탐지 규칙 (#224 P1-3) — 원천 행 변환 · 알림 내용(건수만) · 재알림 간격. */
class OverdueFulfillmentFindingProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    private static final long ORDER_ID = 9_007_199_254_740_993L;

    private static OverdueFulfillmentFindingProcessor processor(Duration threshold, Duration reminder) {
        var properties = new AssistantFindingProperties(null,
            new AssistantFindingProperties.OverdueFulfillment(true, threshold, Duration.ofDays(31), 50, 10, reminder), null, null, null, null, null, null);
        return new OverdueFulfillmentFindingProcessor(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static AssistantFinding pending(long id, Severity severity) {
        var item = new AssistantFindingObservation.Item(ORDER_ID + id, NOW.minus(Duration.ofHours(49)), 1, severity);
        var opened = AssistantFinding.open(id, OVERDUE_FULFILLMENT, item, NOW);
        return new AssistantFinding(opened.id(), opened.type(), opened.sourceId(), opened.status(), opened.stage(), opened.severity(), null,
            opened.observedCount(), opened.occurredAt(), opened.firstDetectedAt(), opened.lastSeenAt(), null, 0L);
    }

    private static AssistantFindingRecordResult result(int openCount, Instant lastAlertAt, AssistantFinding... pending) {
        var scan = new AssistantFindingScan(OVERDUE_FULFILLMENT, NOW, NOW, null, lastAlertAt, 1L);
        return new AssistantFindingRecordResult(null, scan, pending.length, 0, 0, 0, 0, openCount, List.of(pending));
    }

    @Test
    void walkMapsEveryRawRowToAStageOneWarningAndCarriesTheRawCursor() {
        var processor = processor(Duration.ofHours(48), Duration.ZERO);
        var walk = processor.startWalk();
        var approvedAt = walk.windowEnd().minus(Duration.ofHours(1));
        var page = new OverdueFulfillmentCandidatePage(List.of(new OverdueFulfillmentCandidate(ORDER_ID, approvedAt)), approvedAt, false, true);

        assertThat(processor.accept(walk, page)).isFalse();

        var observation = walk.observation();
        assertThat(walk.windowEnd()).isEqualTo(NOW.minus(Duration.ofHours(48)));
        assertThat(observation.items()).containsExactly(new AssistantFindingObservation.Item(ORDER_ID, approvedAt, 1, Severity.WARNING));
        // 승인 근거 없는 주문 신호는 알림도 해소 판정도 막지 않는다(경고 로그만) — 완전 관측이다.
        assertThat(observation.incompleteReason()).isNull();
    }

    @Test
    void newFindingsAreAnnouncedByCountOnlyWithAFixedLink() {
        var first = pending(10L, Severity.WARNING);
        var second = pending(11L, Severity.WARNING);

        var alert = processor(Duration.ofHours(48), Duration.ZERO).alert(result(2, null, first, second)).orElseThrow();

        assertThat(alert.kind()).isEqualTo(NotificationKind.ANOMALY);
        assertThat(alert.severity()).isEqualTo(NotificationSeverity.WARNING);
        assertThat(alert.title()).isEqualTo("결제 후 48시간이 지나도록 출고되지 않은 주문 2건을 새로 확인했습니다. 상품 준비중 주문을 확인해 주세요.");
        assertThat(alert.linkPath()).isEqualTo("/admin/orders?status=PREPARING");
        assertThat(alert.sourceType()).isEqualTo("ASSISTANT_OVERDUE_FULFILLMENT");
        assertThat(alert.alerted()).containsExactly(first, second);
        assertThat(alert.title() + alert.linkPath()).doesNotContain(Long.toString(ORDER_ID + 10L), Long.toString(ORDER_ID + 11L));
        assertThat(processor(Duration.ofMinutes(90), Duration.ZERO).alert(result(1, null, first)).orElseThrow().title()).startsWith("결제 후 90분이");
    }

    @ParameterizedTest
    @EnumSource(Severity.class)
    void theHighestPendingSeverityBecomesTheNotificationSeverity(Severity severity) {
        var alert = processor(Duration.ofHours(48), Duration.ZERO).alert(result(2, null, pending(10L, Severity.INFO), pending(11L, severity))).orElseThrow();

        assertThat(alert.severity()).isEqualTo(NotificationSeverity.valueOf(severity.name()));
    }

    @Test
    void nothingIsSentForARejectedScanOrWhenNothingIsPendingAndRemindersAreOff() {
        var processor = processor(Duration.ofHours(48), Duration.ZERO);

        assertThat(processor.alert(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null))).isEmpty();
        assertThat(processor.alert(result(3, NOW.minus(Duration.ofDays(30))))).isEmpty();
    }

    @Test
    void remindersRepeatTheRemainingCountOnlyAfterTheInterval() {
        var processor = processor(Duration.ofHours(48), Duration.ofHours(6));

        assertThat(processor.alert(result(3, NOW.minus(Duration.ofHours(5))))).isEmpty();
        assertThat(processor.alert(result(0, NOW.minus(Duration.ofHours(7))))).isEmpty();
        var reminder = processor.alert(result(3, NOW.minus(Duration.ofHours(6)))).orElseThrow();
        assertThat(reminder.title()).isEqualTo("결제 후 48시간이 지나도록 출고되지 않은 주문 3건이 아직 남아 있습니다. 상품 준비중 주문을 확인해 주세요.");
        assertThat(reminder.alerted()).isEmpty();
        assertThat(reminder.linkPath()).isEqualTo("/admin/orders?status=PREPARING");
    }
}
