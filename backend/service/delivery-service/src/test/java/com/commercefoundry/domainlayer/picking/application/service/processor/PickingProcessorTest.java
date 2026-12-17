package com.commercefoundry.domainlayer.picking.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.picking.application.exception.PickingErrorCode;
import com.commercefoundry.domainlayer.picking.application.exception.PickingException;
import com.commercefoundry.domainlayer.picking.application.info.PickingHoldingsInfo;
import com.commercefoundry.domainlayer.picking.application.port.out.OrderPickingSnapshotQueryPort;
import com.commercefoundry.domainlayer.picking.application.port.out.PickingBatchRepositoryPort;
import com.commercefoundry.domainlayer.picking.domain.model.PickingBatch;
import com.commercefoundry.domainlayer.picking.domain.model.PickingExclusion;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSelection;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSnapshot;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

class PickingProcessorTest {

    private final OrderPickingSnapshotQueryPort remote = mock(OrderPickingSnapshotQueryPort.class);
    private final PickingBatchRepositoryPort repository = mock(PickingBatchRepositoryPort.class);
    private final OrderPickingSnapshotProcessor snapshots = new OrderPickingSnapshotProcessor(remote);
    private final PickingBatchProcessor batches = new PickingBatchProcessor(repository, new SnowflakeIdGenerator(1, 1));

    private static final Instant CLOSED_AT = Instant.parse("2026-12-16T05:10:00.123456Z");

