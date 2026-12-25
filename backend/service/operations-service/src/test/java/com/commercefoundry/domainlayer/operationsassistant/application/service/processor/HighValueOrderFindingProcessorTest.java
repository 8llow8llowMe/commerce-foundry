package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.HIGH_VALUE_ORDER;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.UNRESOLVED_RETURN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFinding;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingKeysetWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingObservation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingRecordResult;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingScan;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingSourceWalk;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidate;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidatePage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** 고액 주문 탐지 규칙 (#224) — 창 · 하한 전달, 원천 주문 = 단계 1 WARNING, 쪽 상한(해소 없음), 창 위반 거절, 알림 내용(건수만) · 재알림 간격. */
class HighValueOrderFindingProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    /** 주문 아이디 — 알림 제목 · 링크에 없는지 문자열로 찾는다. */
    private static final long ORDER = 9_007_199_254_740_993L;

    private static HighValueOrderFindingProcessor processor(Duration lookback, Long minKrwAmount, Long minUsdAmount, Duration reminder) {
        var properties = new AssistantFindingProperties(null, null, null, null, null,
            new AssistantFindingProperties.HighValueOrder(true, lookback, minKrwAmount, minUsdAmount, reminder), null, null);
        return new HighValueOrderFindingProcessor(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static HighValueOrderFindingProcessor defaults() {
        return processor(null, null, null, null);
    }

    private static HighValueOrderCandidate order(long offset, Duration ago) {
        return new HighValueOrderCandidate(ORDER + offset, NOW.minus(ago));
    }

    private static HighValueOrderCandidatePage page(boolean truncated, HighValueOrderCandidate... orders) {
        return new HighValueOrderCandidatePage(List.of(orders), truncated);
    }

    private static AssistantFinding pending(long id) {
        var item = new AssistantFindingObservation.Item(ORDER + id, NOW.minus(Duration.ofHours(3)), 1, AssistantFinding.Severity.WARNING);
        var opened = AssistantFinding.open(id, HIGH_VALUE_ORDER, item, NOW);
        return new AssistantFinding(opened.id(), opened.type(), opened.sourceId(), opened.status(), opened.stage(), opened.severity(), null,
            opened.observedCount(), opened.occurredAt(), opened.firstDetectedAt(), opened.lastSeenAt(), null, 0L);
    }

    private static AssistantFindingRecordResult result(int openCount, Instant lastAlertAt, AssistantFinding... pending) {
        var scan = new AssistantFindingScan(HIGH_VALUE_ORDER, NOW, NOW, null, lastAlertAt, 1L);
        return new AssistantFindingRecordResult(null, scan, pending.length, 0, 0, 0, 0, openCount, List.of(pending));
    }

    @Test
    void theWindowIsTheLastThirtyOneDaysOfOrderTimesEndingOneMinuteBeforeTheObservation() {
        var processor = defaults();
        var walk = processor.startWalk();

        assertThat(walk.type()).isEqualTo(HIGH_VALUE_ORDER);
        assertThat(walk.observedAt()).isEqualTo(NOW);
        assertThat(walk.windowStart()).isEqualTo(NOW.minus(Duration.ofDays(31)));
        assertThat(walk.windowEnd()).isEqualTo(NOW.minus(Duration.ofMinutes(1)));
        assertThat(walk.pageSize()).isEqualTo(50);
        assertThat(walk.afterSourceId()).isZero();
        assertThat(processor.minKrwAmount()).isEqualTo(1_000_000L);
        assertThat(processor.minUsdAmount()).isEqualTo(100_000L);

        var configured = processor(Duration.ofDays(7), 3L, 5L, null);
        assertThat(configured.minKrwAmount()).isEqualTo(3L);
        assertThat(configured.minUsdAmount()).isEqualTo(5L);
        assertThat(configured.startWalk().windowStart()).isEqualTo(NOW.minus(Duration.ofDays(7)));
    }

    @Test
    void everyOrderFromTheSourceIsAStageOneWarningAtItsOrderTime() {
        var processor = defaults();
        var walk = processor.startWalk();

        assertThat(processor.accept(walk, page(false, order(0, Duration.ofHours(2)), order(5, Duration.ofDays(30))))).isFalse();

        var observation = walk.observation();
        assertThat(observation.complete()).isTrue();
        assertThat(observation.items()).containsExactly(
            new AssistantFindingObservation.Item(ORDER, NOW.minus(Duration.ofHours(2)), 1, AssistantFinding.Severity.WARNING),
            new AssistantFindingObservation.Item(ORDER + 5, NOW.minus(Duration.ofDays(30)), 1, AssistantFinding.Severity.WARNING));
    }

    @Test
    void aWalkFollowsTheOrderKeysetAndStopsAtTenPagesWithoutResolvingAnything() {
        var processor = defaults();
        var walk = processor.startWalk();
        boolean more = true;
        int pages = 0;
        while (more) {
            long start = 1 + pages * 50L;
            assertThat(walk.afterSourceId()).isEqualTo(pages == 0 ? 0 : ORDER + start - 1);
            more = processor.accept(walk, page(true,
                LongStream.range(start, start + 50).mapToObj(id -> order(id, Duration.ofDays(1))).toArray(HighValueOrderCandidate[]::new)));
            pages++;
        }

        assertThat(pages).isEqualTo(10);
        var observation = walk.observation();
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.MAX_PAGES);
        assertThat(observation.coveredUntil()).isEqualTo(observation.windowStart());
        assertThat(observation.items()).hasSize(500);
    }

    @Test
    void anotherTypesWalkAndOrdersOutsideTheWindowAreRejected() {
        var processor = defaults();

        assertThatIllegalArgumentException().isThrownBy(() -> processor.accept(AssistantFindingKeysetWalk.start(UNRESOLVED_RETURN, NOW, Duration.ofMinutes(1),
            Duration.ofDays(1), 50, 10), page(false)));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.accept(processor.startWalk(), page(false, order(0, Duration.ofSeconds(30)))));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.accept(processor.startWalk(), page(false, order(0, Duration.ofDays(32)))));
    }

    @Test
    void theNewAlertCarriesOnlyTheCountAndLinksToTheFindingList() {
        var alert = processor(null, 7_654_321L, 87_654L, null).alert(result(2, null, pending(1), pending(2))).orElseThrow();

        assertThat(alert.kind()).isEqualTo(NotificationKind.ANOMALY);
        assertThat(alert.severity()).isEqualTo(NotificationSeverity.WARNING);
        // 기준 금액도 싣지 않는다 — 제목 전체를 그대로 비교한다.
        assertThat(alert.title()).isEqualTo("결제 금액이 기준 이상인 출고 전 주문 2건을 새로 확인했습니다. 출고 전에 주문을 확인해 주세요.");
        assertThat(alert.linkPath()).isEqualTo("/admin/assistant/findings?type=HIGH_VALUE_ORDER");
        assertThat(alert.sourceType()).isEqualTo("ASSISTANT_HIGH_VALUE_ORDER");
        assertThat(alert.alerted()).hasSize(2);
    }

    @Test
    void remindersFollowTheCommonRuleAndAreOffByDefault() {
        assertThat(defaults().alert(result(3, null))).isEmpty();
        assertThat(defaults().alert(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null))).isEmpty();

        var reminding = processor(null, null, null, Duration.ofHours(6));
        var due = reminding.alert(result(3, NOW.minus(Duration.ofHours(6)))).orElseThrow();
        assertThat(due.title()).isEqualTo("기준 금액 이상인 출고 전 주문 3건이 아직 남아 있습니다. 출고 전에 주문을 확인해 주세요.");
        assertThat(due.alerted()).isEmpty();
        assertThat(reminding.alert(result(3, NOW.minus(Duration.ofHours(5))))).isEmpty();
        assertThat(reminding.alert(result(0, null))).isEmpty();
    }

    @Test
    void theSourceValuesHideTheOrderIdFromTheirText() {
        assertThat(order(0, Duration.ofHours(1)).toString()).doesNotContain(Long.toString(ORDER));
        assertThat(page(false, order(0, Duration.ofHours(1))).toString()).doesNotContain(Long.toString(ORDER));
    }
}
