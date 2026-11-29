package com.commercefoundry.domainlayer.notification.application.port.out;

/** 결제 반영 재고 복원 이상 알림 수집 락 (#808). 못 잡으면 아무것도 하지 않는다. */
public interface PaymentRestorationAlertLockPort {
    void runLocked(Runnable action);
}
