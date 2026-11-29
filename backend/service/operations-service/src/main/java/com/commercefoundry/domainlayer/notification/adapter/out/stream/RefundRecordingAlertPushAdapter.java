package com.commercefoundry.domainlayer.notification.adapter.out.stream;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.RefundRecordingAlertPushPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import java.util.List;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/** 커밋된 환불 기록 연속 실패 알림을 전용 단일 스레드로 SSE 에 넘긴다 (#727). 큐 포화 · 전달 실패는 WARN 뒤 포기하고 저장된 목록이 남는다. */
@Slf4j
@Component
public class RefundRecordingAlertPushAdapter implements RefundRecordingAlertPushPort {

    private final NotificationPushPort push;
    private final Executor executor;

    public RefundRecordingAlertPushAdapter(NotificationPushPort push, @Qualifier("refundRecordingAlertPushExecutor") Executor executor) {
        this.push = push;
        this.executor = executor;
    }

    @Override
    public void enqueue(List<Notification> notifications) {
        var batch = List.copyOf(notifications);
        try {
            executor.execute(() -> {
                for (var notification : batch) {
                    try {
                        push.push(notification);
                    } catch (RuntimeException ignored) {
                        log.warn("Refund recording notification push unavailable; persisted notification remains available");
                    }
                }
            });
        } catch (RuntimeException ignored) {
            log.warn("Refund recording notification push queue unavailable; persisted notification remains available");
        }
    }
}
