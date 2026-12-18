package com.commercefoundry.domainlayer.notification.adapter.out.stream;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OperatorSummaryNotificationPushPort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 수신자별 요약 알림(#224) 전용 1스레드 · 16배치 전달기. 다른 업무 전달기와 실행기를 나눠 서로의 대기열을 막지 않는다. */
@Slf4j
@Component
public class OperatorSummaryNotificationPushAdapter extends BoundedAlertPushAdapter implements OperatorSummaryNotificationPushPort {

    public OperatorSummaryNotificationPushAdapter(NotificationPushPort push) {
        super(push, log, "operator_summary", "operator-summary-push", "Invalid operator summary push batch");
    }
}
