package com.commercefoundry.domainlayer.notification.adapter.out.stream;

import com.commercefoundry.domainlayer.notification.application.port.out.ManualRefundAlertPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class ManualRefundAlertPushAdapter extends BoundedAlertPushAdapter implements ManualRefundAlertPushPort {
    public ManualRefundAlertPushAdapter(NotificationPushPort push) {
        super(push, log, "manual_refund_alert", "manual-refund-alert-push", "Invalid manual refund alert push batch");
    }
}
