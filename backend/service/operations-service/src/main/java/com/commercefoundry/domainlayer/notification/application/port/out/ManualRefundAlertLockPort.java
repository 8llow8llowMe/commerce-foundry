package com.commercefoundry.domainlayer.notification.application.port.out;

public interface ManualRefundAlertLockPort {
    void runLocked(Runnable action);
}
