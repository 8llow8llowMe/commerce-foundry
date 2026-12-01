package com.commercefoundry.domainlayer.notification.adapter.out.stream;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentAnomalyAlertPushPort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class PaymentAnomalyAlertPushAdapter extends BoundedAlertPushAdapter implements PaymentAnomalyAlertPushPort {

    public PaymentAnomalyAlertPushAdapter(NotificationPushPort push) {
        super(push, log, "payment_anomaly", "payment-anomaly-push", "Invalid anomaly push batch");
    }
}
