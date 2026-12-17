package com.commercefoundry.domainlayer.picking.adapter.in.admin.presenter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingBatchAdminResponse;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingBulkCheckAdminResponse;
import com.commercefoundry.domainlayer.picking.adapter.in.admin.dto.response.PickingHoldingsAdminResponse;
import com.commercefoundry.domainlayer.picking.application.exception.PickingErrorCode;
import com.commercefoundry.domainlayer.picking.application.info.PickingBatchInfo;
import com.commercefoundry.domainlayer.picking.application.info.PickingBulkCheckInfo;
import com.commercefoundry.domainlayer.picking.application.info.PickingHoldingsInfo;
import com.commercefoundry.domainlayer.picking.domain.model.PickingBatch;
import com.commercefoundry.domainlayer.picking.domain.model.PickingCheck;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSelection;
import com.commercefoundry.domainlayer.picking.domain.model.PickingSnapshot;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PickingBatchAdminPresenterTest {
    @Test
    void convertsLargeIdentifiersAndShowsFailuresAlongsideInspectionState() {
        var order = new PickingSnapshot(4611686018427387904L, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 2, false)));
        var second = new PickingSnapshot(7, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 3, false)));
        var batch = PickingBatch.create(4611686018427387905L, PickingSelection.judge(List.of(order.orderId(), 9L, second.orderId()), List.of(order, second)))
            .check(order.orderId(), Map.of(10L, 1L))
            .check(order.orderId(), Map.of(10L, 2L))
            .check(second.orderId(), Map.of(10L, 3L));
        var response = new PickingBatchAdminPresenter().present(new PickingBatchInfo(batch));
        assertThat(response.batchId()).isEqualTo("4611686018427387905");
        assertThat(response.orders().getLast().orderId()).isEqualTo("4611686018427387904");
        assertThat(response.exclusions().getFirst().orderId()).isEqualTo("9");
        assertThat(response.exclusions().getFirst().reason().code()).isEqualTo("ORDER_NOT_FOUND");
        assertThat(response.pickingQuantities().getFirst().skuId()).isEqualTo("10");
        assertThat(response.pickingQuantities().getFirst().quantity()).isEqualTo(5);
        assertThat(response.totalQuantity()).isEqualTo(5);
        assertThat(response.inspectionComplete()).isTrue();
        assertThat(response.checks()).extracting(check -> check.reason().code()).containsExactly("SHORTAGE", "NONE", "NONE");
        assertThat(response.checks().getFirst().quantities().getFirst().quantity()).isEqualTo(1);
        assertThat(response.orders().getFirst().status()).isEqualTo("PREPARING");
        assertThat(response.closedAt()).isNull();
        assertThat(response.orders()).allMatch(PickingBatchAdminResponse.Order::holding);
    }

    @Test
    void showsClosureAndKeepsHistory() {
        var order = new PickingSnapshot(7, "PREPARING", "KR", List.of(new PickingSnapshot.Line(10, 2, false)));
        Instant closedAt = Instant.parse("2026-12-16T05:10:00.123456Z");
        var batch = PickingBatch.create(8, PickingSelection.judge(List.of(7L), List.of(order))).check(7, Map.of(10L, 2L)).close(closedAt);

        var response = new PickingBatchAdminPresenter().present(new PickingBatchInfo(batch));

        assertThat(response.closedAt()).isEqualTo(closedAt);
        assertThat(response.orders()).singleElement().satisfies(presented -> {
            assertThat(presented.holding()).isFalse();
            assertThat(presented.checked()).isTrue();
        });
        assertThat(response.checks()).hasSize(1);
        assertThat(response.totalQuantity()).isEqualTo(2);
    }

    @Test
    void showsBulkConflictsAndRejectionsDifferently() {
        var response = new PickingBatchAdminPresenter().presentBulkCheck(new PickingBulkCheckInfo(8, List.of(
            new PickingBulkCheckInfo.Recorded(1, PickingCheck.Failure.NONE),
            new PickingBulkCheckInfo.Conflict(2),
            new PickingBulkCheckInfo.Rejected(3, PickingErrorCode.ORDER_NOT_HELD))));

        assertThat(response.results()).extracting(result -> result.reason().code(), PickingBulkCheckAdminResponse.OrderResult::successful,
            PickingBulkCheckAdminResponse.OrderResult::retryable)
            .containsExactly(tuple("NONE", true, false), tuple("DELIVERY_037", false, true), tuple("DELIVERY_044", false, false));
        assertThat(response.results().getLast().reason().description()).isEqualTo(PickingErrorCode.ORDER_NOT_HELD.getMessage());
    }

    @Test
    void showsHoldingsAsStringIdentifiersInOrderWithNullForUnheldOrders() {
        var response = new PickingBatchAdminPresenter().presentHoldings(new PickingHoldingsInfo(List.of(
            new PickingHoldingsInfo.Holding(4611686018427387905L, 4611686018427387904L), new PickingHoldingsInfo.Holding(3, null))));

        assertThat(response.holdings()).containsExactly(
            new PickingHoldingsAdminResponse.Holding("4611686018427387905", "4611686018427387904"), new PickingHoldingsAdminResponse.Holding("3", null));
    }

    @Test
    void refusesRejectionCodesTheBulkContractDoesNotCarry() {
        var info = new PickingBulkCheckInfo(8, List.of(new PickingBulkCheckInfo.Rejected(3, PickingErrorCode.BATCH_CLOSED)));

        assertThatThrownBy(() -> new PickingBatchAdminPresenter().presentBulkCheck(info)).isInstanceOf(IllegalStateException.class);
    }
}
