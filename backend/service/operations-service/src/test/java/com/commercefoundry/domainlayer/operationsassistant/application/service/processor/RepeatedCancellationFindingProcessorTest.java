package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.REPEATED_CANCELLATION;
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
import com.commercefoundry.domainlayer.operationsassistant.domain.model.RepeatedCancellationMember;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.RepeatedCancellationMemberPage;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/**
 * 반복 취소 회원 탐지 규칙 (#224 P3-2) — 창 · 하한 전달, 원천 회원 = 단계 1 WARNING, 완전 순회 · 쪽 상한(해소 없음), 하한 미만 거절,
 * 알림 내용(건수 · 창 · 하한만, 회원 아이디 없음) · 재알림 간격.
 */
class RepeatedCancellationFindingProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T03:00:00Z");
    /** 회원 아이디 — 알림 제목 · 링크에 없는지 문자열로 찾는다. */
    private static final long MEMBER = 9_007_199_254_740_993L;

    private static RepeatedCancellationFindingProcessor processor(Duration window, Integer minOrders, Duration reminder) {
        var properties = new AssistantFindingProperties(null, null, null, null,
            new AssistantFindingProperties.RepeatedCancellation(true, window, minOrders, reminder), null, null, null);
        return new RepeatedCancellationFindingProcessor(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static RepeatedCancellationFindingProcessor defaults() {
        return processor(null, null, null);
    }

    private static RepeatedCancellationMember member(long offset, long count, Duration ago) {
        return new RepeatedCancellationMember(MEMBER + offset, count, NOW.minus(ago));
    }

    private static RepeatedCancellationMemberPage page(boolean truncated, RepeatedCancellationMember... members) {
        return new RepeatedCancellationMemberPage(List.of(members), truncated);
    }

    private static AssistantFinding pending(long id) {
        var item = new AssistantFindingObservation.Item(MEMBER + id, NOW.minus(Duration.ofHours(3)), 1, AssistantFinding.Severity.WARNING);
        var opened = AssistantFinding.open(id, REPEATED_CANCELLATION, item, NOW);
        return new AssistantFinding(opened.id(), opened.type(), opened.sourceId(), opened.status(), opened.stage(), opened.severity(), null,
            opened.observedCount(), opened.occurredAt(), opened.firstDetectedAt(), opened.lastSeenAt(), null, 0L);
    }

    private static AssistantFindingRecordResult result(int openCount, Instant lastAlertAt, AssistantFinding... pending) {
        var scan = new AssistantFindingScan(REPEATED_CANCELLATION, NOW, NOW, null, lastAlertAt, 1L);
        return new AssistantFindingRecordResult(null, scan, pending.length, 0, 0, 0, 0, openCount, List.of(pending));
    }

    @Test
    void theWindowIsTheLastThirtyDaysOfRequestTimesEndingOneMinuteBeforeTheObservation() {
        var processor = defaults();
        var walk = processor.startWalk();

        assertThat(walk.type()).isEqualTo(REPEATED_CANCELLATION);
        assertThat(walk.observedAt()).isEqualTo(NOW);
        assertThat(walk.windowStart()).isEqualTo(NOW.minus(Duration.ofDays(30)));
        assertThat(walk.windowEnd()).isEqualTo(NOW.minus(Duration.ofMinutes(1)));
        assertThat(walk.pageSize()).isEqualTo(50);
        assertThat(walk.afterSourceId()).isZero();
        assertThat(processor.minOrders()).isEqualTo(3);
        assertThat(processor(Duration.ofDays(7), 5, null).minOrders()).isEqualTo(5);
        assertThat(processor(Duration.ofDays(7), 5, null).startWalk().windowStart()).isEqualTo(NOW.minus(Duration.ofDays(7)));
    }

    @Test
    void everyMemberFromTheSourceIsAStageOneWarningAtItsLastRequestTime() {
        var processor = defaults();
        var walk = processor.startWalk();

        assertThat(processor.accept(walk, page(false, member(0, 3, Duration.ofHours(2)), member(5, Long.MAX_VALUE, Duration.ofDays(29))))).isFalse();

        var observation = walk.observation();
        assertThat(observation.complete()).isTrue();
        assertThat(observation.coveredUntil()).isEqualTo(observation.windowEnd());
        assertThat(observation.items()).containsExactly(
            new AssistantFindingObservation.Item(MEMBER, NOW.minus(Duration.ofHours(2)), 1, AssistantFinding.Severity.WARNING),
            new AssistantFindingObservation.Item(MEMBER + 5, NOW.minus(Duration.ofDays(29)), 1, AssistantFinding.Severity.WARNING));
    }

    @Test
    void aWalkFollowsTheMemberKeysetAndStopsAtTenPagesWithoutResolvingAnything() {
        var processor = defaults();
        var walk = processor.startWalk();
        boolean more = true;
        long next = 1;
        int pages = 0;
        while (more) {
            var start = next;
            var members = LongStream.range(start, start + 50).mapToObj(id -> member(id, 3, Duration.ofDays(1))).toArray(RepeatedCancellationMember[]::new);
            assertThat(walk.afterSourceId()).isEqualTo(pages == 0 ? 0 : MEMBER + start - 1);
            more = processor.accept(walk, page(true, members));
            next = start + 50;
            pages++;
        }

        assertThat(pages).isEqualTo(10);
        var observation = walk.observation();
        assertThat(observation.incompleteReason()).isEqualTo(AssistantFindingSourceWalk.MAX_PAGES);
        assertThat(observation.coveredUntil()).isEqualTo(observation.windowStart());
        assertThat(observation.items()).hasSize(500);
    }

    @Test
    void aMemberBelowTheRequestedMinimumIsAContractViolation() {
        var processor = defaults();

        assertThatIllegalArgumentException().isThrownBy(() -> processor.accept(processor.startWalk(), page(false, member(0, 2, Duration.ofHours(1)))));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.accept(AssistantFindingKeysetWalk.start(UNRESOLVED_RETURN, NOW, Duration.ofMinutes(1),
            Duration.ofDays(1), 50, 10), page(false)));
        // 순서 · 창 위반은 순회가 거절한다.
        assertThatIllegalArgumentException().isThrownBy(() -> processor.accept(processor.startWalk(), page(false, member(0, 3, Duration.ofSeconds(30)))));
        assertThatIllegalArgumentException().isThrownBy(() -> processor.accept(processor.startWalk(), page(false, member(0, 3, Duration.ofDays(31)))));
    }

    @Test
    void theNewAlertCarriesOnlyCountsTheWindowAndTheMinimumAndLinksToTheCancellationClaims() {
        var alert = defaults().alert(result(2, null, pending(1), pending(2))).orElseThrow();

        assertThat(alert.kind()).isEqualTo(NotificationKind.ANOMALY);
        assertThat(alert.severity()).isEqualTo(NotificationSeverity.WARNING);
        assertThat(alert.title()).isEqualTo("최근 30일 동안 주문 3건 이상에 결제 후 취소를 접수한 회원 2명을 새로 확인했습니다. 취소 클레임을 확인해 주세요.");
        assertThat(alert.linkPath()).isEqualTo("/admin/claims?type=CANCELLATION");
        assertThat(alert.sourceType()).isEqualTo("ASSISTANT_REPEATED_CANCELLATION");
        assertThat(alert.title() + alert.linkPath()).doesNotContain(Long.toString(MEMBER + 1)).doesNotContain(Long.toString(MEMBER + 2));
        assertThat(alert.alerted()).hasSize(2);
        assertThat(processor(Duration.ofHours(36), 4, null).alert(result(1, null, pending(1))).orElseThrow().title())
            .startsWith("최근 36시간 동안 주문 4건 이상에");
    }

    @Test
    void remindersFollowTheSameRuleAsUnresolvedReturnsAndAreOffByDefault() {
        assertThat(defaults().alert(result(3, null))).isEmpty();
        assertThat(defaults().alert(AssistantFindingRecordResult.rejected(AssistantFindingRecordResult.Rejection.STALE_OBSERVATION, null))).isEmpty();

        var reminding = processor(null, null, Duration.ofHours(6));
        var due = reminding.alert(result(3, NOW.minus(Duration.ofHours(6)))).orElseThrow();
        assertThat(due.title()).isEqualTo("결제 후 취소를 반복 접수한 회원 3명이 아직 기준 이상입니다. 취소 클레임을 확인해 주세요.");
        assertThat(due.alerted()).isEmpty();
        assertThat(reminding.alert(result(3, NOW.minus(Duration.ofHours(5))))).isEmpty();
        assertThat(reminding.alert(result(0, null))).isEmpty();
    }

    @Test
    void theWindowTextUsesDaysHoursOrMinutes() {
        assertThat(RepeatedCancellationFindingProcessor.windowText(Duration.ofDays(31))).isEqualTo("31일");
        assertThat(RepeatedCancellationFindingProcessor.windowText(Duration.ofHours(30))).isEqualTo("30시간");
        assertThat(RepeatedCancellationFindingProcessor.windowText(Duration.ofMinutes(1_441))).isEqualTo("1441분");
    }

    @Test
    void theMemberValueHidesTheMemberIdFromItsText() {
        assertThat(member(0, 3, Duration.ofHours(1)).toString()).doesNotContain(Long.toString(MEMBER));
    }
}
