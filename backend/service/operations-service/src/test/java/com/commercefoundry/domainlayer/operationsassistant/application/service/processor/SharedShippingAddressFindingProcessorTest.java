package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.SHARED_SHIPPING_ADDRESS;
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
import com.commercefoundry.domainlayer.operationsassistant.domain.model.SharedShippingAddressGroup;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.SharedShippingAddressGroupPage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/**
 * 같은 배송지 묶음 탐지 규칙 (#224) — 창 · 하한 전달, 원천 회원 = 단계 1 WARNING, 완전 순회 · 쪽 상한(해소 없음), 하한 미만 거절,
 * 알림 내용(건수 · 창 · 하한만, 대표 주문 아이디 없음) · 재알림 간격.
 */
class SharedShippingAddressFindingProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    /** 대표 주문 아이디 — 알림 제목 · 링크에 없는지 문자열로 찾는다. */
    private static final long ORDER = 9_007_199_254_740_993L;

    private static SharedShippingAddressFindingProcessor processor(Duration window, Integer minMembers, Duration reminder) {
        var properties = new AssistantFindingProperties(null, null, null, null, null, null,
            new AssistantFindingProperties.SharedShippingAddress(true, window, minMembers, reminder), null);
        return new SharedShippingAddressFindingProcessor(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static SharedShippingAddressFindingProcessor defaults() {
        return processor(null, null, null);
    }

    private static SharedShippingAddressGroup group(long offset, long count, Duration ago) {
        return new SharedShippingAddressGroup(ORDER + offset, count, NOW.minus(ago));
    }

    private static SharedShippingAddressGroupPage page(boolean truncated, SharedShippingAddressGroup... groups) {
        return new SharedShippingAddressGroupPage(List.of(groups), truncated);
    }

    private static AssistantFinding pending(long id) {
        var item = new AssistantFindingObservation.Item(ORDER + id, NOW.minus(Duration.ofHours(3)), 1, AssistantFinding.Severity.WARNING);
        var opened = AssistantFinding.open(id, SHARED_SHIPPING_ADDRESS, item, NOW);
        return new AssistantFinding(opened.id(), opened.type(), opened.sourceId(), opened.status(), opened.stage(), opened.severity(), null,
            opened.observedCount(), opened.occurredAt(), opened.firstDetectedAt(), opened.lastSeenAt(), null, 0L);
    }

    private static AssistantFindingRecordResult result(int openCount, Instant lastAlertAt, AssistantFinding... pending) {
        var scan = new AssistantFindingScan(SHARED_SHIPPING_ADDRESS, NOW, NOW, null, lastAlertAt, 1L);
        return new AssistantFindingRecordResult(null, scan, pending.length, 0, 0, 0, 0, openCount, List.of(pending));
    }

    @Test
    void theWindowIsTheLastThirtyDaysOfOrderTimesEndingOneMinuteBeforeTheObservation() {
        var processor = defaults();
        var walk = processor.startWalk();

        assertThat(walk.type()).isEqualTo(SHARED_SHIPPING_ADDRESS);
        assertThat(walk.observedAt()).isEqualTo(NOW);
        assertThat(walk.windowStart()).isEqualTo(NOW.minus(Duration.ofDays(30)));
        assertThat(walk.windowEnd()).isEqualTo(NOW.minus(Duration.ofMinutes(1)));
        assertThat(walk.pageSize()).isEqualTo(500);
        assertThat(walk.afterSourceId()).isZero();
        assertThat(processor.minMembers()).isEqualTo(3);
        assertThat(processor(Duration.ofDays(7), 5, null).minMembers()).isEqualTo(5);
        assertThat(processor(Duration.ofDays(7), 5, null).startWalk().windowStart()).isEqualTo(NOW.minus(Duration.ofDays(7)));
    }

    @Test
    void everyGroupFromTheSourceIsAStageOneWarningAtItsLastOrderTime() {
        var processor = defaults();
        var walk = processor.startWalk();

        assertThat(processor.accept(walk, page(false, group(0, 3, Duration.ofHours(2)), group(5, Long.MAX_VALUE, Duration.ofDays(29))))).isFalse();

        var observation = walk.observation();
        assertThat(observation.complete()).isTrue();
        assertThat(observation.coveredUntil()).isEqualTo(observation.windowEnd());
        assertThat(observation.items()).containsExactly(
            new AssistantFindingObservation.Item(ORDER, NOW.minus(Duration.ofHours(2)), 1, AssistantFinding.Severity.WARNING),
            new AssistantFindingObservation.Item(ORDER + 5, NOW.minus(Duration.ofDays(29)), 1, AssistantFinding.Severity.WARNING));
    }

    /** 원천이 쪽마다 창 전체를 다시 묶으므로 한 번만 읽는다. 저장 트랜잭션 상한은 넘지 않는다. */
    @Test
    void aScanReadsOnePageOfFiveHundredAndATruncatedOneResolvesNothing() {
        assertThat(SharedShippingAddressFindingProcessor.PAGE_SIZE * SharedShippingAddressFindingProcessor.MAX_PAGES)
            .isLessThanOrEqualTo(AssistantFindingProperties.MAX_ITEMS_PER_SCAN);
        var processor = defaults();
        var walk = processor.startWalk();
        var groups = LongStream.range(0, 500).mapToObj(id -> group(id, 3, Duration.ofDays(1))).toArray(SharedShippingAddressGroup[]::new);

        assertThat(processor.accept(walk, page(true, groups))).as("더 있어도 다음 쪽을 읽지 않는다").isFalse();

        var observation = walk.observation();
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.MAX_PAGES);
        assertThat(observation.coveredUntil()).isEqualTo(observation.windowStart());
        assertThat(observation.items()).hasSize(500);

        // 정확히 500곳이고 더 없으면 끝까지 읽은 것이다.
        var full = processor.startWalk();
        assertThat(processor.accept(full, page(false, groups))).isFalse();
        assertThat(full.observation().complete()).isTrue();
    }

    @Test
    void aGroupBelowTheRequestedMinimumIsAContractViolation() {
        var processor = defaults();

        assertThatIllegalArgumentException().isThrownBy(() -> processor.accept(processor.startWalk(), page(false, group(0, 2, Duration.ofHours(1)))));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.accept(AssistantFindingKeysetWalk.start(UNRESOLVED_RETURN, NOW, Duration.ofMinutes(1),
            Duration.ofDays(1), 50, 10), page(false)));
        // 순서 · 창 위반은 순회가 거절한다.
        assertThatIllegalArgumentException().isThrownBy(() -> processor.accept(processor.startWalk(), page(false, group(0, 3, Duration.ofSeconds(30)))));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.accept(processor.startWalk(), page(false, group(0, 3, Duration.ofDays(31)))));
    }

    @Test
    void theNewAlertCarriesOnlyCountsTheWindowAndTheMinimumAndLinksToTheFindingList() {
        var alert = defaults().alert(result(2, null, pending(1), pending(2))).orElseThrow();

        assertThat(alert.kind()).isEqualTo(NotificationKind.ANOMALY);
        assertThat(alert.severity()).isEqualTo(NotificationSeverity.WARNING);
        assertThat(alert.title()).isEqualTo("최근 30일 동안 계정 3개 이상이 함께 쓴 배송지 2곳을 새로 확인했습니다. 주문을 확인해 주세요.");
        assertThat(alert.linkPath()).isEqualTo("/admin/assistant/findings?type=SHARED_SHIPPING_ADDRESS");
        assertThat(alert.sourceType()).isEqualTo("ASSISTANT_SHARED_ADDRESS").hasSizeLessThanOrEqualTo(32);
        assertThat(alert.title() + alert.linkPath()).doesNotContain(Long.toString(ORDER + 1)).doesNotContain(Long.toString(ORDER + 2));
        assertThat(alert.alerted()).hasSize(2);
        assertThat(processor(Duration.ofHours(36), 4, null).alert(result(1, null, pending(1))).orElseThrow().title())
            .startsWith("최근 36시간 동안 계정 4개 이상이");
    }

    @Test
    void remindersFollowTheCommonRuleAndAreOffByDefault() {
        assertThat(defaults().alert(result(3, null))).isEmpty();
        assertThat(defaults().alert(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null))).isEmpty();

        var reminding = processor(null, null, Duration.ofHours(6));
        var due = reminding.alert(result(3, NOW.minus(Duration.ofHours(6)))).orElseThrow();
        assertThat(due.title()).isEqualTo("여러 계정이 함께 쓰는 배송지 3곳이 아직 기준 이상입니다. 주문을 확인해 주세요.");
        assertThat(due.alerted()).isEmpty();
        assertThat(reminding.alert(result(3, NOW.minus(Duration.ofHours(5))))).isEmpty();
        assertThat(reminding.alert(result(0, null))).isEmpty();
    }

    @Test
    void theSourceValuesHideTheOrderIdFromTheirText() {
        assertThat(group(0, 3, Duration.ofHours(1)).toString()).doesNotContain(Long.toString(ORDER));
    }
}