    private static PickingSnapshot snapshot(long id) {
        return new PickingSnapshot(id, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 2, false)));
    }

    private static void assertCode(ThrowingCallable call, PickingErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(PickingException.class, error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }

    @Nested
    @DisplayName("묶음 만들기")
    class Create {

        @Test
        @DisplayName("벌크 조회 한 번으로 판정하고, 제외 주문과 함께 한 번 저장한다")
        void createsWithExclusions() {
            given(remote.findAll(List.of(1L, 2L, 3L))).willReturn(List.of(snapshot(1), new PickingSnapshot(2, "CANCELED", "KR", snapshot(2).lines())));
            given(repository.insert(any())).willAnswer(invocation -> invocation.getArgument(0));

            PickingSelection selection = snapshots.load(List.of(1L, 2L, 3L));
            PickingBatch batch = batches.create(selection);

            assertThat(batch.totalQuantity()).isEqualTo(2);
            assertThat(batch.exclusions()).extracting(PickingExclusion::reason)
                .containsExactly(PickingExclusion.Reason.CANCELED_OR_EXPIRED, PickingExclusion.Reason.ORDER_NOT_FOUND);
            verify(remote).findAll(List.of(1L, 2L, 3L));
            verify(repository).insert(any());
        }

        @Test
        @DisplayName("대상이 0건이면 NO_ELIGIBLE_ORDER 이고 점유 조회 · 저장을 하지 않는다")
        void noEligibleOrder() {
            given(remote.findAll(List.of(1L, 2L))).willReturn(List.of(new PickingSnapshot(1, "PREPARING", "US", snapshot(1).lines())));

            assertCode(() -> snapshots.load(List.of(1L, 2L)), PickingErrorCode.NO_ELIGIBLE_ORDER);
            assertCode(() -> batches.create(new PickingSelection(List.of(), List.of())), PickingErrorCode.NO_ELIGIBLE_ORDER);
            verifyNoInteractions(repository);
        }

        @Test
        @DisplayName("항목이 없는 주문은 예외가 아니라 '상품이 없는 주문' 으로 제외된다")
        void emptyLinesAreExcluded() {
            given(remote.findAll(List.of(1L, 2L))).willReturn(List.of(snapshot(1), new PickingSnapshot(2, "PREPARING", "KR", List.of())));

            assertThat(snapshots.load(List.of(1L, 2L)).exclusions())
                .containsExactly(new PickingExclusion(2, PickingExclusion.Reason.NO_ORDER_ITEMS));
        }

        @Test
        @DisplayName("요청 모양(빈 목록 · 21건 · 중복 · 0 이하)은 원격 조회 전에 INVALID_BATCH 다")
        void rejectsBeforeRemoteCall() {
            assertCode(() -> snapshots.load(List.of()), PickingErrorCode.INVALID_BATCH);
            assertCode(() -> snapshots.load(List.of(1L, 1L)), PickingErrorCode.INVALID_BATCH);
            assertCode(() -> snapshots.load(List.of(0L)), PickingErrorCode.INVALID_BATCH);
            assertCode(() -> snapshots.load(java.util.stream.LongStream.rangeClosed(1, 21).boxed().toList()), PickingErrorCode.INVALID_BATCH);
            verifyNoInteractions(remote, repository);
        }

        @Test
        @DisplayName("요청하지 않은 · 중복된 스냅숏은 계약 위반이라 SNAPSHOT_UNAVAILABLE, 조회 실패는 그대로 전한다")
        void contractViolationAndRemoteFailure() {
            given(remote.findAll(List.of(1L))).willReturn(List.of(snapshot(2)), List.of(snapshot(1), snapshot(1)));
            assertCode(() -> snapshots.load(List.of(1L)), PickingErrorCode.SNAPSHOT_UNAVAILABLE);
            assertCode(() -> snapshots.load(List.of(1L)), PickingErrorCode.SNAPSHOT_UNAVAILABLE);

            given(remote.findAll(List.of(9L))).willThrow(new PickingException(PickingErrorCode.SNAPSHOT_UNAVAILABLE));
            assertCode(() -> snapshots.load(List.of(9L)), PickingErrorCode.SNAPSHOT_UNAVAILABLE);
            verifyNoInteractions(repository);
        }
    }

    @Nested
    @DisplayName("다른 열린 묶음의 점유 (#742)")
    class Held {

        /** 대상 1 · 3, 상태 제외 2(취소) — 요청 순서 3 · 2 · 1. */
        private final PickingSelection selection = PickingSelection.judge(List.of(3L, 2L, 1L),
            List.of(snapshot(1), new PickingSnapshot(2, "CANCELED", "KR", snapshot(2).lines()), snapshot(3)));

        @Test
        @DisplayName("점유는 상태 판정을 통과한 대상 주문만 한 번에 조회한다")
        void looksUpOnlyTargets() {
            given(repository.insert(any())).willAnswer(invocation -> invocation.getArgument(0));

            batches.create(selection);

            verify(repository).findHoldingBatchIds(List.of(3L, 1L));
        }

        @Test
        @DisplayName("일부가 다른 묶음에 있으면 그 주문만 '다른 출고 묶음에 있음' 으로 빼고 남은 주문으로 저장한다")
        void savesTheRemainingTargets() {
            given(repository.findHoldingBatchIds(List.of(3L, 1L))).willReturn(Map.of(3L, 77L));
            given(repository.insert(any())).willAnswer(invocation -> invocation.getArgument(0));

            PickingBatch batch = batches.create(selection);

            assertThat(batch.orders()).extracting(PickingSnapshot::orderId).containsExactly(1L);
            assertThat(batch.exclusions()).containsExactly(new PickingExclusion(2, PickingExclusion.Reason.CANCELED_OR_EXPIRED),
                new PickingExclusion(3, PickingExclusion.Reason.IN_ANOTHER_BATCH));
            ArgumentCaptor<PickingBatch> saved = ArgumentCaptor.forClass(PickingBatch.class);
            verify(repository).insert(saved.capture());
            assertThat(saved.getValue().orders()).extracting(PickingSnapshot::orderId).containsExactly(1L);
        }

        @Test
        @DisplayName("담을 수 있는 주문이 모두 다른 묶음에 있으면 ALL_IN_ANOTHER_BATCH 이고 저장하지 않는다 — 상태 제외가 섞여도 같다")
        void allHeld() {
            given(repository.findHoldingBatchIds(List.of(3L, 1L))).willReturn(Map.of(1L, 77L, 3L, 78L));

            assertCode(() -> batches.create(selection), PickingErrorCode.ALL_IN_ANOTHER_BATCH);
            verify(repository, never()).insert(any());
        }

        @Test
        @DisplayName("저장 중 다른 생성이 먼저 점유하면(낙관 충돌 신호) CONCURRENTLY_CREATED 로 바꾸고 원인을 싣는다")
        void contention() {
            ObjectOptimisticLockingFailureException conflict = new ObjectOptimisticLockingFailureException(PickingBatch.class, 1L);
            given(repository.insert(any())).willThrow(conflict);

            assertThatThrownBy(() -> batches.create(selection)).isInstanceOfSatisfying(PickingException.class, error -> {
                assertThat(error.getErrorCode()).isEqualTo(PickingErrorCode.CONCURRENTLY_CREATED);
                assertThat(error).hasCause(conflict);
            });
        }

        @Test
        @DisplayName("점유와 무관한 저장 오류는 중복 사유로 바꾸지 않고 그대로 던진다")
        void otherFailuresPassThrough() {
            DataIntegrityViolationException violation = new DataIntegrityViolationException("uk_picking_order_batch_id_order_id");
            given(repository.insert(any())).willThrow(violation);

            assertThatThrownBy(() -> batches.create(selection)).isSameAs(violation);
        }
    }

    @Nested
    @DisplayName("담긴 묶음 조회")
    class Holdings {

        @Test
        @DisplayName("같은 주문은 처음 나온 자리에 한 번만 남겨 한 번 조회하고, 점유가 없는 주문도 묶음 null 로 요청 순서 그대로 답한다")
        void mergesDuplicatesAndKeepsUnheldOrders() {
            given(repository.findHoldingBatchIds(List.of(3L, 1L, 2L))).willReturn(Map.of(3L, 77L, 2L, 78L));

            PickingHoldingsInfo info = batches.holdings(List.of(3L, 1L, 3L, 2L, 1L));

            assertThat(info.holdings()).containsExactly(
                new PickingHoldingsInfo.Holding(3, 77L), new PickingHoldingsInfo.Holding(1, null), new PickingHoldingsInfo.Holding(2, 78L));
            verify(repository).findHoldingBatchIds(List.of(3L, 1L, 2L));
            verifyNoMoreInteractions(repository);
            verifyNoInteractions(remote);
        }

        @Test
        @DisplayName("아무 주문도 점유되지 않았으면 모두 묶음 null 이다")
        void noneHeld() {
            given(repository.findHoldingBatchIds(List.of(5L))).willReturn(Map.of());

            assertThat(batches.holdings(List.of(5L)).holdings()).containsExactly(new PickingHoldingsInfo.Holding(5, null));
        }
    }

    @Nested
    @DisplayName("상세 · 검수")
    class Check {

        private final PickingBatch stored = new PickingBatch(1, List.of(snapshot(1)), List.of(), List.of(), Set.of(1L), null, 0L);

        @Test
        @DisplayName("상세와 같은 수량 재검수는 저장소만 읽고 저장하지 않는다 — 원격 조회도 없다")
        void detailAndIdempotentCheck() {
            PickingBatch checked = stored.check(1, Map.of(10L, 2L));
            given(repository.findById(1)).willReturn(Optional.of(checked));

            assertThat(batches.detail(1)).isSameAs(checked);
            assertThat(batches.check(1, 1, Map.of(10L, 2L))).isSameAs(checked);
            verify(repository, never()).addCheck(any());
            verifyNoInteractions(remote);
        }

        @Test
        @DisplayName("새 검수는 기록이 한 건 늘어난 묶음으로 저장한다")
        void addsCheck() {
            given(repository.findById(1)).willReturn(Optional.of(stored));
            given(repository.addCheck(any())).willAnswer(invocation -> invocation.getArgument(0));

            assertThat(batches.check(1, 1, Map.of(10L, 2L)).inspectionComplete()).isTrue();
            verify(repository).addCheck(any());
        }

        @Test
        @DisplayName("동시 검수로 버전이 부딪히면 CONCURRENTLY_CHANGED 로 바꾼다")
        void concurrentCheck() {
            given(repository.findById(1)).willReturn(Optional.of(stored));
            given(repository.addCheck(any())).willThrow(new ObjectOptimisticLockingFailureException(PickingBatch.class, 1L));

            assertCode(() -> batches.check(1, 1, Map.of(10L, 2L)), PickingErrorCode.CONCURRENTLY_CHANGED);
        }

        @Test
        @DisplayName("없는 묶음은 BATCH_NOT_FOUND, 깨진 수량은 INVALID_CHECK")
        void notFoundAndInvalid() {
            given(repository.findById(2)).willReturn(Optional.empty());
            given(repository.findById(1)).willReturn(Optional.of(stored));

            assertCode(() -> batches.detail(2), PickingErrorCode.BATCH_NOT_FOUND);
            assertCode(() -> batches.check(2, 1, Map.of(10L, 2L)), PickingErrorCode.BATCH_NOT_FOUND);
            assertCode(() -> batches.check(1, 1, null), PickingErrorCode.INVALID_CHECK);
            verify(repository, never()).addCheck(any());
        }

        @Test
        @DisplayName("닫힌 묶음은 BATCH_CLOSED, 점유하지 않는 대상은 ORDER_NOT_HELD — 둘 다 저장하지 않는다")
        void blockedChecks() {
            given(repository.findById(1)).willReturn(Optional.of(stored.close(CLOSED_AT)));
            given(repository.findById(2)).willReturn(Optional.of(new PickingBatch(2, List.of(snapshot(1)), List.of(), List.of(), Set.of(), null, 0L)));

            assertCode(() -> batches.check(1, 1, Map.of(10L, 2L)), PickingErrorCode.BATCH_CLOSED);
            assertCode(() -> batches.check(2, 1, Map.of(10L, 2L)), PickingErrorCode.ORDER_NOT_HELD);
            verify(repository, never()).addCheck(any());
        }
    }

    @Nested
    @DisplayName("닫기")
    class Close {

        private final PickingBatch open = new PickingBatch(1, List.of(snapshot(1)), List.of(), List.of(), Set.of(1L), null, 4L);

        @Test
        @DisplayName("열린 묶음은 점유를 비운 닫힌 묶음으로 한 번 저장한다")
        void closesOnce() {
            given(repository.findById(1)).willReturn(Optional.of(open));
            given(repository.close(any())).willAnswer(invocation -> invocation.<PickingBatch>getArgument(0).withVersion(5L));

            PickingBatch closed = batches.close(1, CLOSED_AT);

            assertThat(closed.closedAt()).isEqualTo(CLOSED_AT);
            assertThat(closed.heldOrderIds()).isEmpty();
            assertThat(closed.version()).isEqualTo(5L);
            ArgumentCaptor<PickingBatch> saved = ArgumentCaptor.forClass(PickingBatch.class);
            verify(repository).close(saved.capture());
            assertThat(saved.getValue().version()).isEqualTo(4L);
        }

        @Test
        @DisplayName("이미 닫힌 묶음은 저장하지 않고 처음 닫은 시각 · 버전 그대로 돌려준다")
        void closingAgainSavesNothing() {
            PickingBatch closed = open.close(CLOSED_AT).withVersion(5L);
            given(repository.findById(1)).willReturn(Optional.of(closed));

            assertThat(batches.close(1, CLOSED_AT.plusSeconds(60))).isSameAs(closed);
            verify(repository, never()).close(any());
        }

        @Test
        @DisplayName("없는 묶음은 BATCH_NOT_FOUND, 버전 충돌은 다시 시도하지 않고 CONCURRENTLY_CHANGED")
        void notFoundAndConflict() {
            ObjectOptimisticLockingFailureException conflict = new ObjectOptimisticLockingFailureException(PickingBatch.class, 1L);
            given(repository.findById(2)).willReturn(Optional.empty());
            given(repository.findById(1)).willReturn(Optional.of(open));
            given(repository.close(any())).willThrow(conflict);

            assertCode(() -> batches.close(2, CLOSED_AT), PickingErrorCode.BATCH_NOT_FOUND);
            assertThatThrownBy(() -> batches.close(1, CLOSED_AT)).isInstanceOfSatisfying(PickingException.class, error -> {
                assertThat(error.getErrorCode()).isEqualTo(PickingErrorCode.CONCURRENTLY_CHANGED);
                assertThat(error).hasCause(conflict);
            });
            verify(repository).close(any());
        }
    }
}
