package com.commercefoundry.domainlayer.notification.adapter.in.event;

import com.commercefoundry.domainlayer.notification.application.port.in.SalesReportReadyAlertUseCase;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportGeneratedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 매출 리포트가 저장되면 정기 생성분만 운영자에게 알린다 (#220 PR3b, {@code SettlementMismatchNotificationListener} 와 같은 이벤트 진입 — 다른 컨텍스트 domain 만 읽고
 * 자기 UseCase 만 부른다). 운영자가 요청한 리포트는 요청자에게 작업 완료 알림({@code JobFinishedNotificationListener})이 가므로 여기서 또 보내지 않는다 — 중복 방지.
 * 작업 핸들러는 트랜잭션 밖이라 이벤트는 호출 스레드에서 바로 처리된다. 알림 실패는 작업을 실패시키지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SalesReportReadyNotificationListener {

    private final SalesReportReadyAlertUseCase salesReportReadyAlertUseCase;

    @EventListener
    public void alert(SalesReportGeneratedEvent event) {
        if (!event.scheduled()) {
            return;
        }
        try {
            salesReportReadyAlertUseCase.alert(event.reportId(), event.period().type().getDisplayName(), event.period().startDate(), event.period().endDate());
        } catch (RuntimeException ignored) {
            log.warn("sales_report_ready_alert_failed reason=listener");
        }
    }
}
