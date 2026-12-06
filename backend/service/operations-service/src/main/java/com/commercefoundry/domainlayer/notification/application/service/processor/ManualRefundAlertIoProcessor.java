package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.port.out.ManualRefundAlertLockPort;
import com.commercefoundry.domainlayer.notification.application.port.out.ManualRefundAlertObservationPort;
import com.commercefoundry.domainlayer.notification.application.port.out.ManualRefundAlertPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ManualRefundAlertIoProcessor {
    private final ManualRefundAlertLockPort lock;
    private final ManualRefundAlertObservationPort source;
    private final NotificationRecipientPort recipients;
    private final ManualRefundAlertPushPort push;

    public void runLocked(Runnable action) {
        lock.runLocked(action);
    }

    public List<Long> recipients() {
        return recipients.findAllActiveAdminIds(AdminPermission.SETTLEMENT_READ);
    }

    public ManualRefundAlertObservation read() {
        return source.observe();
    }

    public void enqueue(List<Notification> notifications) {
        push.enqueue(notifications);
    }
}
