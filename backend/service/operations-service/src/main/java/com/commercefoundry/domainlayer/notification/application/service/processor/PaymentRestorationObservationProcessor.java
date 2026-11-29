package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.info.PaymentRestorationObservationInfo;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentRestorationAlertLockPort;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentRestorationObservationPort;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 결제 반영 재고 복원 이상 알림의 원격 수집 (#808) — 수신자 · order 관측. 둘 다 DB 트랜잭션 밖이다. */
@Component
@RequiredArgsConstructor
public class PaymentRestorationObservationProcessor {
    private final NotificationRecipientPort recipients;
    private final PaymentRestorationObservationPort observations;
    private final PaymentRestorationAlertLockPort lock;

    public void runLocked(Runnable action) {
        lock.runLocked(action);
    }

    public List<Long> recipients() {
        return recipients.findAllActiveAdminIds();
    }

    public PaymentRestorationObservationInfo observe() {
        var result = observations.observe();
        return new PaymentRestorationObservationInfo(result.observedAt(), result.pendingCount(), result.oldestPendingCreatedAt(),
            result.heldCount(), result.oldestHeldCreatedAt());
    }
}
