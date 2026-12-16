package com.commercefoundry.domainlayer.picking.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.DeliveryAdminAuditProcessor;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.presenter.PickingBatchAdminPresenter;
import com.commercefoundry.domainlayer.picking.application.exception.PickingErrorCode;
import com.commercefoundry.domainlayer.picking.application.exception.PickingException;
import com.commercefoundry.domainlayer.picking.application.service.processor.OrderPickingSnapshotProcessor;
import com.commercefoundry.domainlayer.picking.application.service.processor.PickingBarcodeProcessor;
import com.commercefoundry.domainlayer.picking.application.service.processor.PickingBatchProcessor;
import com.commercefoundry.domainlayer.picking.domain.model.PickingBatch;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSelection;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSnapshot;
import java.util.List;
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
    private final PickingBatchAdminFacade facade = new PickingBatchAdminFacade(snapshots, batches, mock(PickingBarcodeProcessor.class),
        new PickingBatchAdminPresenter(), audit);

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
}
