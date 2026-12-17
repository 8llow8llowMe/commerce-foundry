package com.commercefoundry.domainlayer.picking.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.DeliveryAdminAuditProcessor;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingBulkCheckAdminResponse;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingBulkCheckAdminResponse.OrderResult;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingHoldingsAdminResponse;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.presenter.PickingBatchAdminPresenter;
import com.commercefoundry.domainlayer.picking.application.command.PickingOrderCheckCommand;
import com.commercefoundry.domainlayer.picking.application.exception.PickingErrorCode;
import com.commercefoundry.domainlayer.picking.application.exception.PickingException;
import com.commercefoundry.domainlayer.picking.application.info.PickingHoldingsInfo;
import com.commercefoundry.domainlayer.picking.application.service.processor.OrderPickingSnapshotProcessor;
import com.commercefoundry.domainlayer.picking.application.service.processor.PickingBarcodeProcessor;
import com.commercefoundry.domainlayer.picking.application.service.processor.PickingBatchProcessor;
import com.commercefoundry.domainlayer.picking.domain.model.PickingBatch;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSelection;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSnapshot;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * 출고 묶음 생성의 재시도 · 감사 (#742). 점유 유일 키에서 진 시도({@code DELIVERY_042})만 다시 하고, 시도마다 주문 스냅숏을 다시 읽는다.
 * 트랜잭션 경계와 실제 점유 경합은 {@code PickingBatchConcurrencyPostgresTest} 가 본다.
 */
class PickingBatchAdminFacadeTest {

    private static final long ACTOR = 9L;
    private static final List<Long> ORDER_IDS = List.of(1L);
    private static final PickingSelection SELECTION = new PickingSelection(
        List.of(new PickingSnapshot(1, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 2, false)))), List.of());
    private static final PickingBatch BATCH = PickingBatch.create(77, SELECTION);

    private final OrderPickingSnapshotProcessor snapshots = mock(OrderPickingSnapshotProcessor.class);
    private final PickingBatchProcessor batches = mock(PickingBatchProcessor.class);
    private final DeliveryAdminAuditProcessor audit = mock(DeliveryAdminAuditProcessor.class);
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-16T01:00:00Z"));
    private final PickingBatchAdminFacade facade = new PickingBatchAdminFacade(snapshots, batches, mock(PickingBarcodeProcessor.class),
        new PickingBatchAdminPresenter(), audit, clock);

    private static PickingException error(PickingErrorCode code) {
        return new PickingException(code);
    }

    @Test
    @DisplayName("점유 충돌(042) 뒤 다시 읽어 저장하면 성공이다 — 시도 2회 · 스냅숏 2회 · 감사 성공 1회")
    void retriesContentionWithFreshSnapshots() {
        given(snapshots.load(ORDER_IDS)).willReturn(SELECTION);
        given(batches.create(SELECTION)).willThrow(error(PickingErrorCode.CONCURRENTLY_CREATED)).willReturn(BATCH);

        assertThat(facade.create(ORDER_IDS, ACTOR).batchId()).isEqualTo("77");

        verify(snapshots, times(2)).load(ORDER_IDS);
        verify(batches, times(2)).create(SELECTION);
        verify(audit).pickingBatchCreated(ACTOR, 77L, true);
        verifyNoMoreInteractions(audit);
    }

    @Test
    @DisplayName("점유 충돌이 세 번이면 세 번째 뒤 042 로 끝나고 실패 감사를 한 번 남긴다")
    void givesUpAfterThreeContentions() {
        given(snapshots.load(ORDER_IDS)).willReturn(SELECTION);
        given(batches.create(SELECTION)).willThrow(error(PickingErrorCode.CONCURRENTLY_CREATED));

        assertThatThrownBy(() -> facade.create(ORDER_IDS, ACTOR)).isInstanceOfSatisfying(PickingException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(PickingErrorCode.CONCURRENTLY_CREATED));

        assertThat(PickingBatchAdminFacade.CREATE_ATTEMPTS).isEqualTo(3);
        verify(snapshots, times(3)).load(ORDER_IDS);
        verify(batches, times(3)).create(SELECTION);
        verify(audit).pickingBatchCreated(eq(ACTOR), isNull(), eq(false));
        verifyNoMoreInteractions(audit);
    }

    @Test
    @DisplayName("요청 마감(8초)이 지난 뒤 진 시도는 다시 하지 않고 042 로 끝낸다 — 마감 전에 진 시도는 다시 한다")
    void stopsRetryingAfterTheRequestDeadline() {
        given(snapshots.load(ORDER_IDS)).willReturn(SELECTION);
        // 첫 시도 5초 뒤 패배 → 마감 전이라 다시 한다, 둘째 시도 5초 뒤(요청 시작 + 10초) 패배 → 셋째를 시작하지 않는다
        given(batches.create(SELECTION)).willAnswer(invocation -> {
            clock.advance(Duration.ofSeconds(5));
            throw error(PickingErrorCode.CONCURRENTLY_CREATED);
        });

        assertThatThrownBy(() -> facade.create(ORDER_IDS, ACTOR)).isInstanceOfSatisfying(PickingException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(PickingErrorCode.CONCURRENTLY_CREATED));

        assertThat(PickingBatchAdminFacade.REQUEST_DEADLINE).isEqualTo(Duration.ofSeconds(8));
        verify(snapshots, times(2)).load(ORDER_IDS);
        verify(batches, times(2)).create(SELECTION);
        verify(audit).pickingBatchCreated(eq(ACTOR), isNull(), eq(false));
        verifyNoMoreInteractions(audit);
    }

    @Test
    @DisplayName("마감에 딱 닿은 시점에 진 시도도 다시 하지 않는다")
    void deadlineIsExclusive() {
        given(snapshots.load(ORDER_IDS)).willReturn(SELECTION);
        given(batches.create(SELECTION)).willAnswer(invocation -> {
            clock.advance(PickingBatchAdminFacade.REQUEST_DEADLINE);
            throw error(PickingErrorCode.CONCURRENTLY_CREATED);
        });

        assertThatThrownBy(() -> facade.create(ORDER_IDS, ACTOR)).isInstanceOf(PickingException.class);

        verify(batches).create(SELECTION);
    }

    @Test
    @DisplayName("모두 다른 묶음에 있음(041)은 다시 하지 않고 실패 감사를 남긴다")
    void doesNotRetryAllInAnotherBatch() {
        given(snapshots.load(ORDER_IDS)).willReturn(SELECTION);
        given(batches.create(SELECTION)).willThrow(error(PickingErrorCode.ALL_IN_ANOTHER_BATCH));

        assertThatThrownBy(() -> facade.create(ORDER_IDS, ACTOR)).isInstanceOfSatisfying(PickingException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(PickingErrorCode.ALL_IN_ANOTHER_BATCH));

        verify(batches).create(SELECTION);
        verify(audit).pickingBatchCreated(eq(ACTOR), isNull(), eq(false));
    }

    @Test
    @DisplayName("업무 코드가 아닌 저장 오류는 다시 하지 않고 그대로 던진다")
    void doesNotRetryOtherFailures() {
        DataIntegrityViolationException violation = new DataIntegrityViolationException("other constraint");
        given(snapshots.load(ORDER_IDS)).willReturn(SELECTION);
        given(batches.create(SELECTION)).willThrow(violation);

        assertThatThrownBy(() -> facade.create(ORDER_IDS, ACTOR)).isSameAs(violation);

        verify(snapshots).load(ORDER_IDS);
        verify(batches).create(SELECTION);
        verify(audit).pickingBatchCreated(eq(ACTOR), isNull(), eq(false));
    }

    @Test
    @DisplayName("요청 모양 400 은 저장 · 재시도 · 감사가 없다")
    void invalidRequestIsNotAudited() {
        given(snapshots.load(ORDER_IDS)).willThrow(error(PickingErrorCode.INVALID_BATCH));

        assertThatThrownBy(() -> facade.create(ORDER_IDS, ACTOR)).isInstanceOf(PickingException.class);

        verify(snapshots).load(ORDER_IDS);
        verifyNoInteractions(batches, audit);
    }

    @Test
    @DisplayName("닫기는 서버 시각으로 한 번 부르고 감사 SUCCESS 를 남긴다 — 응답 시각은 도메인이 자른 마이크로초다")
    void closesWithTheServerTime() {
        clock.advance(Duration.ofNanos(123_456_789));
        Instant now = Instant.parse("2026-12-16T01:00:00.123456789Z");
        given(batches.close(77, now)).willReturn(BATCH.close(now));

        assertThat(facade.close(77, ACTOR).closedAt()).isEqualTo(Instant.parse("2026-12-16T01:00:00.123456Z"));

        verify(batches).close(77, now);
        verify(audit).pickingBatchClosed(ACTOR, 77L, true);
        verifyNoMoreInteractions(audit);
    }

    @Test
    @DisplayName("닫기 실패(버전 충돌 · 없는 묶음)는 다시 시도하지 않고 감사 FAILURE 를 남긴다")
    void closeFailureIsAudited() {
        given(batches.close(eq(77L), any())).willThrow(error(PickingErrorCode.CONCURRENTLY_CHANGED));
        given(batches.close(eq(78L), any())).willThrow(error(PickingErrorCode.BATCH_NOT_FOUND));

        assertThatThrownBy(() -> facade.close(77, ACTOR)).isInstanceOfSatisfying(PickingException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(PickingErrorCode.CONCURRENTLY_CHANGED));
        assertThatThrownBy(() -> facade.close(78, ACTOR)).isInstanceOf(PickingException.class);

        verify(batches, times(1)).close(eq(77L), any());
        verify(audit).pickingBatchClosed(ACTOR, 77L, false);
        verify(audit).pickingBatchClosed(ACTOR, 78L, false);
        verifyNoMoreInteractions(audit);
    }

    @Test
    @DisplayName("일괄 검수는 점유하지 않는 주문(044)을 그 주문의 결과로 남기고 다음 주문으로 간다 — 감사는 FAILURE")
    void bulkCheckRecordsOrderNotHeldPerOrder() {
        PickingBatch twoOrders = twoOrderBatch();
        given(batches.detail(78)).willReturn(twoOrders);
        given(batches.check(78, 1, Map.of(10L, 2L))).willThrow(error(PickingErrorCode.ORDER_NOT_HELD));
        given(batches.check(78, 2, Map.of(10L, 2L))).willReturn(twoOrders.check(2, Map.of(10L, 2L)));

        PickingBulkCheckAdminResponse response = facade.checkBulk(78, List.of(item(1), item(2)), ACTOR);

        assertThat(response.results()).extracting(OrderResult::orderId, OrderResult::successful, OrderResult::retryable)
            .containsExactly(tuple("1", false, false), tuple("2", true, false));
        assertThat(response.results().get(0).reason().code()).isEqualTo("DELIVERY_044");
        verify(audit).pickingBulkChecked(ACTOR, 78L, false);
        verifyNoMoreInteractions(audit);
    }

    @Test
    @DisplayName("일괄 검수 중 묶음이 닫히면(043) 요청 전체를 끝내고 감사 FAILURE 를 남긴다 — 남은 주문은 부르지 않는다")
    void bulkCheckStopsWhenTheBatchIsClosed() {
        given(batches.detail(78)).willReturn(twoOrderBatch());
        given(batches.check(78, 1, Map.of(10L, 2L))).willThrow(error(PickingErrorCode.BATCH_CLOSED));

        assertThatThrownBy(() -> facade.checkBulk(78, List.of(item(1), item(2)), ACTOR)).isInstanceOfSatisfying(PickingException.class,
            exception -> assertThat(exception.getErrorCode()).isEqualTo(PickingErrorCode.BATCH_CLOSED));

        verify(batches, never()).check(78, 2, Map.of(10L, 2L));
        verify(audit).pickingBulkChecked(ACTOR, 78L, false);
        verifyNoMoreInteractions(audit);
    }

    @Test
    @DisplayName("담긴 묶음 조회는 Processor 결과를 그대로 문자열 아이디로 옮기고 감사 · 원격 조회를 하지 않는다")
    void holdingsAreReadOnlyAndNotAudited() {
        given(batches.holdings(List.of(2L, 1L, 2L))).willReturn(new PickingHoldingsInfo(List.of(
            new PickingHoldingsInfo.Holding(2, 77L), new PickingHoldingsInfo.Holding(1, null))));

        var response = facade.holdings(List.of(2L, 1L, 2L));

        assertThat(response.holdings()).extracting(PickingHoldingsAdminResponse.Holding::orderId, PickingHoldingsAdminResponse.Holding::batchId)
            .containsExactly(tuple("2", "77"), tuple("1", null));
        verifyNoInteractions(audit, snapshots);
    }

    private static PickingBatch twoOrderBatch() {
        PickingSnapshot.Line line = new PickingSnapshot.Line(10, 2, false);
        return PickingBatch.create(78, new PickingSelection(
            List.of(new PickingSnapshot(1, "PREPARING", "KR", List.of(line)), new PickingSnapshot(2, "PREPARING", "KR", List.of(line))), List.of()));
    }

    private static PickingOrderCheckCommand item(long orderId) {
        return new PickingOrderCheckCommand(orderId, Map.of(10L, 2L));
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
