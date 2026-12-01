package com.commercefoundry.domainlayer.notification.adapter.out.stream;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.LowStockAlertPushPort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class LowStockAlertPushAdapter extends BoundedAlertPushAdapter implements LowStockAlertPushPort {

    public LowStockAlertPushAdapter(NotificationPushPort push) {
        super(push, log, "low_stock", "low-stock-push", "Invalid low stock push batch");
    }
}
