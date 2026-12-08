package com.commercefoundry.domainlayer.notification.application.port.out;

public interface OrderOutboxAlertLockPort {
    void runLocked(Runnable collect);
}
