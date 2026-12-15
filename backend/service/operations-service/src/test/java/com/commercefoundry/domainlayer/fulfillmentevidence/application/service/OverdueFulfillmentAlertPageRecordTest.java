package com.commercefoundry.domainlayer.fulfillmentevidence.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.exception.FulfillmentEvidenceSourceException;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo.Candidate;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.info.FulfillmentEvidenceInfo.ShipmentStatus;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.service.OverdueFulfillmentAlertPlanningFacade.Plan;
import com.commercefoundry.domainlayer.notification.application.service.processor.NotificationRecordProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

/** 미출고 검토 계획 한 페이지를 단일 수신자에게 요청별 짧은 트랜잭션으로 기록하는 경계 (#224). */
class OverdueFulfillmentAlertPageRecordTest {

    private static final Instant FROM = Instant.parse("2025-11-01T00:00:00Z");
    private static final FulfillmentEvidenceQuery QUERY = new FulfillmentEvidenceQuery(FROM, FROM.plusSeconds(3600), 50);
    private static final long RECIPIENT = 77L;
    private static final Set<AdminPermission> PERMITTED = Set.of(AdminPermission.FULFILLMENT_READ);

    private OverdueFulfillmentAlertPlanningFacade planning;
    private NotificationRecordProcessor notifications;
    private PlatformTransactionManager transactions;
    private OverdueFulfillmentAlertPublicationFacade facade;

    @BeforeEach
    void setUp() {
        planning = mock(OverdueFulfillmentAlertPlanningFacade.class);
        notifications = mock(NotificationRecordProcessor.class);
        transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenAnswer(invocation -> mock(TransactionStatus.class));
        facade = new OverdueFulfillmentAlertPublicationFacade(planning, notifications, transactions);
    }

    @Test
    void 계획의_모든_요청을_요청마다_별도_트랜잭션으로_기록한다() {
        var first = request(11L);
        var second = request(12L);
        var plan = new Plan(List.of(first, second), List.of(), List.of(), false, false);
        when(planning.plan(QUERY, RECIPIENT)).thenReturn(plan);

        assertThat(facade.recordPage(QUERY, RECIPIENT, PERMITTED)).isSameAs(plan);

        var order = inOrder(transactions, notifications);
        order.verify(transactions).getTransaction(any());
        order.verify(notifications).record(first);
        order.verify(transactions).commit(any());
        order.verify(transactions).getTransaction(any());
        order.verify(notifications).record(second);
        order.verify(transactions).commit(any());
    }

    @Test
    void 잘림이나_승인_근거_누락으로_요청이_없으면_트랜잭션을_열지_않는다() {
        var withheld = new Candidate("11", FROM, ShipmentStatus.NO_STORED_SHIPMENT, null);
        var plan = new Plan(List.of(), List.of(withheld), List.of(), true, false);
        when(planning.plan(QUERY, RECIPIENT)).thenReturn(plan);

        var result = facade.recordPage(QUERY, RECIPIENT, PERMITTED);

        assertThat(result.withheldReviewCandidates()).containsExactly(withheld);
        assertThat(result.truncated()).isTrue();
        verifyNoInteractions(notifications, transactions);
    }

    @Test
    void 원천_장애는_기록_전에_그대로_전달한다() {
        var failure = mock(FulfillmentEvidenceSourceException.class);
        when(planning.plan(QUERY, RECIPIENT)).thenThrow(failure);

        assertThatThrownBy(() -> facade.recordPage(QUERY, RECIPIENT, PERMITTED)).isSameAs(failure);
        verifyNoInteractions(notifications, transactions);
    }

    @Test
    void 중간_기록_실패는_전달하고_앞선_기록의_커밋은_유지하며_뒤_요청은_기록하지_않는다() {
        var first = request(11L);
        var second = request(12L);
        var third = request(13L);
        when(planning.plan(QUERY, RECIPIENT))
            .thenReturn(new Plan(List.of(first, second, third), List.of(), List.of(), false, false));
        var conflict = new DataIntegrityViolationException("uk");
        doThrow(conflict).when(notifications).record(second);

        assertThatThrownBy(() -> facade.recordPage(QUERY, RECIPIENT, PERMITTED)).isSameAs(conflict);

        verify(notifications).record(first);
        verify(notifications, never()).record(third);
        verify(transactions, times(1)).commit(any());
        verify(transactions, times(1)).rollback(any());
    }

    @Test
    void 출고_조회_권한이_확인되지_않은_수신자는_조회_전에_거부한다() {
        assertThatThrownBy(() -> facade.recordPage(QUERY, RECIPIENT, Set.of(AdminPermission.REPORT_READ)))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.recordPage(QUERY, RECIPIENT, null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> facade.recordPage(QUERY, 0L, PERMITTED)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(planning, notifications, transactions);
    }

    private static NotificationRequest request(long orderId) {
        return new NotificationRequest(NotificationKind.ANOMALY, NotificationSeverity.INFO, "출고 근거 검토", null,
            RECIPIENT, "FULFILLMENT_REVIEW", orderId);
    }
}
