package com.commercefoundry.domainlayer.notification.application.service;

import com.commercefoundry.domainlayer.notification.application.port.in.SalesReportReadyAlertUseCase;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentAnomalyAlertPushProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.SalesReportReadyAlertProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정기 매출 리포트 준비 알림(#220 PR3b) 한 번: 수신자(auth) → 저장(짧은 트랜잭션) → 커밋 뒤 SSE 전달. 정산 대사 불일치 알림({@code SettlementMismatchAlertFacade})과 같다.
 *
 * <p>수신자 조회가 원격 호출이라 Facade 에는 트랜잭션을 걸지 않는다 — 호출자 트랜잭션이 있어도 중단(NOT_SUPPORTED)해 HTTP 동안 커넥션을 쥐지 않는다.
 * 어느 단계든 실패하면 고정 사유만 로그로 남기고 끝낸다 — 알림이 리포트 작업을 실패시키지 않는다. 로그에는 아이디 · 예외 원문을 넣지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SalesReportReadyAlertFacade implements SalesReportReadyAlertUseCase {

    private final SalesReportReadyAlertProcessor alerts;
    private final PaymentAnomalyAlertPushProcessor push;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void alert(long reportId, String periodName, LocalDate startDate, LocalDate endDate) {
        List<Long> recipients;
        try {
            recipients = alerts.recipients();
        } catch (RuntimeException ignored) {
            log.warn("sales_report_ready_alert_failed reason=recipient");
            return;
        }
        List<Notification> saved;
        try {
            saved = alerts.record(reportId, periodName, startDate, endDate, recipients);
        } catch (RuntimeException ignored) {
            log.warn("sales_report_ready_alert_failed reason=storage");
            return;
        }
        try {
            // 최선 전달이며 실패해도 저장을 되돌리지 않는다 — 알림 목록 조회로 따라잡는다
            push.enqueue(saved);
        } catch (RuntimeException ignored) {
            log.warn("sales_report_ready_alert_push_failed reason=postcommit");
        }
    }
}
