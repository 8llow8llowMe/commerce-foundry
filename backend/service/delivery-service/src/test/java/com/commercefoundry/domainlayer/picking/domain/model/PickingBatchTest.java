package com.commercefoundry.domainlayer.picking.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.picking.domain.model.PickingCheck.Failure;
import com.commercefoundry.domainlayer.picking.domain.model.PickingExclusion.Reason;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PickingBatchTest {

    /** 상품 옵션 10 을 2 + 3 줄로, 옵션 20 을 1 개 — 주문 안 합계는 {10=5, 20=1}. */
    private static PickingSnapshot order(long id) {
        return new PickingSnapshot(id, "PREPARING", "KR", List.of(
            new PickingSnapshot.Line(10, 2, false), new PickingSnapshot.Line(10, 3, false), new PickingSnapshot.Line(20, 1, false)));
    }

    private static final Instant CLOSED_AT = Instant.parse("2026-12-16T05:10:00.123456Z");

    private static PickingBatch batch(PickingSnapshot... orders) {
        List<PickingSnapshot> list = List.of(orders);
        return PickingBatch.create(1, PickingSelection.judge(list.stream().map(PickingSnapshot::orderId).toList(), list));
    }

    /** 저장소에서 읽은 묶음 모양 — 점유 · 닫은 시각을 직접 정한다(버전 3). */
    private static PickingBatch stored(List<PickingSnapshot> orders, List<PickingExclusion> exclusions, Set<Long> held, Instant closedAt) {
        return new PickingBatch(1, orders, exclusions, List.of(), held, closedAt, 3L);
    }

    @Nested
    @DisplayName("대상 판정")
    class Judge {

        @ParameterizedTest(name = "{0} · {1} · 제작 {2} · 항목 {3}개 → {4}")
        @MethodSource("com.commercefoundry.domainlayer.picking.domain.model.PickingBatchTest#exclusions")
        @DisplayName("대상이 아닌 주문은 업무 사유로 제외된다 — 상태 → 국가 → 항목 → 제작 순으로 하나만")
        void excludesWithReason(String status, String country, boolean customOrder, int lineCount, Reason reason) {
            List<PickingSnapshot.Line> lines = new ArrayList<>();
            for (int i = 0; i < lineCount; i++) {
                lines.add(new PickingSnapshot.Line(10 + i, 1, customOrder && i == lineCount - 1));
            }
            assertThat(new PickingSnapshot(7, status, country, lines).exclusionReason()).contains(reason);
        }

        @Test
        @DisplayName("상품 준비 중 · KR · 일반 상품 1줄 이상이면 대상이다")
        void eligible() {
            assertThat(order(1).exclusionReason()).isEmpty();
            assertThat(order(1).eligible()).isTrue();
        }

        @Test
        @DisplayName("요청했지만 응답에 없는 주문은 '찾을 수 없는 주문' 이고, 대상과 제외가 요청 순서대로 나뉜다")
        void splitsTargetsAndExclusions() {
            PickingSnapshot shipped = new PickingSnapshot(2, "SHIPPING", "KR", order(2).lines());
            PickingSnapshot empty = new PickingSnapshot(4, "PREPARING", "KR", List.of());

            PickingSelection selection = PickingSelection.judge(List.of(1L, 2L, 3L, 4L, 5L), List.of(empty, order(5), shipped, order(1)));

            assertThat(selection.targets()).extracting(PickingSnapshot::orderId).containsExactly(1L, 5L);
            assertThat(selection.exclusions()).containsExactly(
                new PickingExclusion(2, Reason.ALREADY_SHIPPED), new PickingExclusion(3, Reason.ORDER_NOT_FOUND), new PickingExclusion(4, Reason.NO_ORDER_ITEMS));
            assertThat(selection.hasTarget()).isTrue();
        }

        @Test
        @DisplayName("모두 제외되면 대상이 없고, 대상 없는 판정으로는 묶음을 만들 수 없다")
        void noTarget() {
            PickingSelection selection = PickingSelection.judge(List.of(1L, 2L),
                List.of(new PickingSnapshot(1, "PENDING_PAYMENT", "KR", order(1).lines())));

            assertThat(selection.hasTarget()).isFalse();
            assertThat(selection.exclusions()).extracting(PickingExclusion::reason).containsExactly(Reason.PAYMENT_PENDING, Reason.ORDER_NOT_FOUND);
            assertThatThrownBy(() -> PickingBatch.create(1, selection)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("요청 모양 — 1~20건 · 양수 · 중복 없음")
        void validatesRequest() {
            PickingSelection.validateRequest(LongStream.rangeClosed(1, 20).boxed().toList());
            assertThatThrownBy(() -> PickingSelection.validateRequest(List.of())).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> PickingSelection.validateRequest(null)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> PickingSelection.validateRequest(LongStream.rangeClosed(1, 21).boxed().toList()))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> PickingSelection.validateRequest(List.of(1L, 1L))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> PickingSelection.validateRequest(List.of(0L))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> PickingSelection.validateRequest(java.util.Arrays.asList(1L, null))).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("요청하지 않았거나 중복된 스냅숏은 계약 위반이다")
        void rejectsUnexpectedSnapshots() {
            assertThatThrownBy(() -> PickingSelection.judge(List.of(1L), List.of(order(2)))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> PickingSelection.judge(List.of(1L), List.of(order(1), order(1)))).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("대상 수량 합이 long 을 넘으면 ArithmeticException — 입력 목록을 바꿔도 스냅숏은 그대로다")
        void overflowAndImmutability() {
            List<PickingSnapshot.Line> lines = new ArrayList<>(List.of(new PickingSnapshot.Line(10, Long.MAX_VALUE, false)));
            PickingSnapshot huge = new PickingSnapshot(1, "PREPARING", "KR", lines);
            lines.clear();

            assertThat(huge.lines()).hasSize(1);
            assertThatThrownBy(() -> PickingSelection.judge(List.of(1L, 2L), List.of(huge, order(2)))).isInstanceOf(ArithmeticException.class);
            assertThatThrownBy(() -> new PickingSnapshot.Line(1, 0, false)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("다른 열린 묶음의 점유 (#742)")
    class Held {

        /** 대상 1 · 3 · 5(요청 순서), 상태 제외 2(취소). */
        private final PickingSelection selection = PickingSelection.judge(List.of(5L, 2L, 1L, 3L),
            List.of(order(1), new PickingSnapshot(2, "CANCELED", "KR", order(2).lines()), order(3), order(5)));

        @Test
        @DisplayName("점유 조회 키는 대상 주문만 요청 순서로 — 상태로 제외된 주문은 조회하지 않는다")
        void targetOrderIds() {
            assertThat(selection.targetOrderIds()).containsExactly(5L, 1L, 3L);
        }

        @Test
        @DisplayName("점유된 대상이 없으면 같은 판정을 그대로 돌려준다 — 대상이 아닌 아이디는 무시한다")
        void nothingHeldReturnsTheSameSelection() {
            assertThat(selection.excludingHeld(Set.of())).isSameAs(selection);
            assertThat(selection.excludingHeld(Set.of(2L, 99L))).as("상태로 제외된 주문 · 요청 밖 주문").isSameAs(selection);
        }

        @Test
        @DisplayName("일부가 점유됐으면 그 주문만 '다른 출고 묶음에 있음' 으로 기존 제외 뒤에 옮기고 나머지로 묶음을 만든다")
        void movesOnlyHeldTargets() {
            PickingSelection available = selection.excludingHeld(Set.of(3L, 5L, 2L));

            assertThat(available.targets()).extracting(PickingSnapshot::orderId).containsExactly(1L);
            assertThat(available.exclusions()).containsExactly(new PickingExclusion(2, Reason.CANCELED_OR_EXPIRED),
                new PickingExclusion(5, Reason.IN_ANOTHER_BATCH), new PickingExclusion(3, Reason.IN_ANOTHER_BATCH));
            assertThat(PickingBatch.create(1, available).pickingQuantities()).isEqualTo(Map.of(10L, 5L, 20L, 1L));
        }

        @Test
        @DisplayName("대상이 모두 점유됐으면 대상 없는 판정이다 — 묶음을 만들 수 없다")
        void allHeld() {
            PickingSelection available = selection.excludingHeld(Set.of(1L, 3L, 5L));

            assertThat(available.hasTarget()).isFalse();
            assertThat(available.exclusions()).extracting(PickingExclusion::reason)
                .containsExactly(Reason.CANCELED_OR_EXPIRED, Reason.IN_ANOTHER_BATCH, Reason.IN_ANOTHER_BATCH, Reason.IN_ANOTHER_BATCH);
            assertThatThrownBy(() -> PickingBatch.create(1, available)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("점유 사유는 주문 상태로 정해지지 않고 운영자 화면 이름은 '다른 출고 묶음에 있음' 이다")
        void reasonIsNotFromOrderStatus() {
            assertThat(Reason.IN_ANOTHER_BATCH.displayName()).isEqualTo("다른 출고 묶음에 있음");
            assertThat(Stream.of("PREPARING", "SHIPPING", "IN_ANOTHER_BATCH", "SOMETHING_NEW").map(Reason::ofOrderStatus))
                .noneMatch(reason -> reason.equals(Optional.of(Reason.IN_ANOTHER_BATCH)));
        }
    }

    static Stream<Arguments> exclusions() {
        return Stream.of(
            Arguments.of("PENDING_PAYMENT", "KR", false, 1, Reason.PAYMENT_PENDING),
            Arguments.of("EXPIRED", "KR", false, 1, Reason.CANCELED_OR_EXPIRED),
            Arguments.of("CANCEL_REQUESTED", "KR", false, 1, Reason.CANCELED_OR_EXPIRED),
            Arguments.of("CANCELED", "KR", false, 1, Reason.CANCELED_OR_EXPIRED),
            Arguments.of("SHIPPING", "KR", false, 1, Reason.ALREADY_SHIPPED),
            Arguments.of("DELIVERED", "KR", false, 1, Reason.ALREADY_SHIPPED),
            Arguments.of("PURCHASE_CONFIRMED", "KR", false, 1, Reason.ALREADY_SHIPPED),
            Arguments.of("RETURN_REQUESTED", "KR", false, 1, Reason.ALREADY_SHIPPED),
            Arguments.of("RETURNED", "KR", false, 1, Reason.ALREADY_SHIPPED),
            Arguments.of("PAID", "KR", false, 1, Reason.NOT_READY_TO_SHIP),
            Arguments.of("MAKING", "KR", true, 1, Reason.NOT_READY_TO_SHIP),
            Arguments.of("SOMETHING_NEW", "KR", false, 1, Reason.NOT_READY_TO_SHIP),
            Arguments.of("PREPARING", "US", false, 1, Reason.OVERSEAS_SHIPPING),
            Arguments.of("PREPARING", null, false, 1, Reason.OVERSEAS_SHIPPING),
            Arguments.of("PREPARING", "US", false, 0, Reason.OVERSEAS_SHIPPING),
            Arguments.of("PREPARING", "KR", false, 0, Reason.NO_ORDER_ITEMS),
            Arguments.of("PREPARING", "KR", true, 2, Reason.CUSTOM_ORDER_INCLUDED)
        );
    }

    @Nested
    @DisplayName("피킹 합계 · 묶음 불변식")
    class Totals {

        @Test
        @DisplayName("주문 안의 같은 옵션 줄과 여러 주문의 같은 옵션을 합친다 — 제외 주문은 합계에 들어가지 않는다")
        void aggregates() {
            PickingSnapshot other = new PickingSnapshot(300, "PREPARING", "KR", List.of(new PickingSnapshot.Line(30, 4, false)));
            PickingSelection selection = PickingSelection.judge(List.of(100L, 200L, 300L, 400L),
                List.of(order(100), order(200), other, new PickingSnapshot(400, "PREPARING", "JP", order(400).lines())));
            PickingBatch batch = PickingBatch.create(1, selection);

            assertThat(batch.orders().getFirst().quantities()).isEqualTo(Map.of(10L, 5L, 20L, 1L));
            assertThat(batch.pickingQuantities()).isEqualTo(Map.of(10L, 10L, 20L, 2L, 30L, 4L));
            assertThat(batch.totalQuantity()).isEqualTo(16);
            assertThat(batch.exclusions()).containsExactly(new PickingExclusion(400, Reason.OVERSEAS_SHIPPING));
            assertThat(batch.inspectionComplete()).isFalse();
            assertThat(batch.version()).isNull();
        }

        @Test
        @DisplayName("대상과 제외에 같은 주문이 있거나, 합쳐 20건을 넘거나, 대상에 부적격 주문이 있으면 묶음이 아니다")
        void invariants() {
            List<PickingExclusion> duplicate = List.of(new PickingExclusion(1, Reason.ORDER_NOT_FOUND));
            assertThatThrownBy(() -> stored(List.of(order(1)), duplicate, Set.of(), null)).isInstanceOf(IllegalArgumentException.class);
            List<PickingExclusion> twenty = LongStream.rangeClosed(2, 21).mapToObj(id -> new PickingExclusion(id, Reason.ORDER_NOT_FOUND)).toList();
            assertThatThrownBy(() -> stored(List.of(order(1)), twenty, Set.of(), null)).isInstanceOf(IllegalArgumentException.class);
            PickingSnapshot custom = new PickingSnapshot(1, "PREPARING", "KR", List.of(new PickingSnapshot.Line(1, 1, true)));
            assertThatThrownBy(() -> stored(List.of(custom), List.of(), Set.of(), null)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> stored(List.of(), List.of(), Set.of(), null)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("점유는 대상 주문의 부분집합이고, 닫힌 묶음은 점유가 없다 — 어기면 묶음이 아니다")
        void holdingInvariants() {
            List<PickingExclusion> excluded = List.of(new PickingExclusion(2, Reason.ORDER_NOT_FOUND));
            assertThatThrownBy(() -> stored(List.of(order(1)), excluded, Set.of(2L), null)).as("제외 주문의 점유").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> stored(List.of(order(1)), List.of(), Set.of(9L), null)).as("묶음 밖 주문의 점유").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> stored(List.of(order(1)), List.of(), Set.of(1L), CLOSED_AT)).as("닫힌 묶음의 점유")
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> stored(List.of(order(1)), List.of(), null, null)).isInstanceOf(NullPointerException.class);
            assertThat(stored(List.of(order(1), order(2)), List.of(), Set.of(2L), null).heldOrderIds()).as("밀린 레거시 대상 1").containsExactly(2L);
        }
    }

    @Nested
    @DisplayName("주문 점유와 닫기 (#742)")
    class Closure {

        private static final Map<Long, Long> EXACT = Map.of(10L, 5L, 20L, 1L);

        @Test
        @DisplayName("새 묶음은 대상 주문을 모두 점유한다 — 제외 주문 · 묶음 밖 주문은 점유하지 않는다")
        void createHoldsEveryTarget() {
            PickingBatch created = PickingBatch.create(1, PickingSelection.judge(List.of(100L, 200L, 300L), List.of(order(100), order(200))));

            assertThat(created.heldOrderIds()).containsExactlyInAnyOrder(100L, 200L);
            assertThat(created.closed()).isFalse();
            assertThat(created.closedAt()).isNull();
            assertThat(created.openOrderIdOf(100)).isEqualTo(100L);
            assertThat(created.openOrderIdOf(300)).as("제외 주문").isNull();
            assertThat(created.holds(999)).isFalse();
        }

        @Test
        @DisplayName("닫으면 닫은 시각을 남기고 점유를 모두 푼다 — 대상 · 제외 · 검수 이력 · 검수 완료 · 버전은 그대로다")
        void closeReleasesEveryHoldAndKeepsHistory() {
            PickingBatch open = stored(List.of(order(100), order(200)), List.of(new PickingExclusion(300, Reason.CANCELED_OR_EXPIRED)), Set.of(100L, 200L), null)
                .check(100, Map.of(10L, 1L)).check(100, EXACT);

            PickingBatch closed = open.close(CLOSED_AT);

            assertThat(closed.closed()).isTrue();
            assertThat(closed.closedAt()).isEqualTo(CLOSED_AT);
            assertThat(closed.heldOrderIds()).isEmpty();
            assertThat(closed.openOrderIdOf(100)).isNull();
            assertThat(closed.orders()).isEqualTo(open.orders());
            assertThat(closed.exclusions()).isEqualTo(open.exclusions());
            assertThat(closed.checks()).isEqualTo(open.checks());
            assertThat(closed.checked(100)).isTrue();
            assertThat(closed.inspectionComplete()).isFalse();
            assertThat(closed.version()).isEqualTo(open.version()).isEqualTo(3L);
            assertThat(closed.withVersion(4L).version()).isEqualTo(4L);
            assertThat(closed.withVersion(4L).closedAt()).isEqualTo(CLOSED_AT);
        }

        @Test
        @DisplayName("이미 닫힌 묶음은 다시 닫아도 자신이다 — 처음 닫은 시각을 바꾸지 않는다")
        void closingAgainReturnsTheSameBatch() {
            PickingBatch closed = batch(order(100)).close(CLOSED_AT);

            assertThat(closed.close(CLOSED_AT.plusSeconds(60))).isSameAs(closed);
            assertThatThrownBy(() -> batch(order(100)).close(null)).isInstanceOf(NullPointerException.class);
        }

        @Test
        @DisplayName("닫은 시각은 DB 정밀도(마이크로초)로 자른다")
        void closedAtIsTruncatedToMicroseconds() {
            assertThat(batch(order(100)).close(CLOSED_AT.plusNanos(789)).closedAt()).isEqualTo(CLOSED_AT);
        }

        @Test
        @DisplayName("닫기가 푼 주문은 대상 주문 전부다(밀린 대상 포함, 제외 주문 제외) — 열린 묶음은 푼 주문이 없다")
        void releasedOrderIdsAreEveryTargetOfAClosedBatch() {
            PickingBatch lagging = stored(List.of(order(100), order(200)), List.of(new PickingExclusion(300, Reason.CANCELED_OR_EXPIRED)), Set.of(100L), null);

            assertThat(lagging.close(CLOSED_AT).releasedOrderIds()).containsExactlyInAnyOrder(100L, 200L);
            assertThatThrownBy(lagging::releasedOrderIds).isInstanceOf(IllegalStateException.class);
        }

        @ParameterizedTest(name = "주문 {0}")
        @MethodSource("com.commercefoundry.domainlayer.picking.domain.model.PickingBatchTest#ordersOfAClosedBatch")
        @DisplayName("닫힌 묶음은 어느 주문이든 검수를 막는다 — 앞선 검수와 같은 수량의 재요청도 막고 기록하지 않는다")
        void closedBatchBlocksEveryCheck(long orderId, Map<Long, Long> quantities) {
            PickingBatch closed = PickingBatch.create(1, PickingSelection.judge(List.of(100L, 300L), List.of(order(100))))
                .check(100, Map.of(10L, 1L)).close(CLOSED_AT);

            assertBlocked(() -> closed.check(orderId, quantities), PickingCheckBlockedException.Reason.BATCH_CLOSED, orderId);
            assertBlocked(() -> closed.checkSubmission(orderId, new PickingCheckSubmission(quantities, Map.of("unknown", 1L))),
                PickingCheckBlockedException.Reason.BATCH_CLOSED, orderId);
            assertThat(closed.checks()).hasSize(1);
        }

        @Test
        @DisplayName("열린 묶음이 점유하지 않는 대상(밀린 레거시 행)은 검수를 막는다 — 재요청도 같고, 점유한 대상은 그대로 검수한다")
        void unheldTargetIsBlocked() {
            PickingBatch lagging = stored(List.of(order(100), order(200)), List.of(new PickingExclusion(300, Reason.ALREADY_SHIPPED)), Set.of(200L), null)
                .check(200, EXACT);
            PickingBatch withLegacyCheck = new PickingBatch(1, lagging.orders(), lagging.exclusions(),
                List.of(new PickingCheck(100, PickingCheck.key(EXACT), Failure.NONE)), Set.of(200L), null, 3L);

            assertBlocked(() -> lagging.check(100, EXACT), PickingCheckBlockedException.Reason.ORDER_NOT_HELD, 100);
            assertBlocked(() -> withLegacyCheck.check(100, EXACT), PickingCheckBlockedException.Reason.ORDER_NOT_HELD, 100);
            assertThat(lagging.checked(200)).isTrue();
            assertThat(lagging.inspectionComplete()).as("밀린 대상은 이 묶음에서 검수되지 않는다").isFalse();
            assertThat(lagging.check(300, EXACT).checks().getLast().failure()).as("제외 주문은 기존대로 기록").isEqualTo(Failure.ORDER_NOT_IN_BATCH);
            assertThat(lagging.check(999, EXACT).checks().getLast().failure()).as("묶음 밖 주문도 기존대로 기록").isEqualTo(Failure.ORDER_NOT_IN_BATCH);
        }

        @Test
        @DisplayName("요청 모양 검사(주문 아이디 · 수량)가 닫힘 · 점유보다 먼저다")
        void malformedInputComesFirst() {
            PickingBatch closed = batch(order(100)).close(CLOSED_AT);
            PickingBatch lagging = stored(List.of(order(100), order(200)), List.of(), Set.of(200L), null);

            assertThatThrownBy(() -> closed.check(0, EXACT)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> closed.check(100, null)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> lagging.check(100, null)).isInstanceOf(IllegalArgumentException.class);
            assertThat(new PickingCheckBlockedException(1, 100, PickingCheckBlockedException.Reason.BATCH_CLOSED))
                .isNotInstanceOf(IllegalArgumentException.class);
        }

        private static void assertBlocked(ThrowingCallable call, PickingCheckBlockedException.Reason reason, long orderId) {
            assertThatThrownBy(call).isInstanceOfSatisfying(PickingCheckBlockedException.class, blocked -> {
                assertThat(blocked.reason()).isEqualTo(reason);
                assertThat(blocked.batchId()).isEqualTo(1L);
                assertThat(blocked.orderId()).isEqualTo(orderId);
            });
        }
    }

    static Stream<Arguments> ordersOfAClosedBatch() {
        return Stream.of(
            Arguments.of(100L, Map.of(10L, 5L, 20L, 1L)),
            Arguments.of(100L, Map.of(10L, 1L)),
            Arguments.of(300L, Map.of(10L, 5L)),
            Arguments.of(999L, Map.of(10L, 5L)));
    }

    @Nested
    @DisplayName("포장 검수")
    class Check {

        @ParameterizedTest(name = "{0} {1} → {2}")
        @MethodSource("com.commercefoundry.domainlayer.picking.domain.model.PickingBatchTest#failedChecks")
        @DisplayName("실패도 기록하고 검수 완료가 되지 않는다 — 같은 수량 재요청은 기록을 더하지 않는다")
        void recordsFailure(long orderId, Map<Long, Long> quantities, Failure failure) {
            PickingBatch checked = batch(order(100)).check(orderId, quantities);

            assertThat(checked.checks()).singleElement().extracting(PickingCheck::failure).isEqualTo(failure);
            assertThat(checked.inspectionComplete()).isFalse();
            assertThat(checked.check(orderId, quantities)).isSameAs(checked);
        }

        @Test
        @DisplayName("제외된 주문을 검수하면 '묶음에 없는 주문' 실패다")
        void excludedOrderIsNotInBatch() {
            PickingBatch withExclusion = PickingBatch.create(1, PickingSelection.judge(List.of(100L, 200L), List.of(order(100))));

            assertThat(withExclusion.check(200, Map.of(10L, 5L, 20L, 1L)).checks().getLast().failure()).isEqualTo(Failure.ORDER_NOT_IN_BATCH);
        }

        @Test
        @DisplayName("성공 뒤 같은 수량은 그대로, 다른 수량은 '이미 검수됨' 으로 남고 앞선 성공은 유지된다 — 실패 이력도 보존된다")
        void successAndRetries() {
            PickingBatch failed = batch(order(100), order(200)).check(100, Map.of(10L, 1L));
            PickingBatch first = failed.check(100, Map.of(10L, 5L, 20L, 1L));

            assertThat(first.checked(100)).isTrue();
            assertThat(first.inspectionComplete()).isFalse();
            assertThat(first.check(100, Map.of(20L, 1L, 10L, 5L))).as("순서만 다른 같은 수량").isSameAs(first);

            PickingBatch complete = first.check(200, Map.of(10L, 5L, 20L, 1L));
            assertThat(complete.inspectionComplete()).isTrue();
            assertThat(complete.checks()).extracting(PickingCheck::failure).containsExactly(Failure.SHORTAGE, Failure.NONE, Failure.NONE);

            PickingBatch rejected = complete.check(100, Map.of(10L, 6L));
            assertThat(rejected.checks().getLast().failure()).isEqualTo(Failure.ALREADY_CHECKED);
            assertThat(rejected.inspectionComplete()).isTrue();
            assertThat(complete.check(100, Map.of(10L, 1L))).as("앞선 실패와 같은 수량").isSameAs(complete);
        }

        @Test
        @DisplayName("검수는 주문 스냅숏(상태 · 국가)을 바꾸지 않는다 — 검수 완료는 출고가 아니다")
        void doesNotTouchOrderState() {
            PickingBatch complete = batch(order(100)).check(100, Map.of(10L, 5L, 20L, 1L));

            assertThat(complete.inspectionComplete()).isTrue();
            assertThat(complete.orders()).extracting(PickingSnapshot::status).containsOnly("PREPARING");
        }

        @Test
        @DisplayName("주문 아이디가 양수가 아니거나 수량 맵 · 옵션 · 수량이 null 이면 IllegalArgumentException")
        void rejectsMalformedInput() {
            PickingBatch batch = batch(order(100));
            Map<Long, Long> nullValue = new HashMap<>();
            nullValue.put(10L, null);

            assertThatThrownBy(() -> batch.check(0, Map.of(10L, 5L))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> batch.check(100, null)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> batch.check(100, nullValue)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    static Stream<Arguments> failedChecks() {
        return Stream.of(
            Arguments.of(100L, Map.of(10L, 4L, 20L, 1L), Failure.SHORTAGE),
            Arguments.of(100L, Map.of(10L, 6L, 20L, 1L), Failure.EXCESS),
            Arguments.of(100L, Map.of(99L, 5L), Failure.WRONG_SKU),
            Arguments.of(100L, Map.of(10L, 5L, 20L, 1L, 99L, 1L), Failure.WRONG_SKU),
            Arguments.of(100L, Map.of(), Failure.SHORTAGE),
            Arguments.of(100L, Map.of(10L, 0L), Failure.INVALID_QUANTITY),
            Arguments.of(100L, Map.of(10L, -1L), Failure.INVALID_QUANTITY),
            Arguments.of(999L, Map.of(10L, 5L), Failure.ORDER_NOT_IN_BATCH));
    }
}
